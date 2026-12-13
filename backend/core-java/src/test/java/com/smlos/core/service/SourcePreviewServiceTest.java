package com.smlos.core.service;

import com.smlos.core.common.BusinessException;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SourcePreviewServiceTest {
    private final KnowledgeBaseService kb = mock(KnowledgeBaseService.class);
    private final KbSourceFileMapper files = mock(KbSourceFileMapper.class);
    private final MinioStorageService storage = mock(MinioStorageService.class);
    private final AiPythonClient python = mock(AiPythonClient.class);
    private final SourcePreviewService service = new SourcePreviewService(kb, files, storage, python, true);
    private final AuthenticatedUser user = new AuthenticatedUser(1L, "alice", "USER", 1L, "j1", Instant.MAX);

    @Test
    void checksPermissionBeforeLookingUpFileOrCache() {
        when(kb.requireReadableKb(user, 2L)).thenThrow(BusinessException.forbidden(40320, "禁止访问"));
        assertThatThrownBy(() -> service.open(user, 2L, 3L)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(files, storage, python);
    }

    @Test
    void cannotReadFileThroughAnotherLibrary() {
        file("pdf");
        assertThatThrownBy(() -> service.open(user, 4L, 3L)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(storage, python);
    }

    @Test
    void directPreviewIgnoresUploadedMimeType() {
        var source = file("pdf");
        when(source.getMimeType()).thenReturn("text/html");
        when(storage.downloadStream("raw", "original")).thenReturn(InputStream.nullInputStream());
        assertThat(service.open(user, 2L, 3L).orElseThrow().mediaType()).isEqualTo("application/pdf");
        verifyNoInteractions(python);
    }

    @Test
    void onlyWinningRequestDispatches() {
        var source = file("docx");
        when(files.enqueuePreview(eq(source), anyString())).thenReturn(1, 0);
        assertThat(service.open(user, 2L, 3L)).isEmpty();
        assertThat(service.open(user, 2L, 3L)).isEmpty();
        verify(python).postInternalJson(eq("/internal/v1/tasks/preview"), any(), any());
    }

    @Test
    void retriesAreIdempotentAndSupersededAttemptsCannotPublish() {
        var source = file("pptx");
        UUID current = UUID.randomUUID();
        when(source.getPreviewStatus()).thenReturn("READY");
        when(source.getPreviewAttempt()).thenReturn(current.toString());
        when(storage.openCachedPreview("raw", "kb-previews/2/3/" + current + "/preview.pdf"))
                .thenReturn(InputStream.nullInputStream());
        assertThat(service.finish(3L, current, true)).isTrue();
        assertThat(service.finish(3L, UUID.randomUUID(), true)).isFalse();
        assertThat(service.open(user, 2L, 3L)).isPresent();
        verifyNoInteractions(python);
    }

    private KbSourceFile file(String extension) {
        var source = mock(KbSourceFile.class);
        when(files.selectById(3L)).thenReturn(source);
        when(source.getId()).thenReturn(3L);
        when(source.getKbId()).thenReturn(2L);
        when(source.getFileExt()).thenReturn(extension);
        when(source.getMinioBucket()).thenReturn("raw");
        when(source.getMinioObjectKey()).thenReturn("original");
        return source;
    }
}
