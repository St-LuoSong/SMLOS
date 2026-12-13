package com.smlos.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.service.AiPythonClient;
import com.smlos.core.service.AsyncTaskService;
import com.smlos.core.service.KnowledgeBaseService;
import com.smlos.core.service.MinioStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KnowledgeBaseServiceTest {

    @Mock
    private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock
    private KbSourceFileMapper sourceFileMapper;
    @Mock
    private KbNodeMapper kbNodeMapper;
    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private MinioStorageService minioStorageService;
    @Mock
    private ObjectProvider<AsyncTaskService> asyncTaskServiceProvider;
    @Mock
    private ObjectProvider<AiPythonClient> aiPythonClientProvider;

    private KnowledgeBaseService knowledgeBaseService;

    @BeforeEach
    void setUp() {
        knowledgeBaseService = new KnowledgeBaseService(
                knowledgeBaseMapper,
                sourceFileMapper,
                kbNodeMapper,
                sysUserMapper,
                minioStorageService,
                asyncTaskServiceProvider,
                aiPythonClientProvider,
                new ObjectMapper()
        );
    }

    @Test
    void crossUserAccessToKnowledgeBaseReturns403() {
        KnowledgeBase bobKb = new KnowledgeBase();
        bobKb.setId(300L);
        bobKb.setOwnerUserId(202L);
        when(knowledgeBaseMapper.selectById(300L)).thenReturn(bobKb);

        AuthenticatedUser alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        assertThatThrownBy(() -> knowledgeBaseService.requireOwnedKb(alice, 300L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(be.getCode()).isEqualTo(40310);
                });
    }

    @Test
    void uploadRejectsDisallowedFileExtension() {
        KnowledgeBase kb = ownedKb(301L, 101L);
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        AuthenticatedUser alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));

        MockMultipartFile exe = new MockMultipartFile("files", "malware.exe", "application/octet-stream", "MZ".getBytes());
        assertThatThrownBy(() -> knowledgeBaseService.uploadSourceFiles(alice, 301L, new MultipartFile[]{exe}, true))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(be.getCode()).isEqualTo(40043);
                });
    }

    @Test
    void uploadRejectsDuplicateSha256WithinSameKnowledgeBase() {
        KnowledgeBase kb = ownedKb(301L, 101L);
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);

        KbSourceFile existing = new KbSourceFile();
        existing.setId(900L);
        existing.setOriginalFilename("chapter1.md");
        when(sourceFileMapper.selectOne(any())).thenReturn(existing);

        AuthenticatedUser alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        MockMultipartFile md = new MockMultipartFile(
                "files", "chapter1_copy.md", "text/markdown", "# Computer Networks".getBytes(StandardCharsets.UTF_8)
        );

        assertThatThrownBy(() -> knowledgeBaseService.uploadSourceFiles(alice, 301L, new MultipartFile[]{md}, true))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(be.getCode()).isEqualTo(40910);
                });
        verify(minioStorageService, never()).uploadBytes(anyString(), anyString(), any(), anyString());
    }

    @Test
    void uploadValidMarkdownUploadsToMinioAndPersistsRecord() {
        KnowledgeBase kb = ownedKb(301L, 101L);
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(sourceFileMapper.selectOne(any())).thenReturn(null);
        when(minioStorageService.getRawBucket()).thenReturn("smlos-raw-files");

        doAnswer(inv -> {
            KbSourceFile entity = inv.getArgument(0);
            entity.setId(901L);
            return 1;
        }).when(sourceFileMapper).insert(any(KbSourceFile.class));

        KbSourceFile saved = new KbSourceFile();
        saved.setId(901L);
        saved.setKbId(301L);
        saved.setUploaderUserId(101L);
        saved.setOriginalFilename("lecture01.md");
        saved.setFileExt("md");
        saved.setFileSizeBytes(19L);
        saved.setStage1Status("UPLOADED");
        saved.setStage2Status("PENDING");
        when(sourceFileMapper.selectById(901L)).thenReturn(saved);

        AuthenticatedUser alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        MockMultipartFile md = new MockMultipartFile(
                "files", "lecture01.md", "text/markdown", "# Computer Networks".getBytes(StandardCharsets.UTF_8)
        );

        KnowledgeBaseDtos.BatchUploadResponse resp =
                knowledgeBaseService.uploadSourceFiles(alice, 301L, new MultipartFile[]{md}, true);

        assertThat(resp.uploaded()).hasSize(1);
        assertThat(resp.uploaded().getFirst().originalFilename()).isEqualTo("lecture01.md");
        assertThat(resp.skipped()).isEmpty();
        verify(minioStorageService).uploadBytes(eq("smlos-raw-files"), anyString(), any(), anyString());
        verify(knowledgeBaseMapper).updateById(kb);
    }

    @Test
    void deleteSourceFileProtectsUserEditedAndMultiSourceNodes() {
        KnowledgeBase kb = ownedKb(301L, 101L);
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);

        KbSourceFile file = new KbSourceFile();
        file.setId(500L);
        file.setKbId(301L);
        file.setMinioBucket("smlos-raw-files");
        file.setMinioObjectKey("kb/301/202612/abc_doc.pdf");
        when(sourceFileMapper.selectById(500L)).thenReturn(file);

        // Node 1: single source (500) and unedited -> deleted when deleteUneditedNodes=true
        KbNode nodeUneditedSingle = new KbNode();
        nodeUneditedSingle.setId(1L);
        nodeUneditedSingle.setKbId(301L);
        nodeUneditedSingle.setIsUserEdited(0);
        nodeUneditedSingle.setSourceAnchorsJson("[{\"file_id\":\"500\",\"page\":1}]");

        // Node 2: single source (500) but user-edited -> preserved & marked sourceFileRemoved=1
        KbNode nodeUserEdited = new KbNode();
        nodeUserEdited.setId(2L);
        nodeUserEdited.setKbId(301L);
        nodeUserEdited.setIsUserEdited(1);
        nodeUserEdited.setSourceAnchorsJson("[{\"file_id\":\"500\",\"page\":2}]");

        // Node 3: multi-source (500 + 501) and unedited -> preserved & marked sourceFileRemoved=1
        KbNode nodeMultiSource = new KbNode();
        nodeMultiSource.setId(3L);
        nodeMultiSource.setKbId(301L);
        nodeMultiSource.setIsUserEdited(0);
        nodeMultiSource.setSourceAnchorsJson("[{\"file_id\":\"500\",\"page\":3},{\"file_id\":\"501\",\"page\":1}]");

        when(kbNodeMapper.selectList(any())).thenReturn(List.of(nodeUneditedSingle, nodeUserEdited, nodeMultiSource));

        AuthenticatedUser alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        KnowledgeBaseDtos.FileDeleteResult result;
        TransactionSynchronizationManager.initSynchronization();
        try {
            result = knowledgeBaseService.deleteSourceFile(alice, 301L, 500L, true);
            verify(minioStorageService, never()).removeObjectQuietly(anyString(), anyString());
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        assertThat(result.deletedUneditedNodes()).isEqualTo(1);
        assertThat(result.preservedMarkedNodes()).isEqualTo(2);
        assertThat(nodeUserEdited.getSourceFileRemoved()).isEqualTo(1);
        assertThat(nodeMultiSource.getSourceFileRemoved()).isEqualTo(1);

        verify(kbNodeMapper).deleteById(1L);
        verify(kbNodeMapper, never()).deleteById(2L);
        verify(kbNodeMapper, never()).deleteById(3L);
        verify(sourceFileMapper).deleteById(500L);
        verify(minioStorageService).removeObjectQuietly("smlos-raw-files", "kb/301/202612/abc_doc.pdf");
    }

    private KnowledgeBase ownedKb(Long id, Long ownerId) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(id);
        kb.setOwnerUserId(ownerId);
        kb.setName("Computer Networks");
        kb.setIsArchived(0);
        return kb;
    }
}
