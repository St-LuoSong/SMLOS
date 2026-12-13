package com.smlos.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.SourceAnnotationDtos;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.entity.KbSourceAnnotation;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.SysUser;
import com.smlos.core.mapper.KbSourceAnnotationMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SourceAnnotationServiceTest {

    private final KbPermissionService permissionService = mock(KbPermissionService.class);
    private final KbSourceFileMapper fileMapper = mock(KbSourceFileMapper.class);
    private final KbSourceAnnotationMapper annotationMapper = mock(KbSourceAnnotationMapper.class);
    private final SysUserMapper userMapper = mock(SysUserMapper.class);
    private final AiProviderService aiProviderService = mock(AiProviderService.class);
    private final AiPythonClient aiPythonClient = mock(AiPythonClient.class);
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final SourceAnnotationService service = new SourceAnnotationService(
            permissionService,
            fileMapper,
            annotationMapper,
            userMapper,
            aiProviderService,
            aiPythonClient,
            objectMapper
    );

    private final AuthenticatedUser alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.MAX);
    private final AuthenticatedUser bob = new AuthenticatedUser(202L, "bob", "USER", 2L, "j2", Instant.MAX);

    @Test
    void rejectsUnauthorizedListBeforeQueryingAnnotations() {
        when(permissionService.requireReadAccess(bob, 10L))
                .thenThrow(BusinessException.forbidden(40320, "无权访问"));
        assertThatThrownBy(() -> service.listAnnotations(bob, 10L, 20L, null, "all"))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(fileMapper, annotationMapper);
    }

    @Test
    void rejectsCrossKbFileAccess() {
        KnowledgeBase kb = mockKb(10L);
        when(permissionService.requireReadAccess(alice, 10L)).thenReturn(kb);
        KbSourceFile file = mockFile(20L, 99L);
        when(fileMapper.selectById(20L)).thenReturn(file);

        assertThatThrownBy(() -> service.listAnnotations(alice, 10L, 20L, null, "all"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("未找到该原始资料文件");
        verifyNoInteractions(annotationMapper);
    }

    @Test
    void createsPrivateAnnotationAndTogglesVisibilityOnlyForAuthor() {
        KnowledgeBase kb = mockKb(10L);
        when(permissionService.requireReadAccess(alice, 10L)).thenReturn(kb);
        when(permissionService.resolveAccessLevel(alice, kb)).thenReturn(KbPermissionService.AccessLevel.READ);
        when(fileMapper.selectById(20L)).thenReturn(mockFile(20L, 10L));

        SysUser aliceUser = new SysUser();
        aliceUser.setId(101L);
        aliceUser.setUsername("alice");
        aliceUser.setNickname("爱丽丝");
        when(userMapper.selectByIds(any())).thenReturn(List.of(aliceUser));

        when(annotationMapper.insert(any(KbSourceAnnotation.class))).thenAnswer(inv -> {
            KbSourceAnnotation row = inv.getArgument(0);
            row.setId(9001L);
            return 1;
        });

        var created = service.createAnnotation(
                alice,
                10L,
                20L,
                new SourceAnnotationDtos.CreateAnnotationRequest(
                        3, "第 3 页", "HIGHLIGHT", "amber", "拉格朗日中值定理", "重点推导", null, "PRIVATE"
                )
        );
        assertThat(created.id()).isEqualTo("9001");
        assertThat(created.authorName()).isEqualTo("爱丽丝");
        assertThat(created.visibility()).isEqualTo("PRIVATE");
        assertThat(created.canEdit()).isTrue();
        assertThat(created.canDelete()).isTrue();

        KbSourceAnnotation existing = new KbSourceAnnotation();
        existing.setId(9001L);
        existing.setKbId(10L);
        existing.setFileId(20L);
        existing.setUserId(101L);
        existing.setVisibility("PRIVATE");
        when(annotationMapper.selectById(9001L)).thenReturn(existing);
        when(permissionService.requireReadAccess(bob, 10L)).thenReturn(kb);

        assertThatThrownBy(() -> service.updateAnnotation(
                bob, 10L, 20L, 9001L,
                new SourceAnnotationDtos.UpdateAnnotationRequest(null, "篡改", "WORKGROUP")
        )).isInstanceOf(BusinessException.class)
                .hasMessageContaining("仅批注作者本人");
    }

    @Test
    void allowsManagerToDeleteOthersAnnotationButBlocksReader() {
        KnowledgeBase kb = mockKb(10L);
        when(permissionService.requireReadAccess(bob, 10L)).thenReturn(kb);
        when(fileMapper.selectById(20L)).thenReturn(mockFile(20L, 10L));

        KbSourceAnnotation existing = new KbSourceAnnotation();
        existing.setId(9002L);
        existing.setKbId(10L);
        existing.setFileId(20L);
        existing.setUserId(101L);
        when(annotationMapper.selectById(9002L)).thenReturn(existing);

        when(permissionService.resolveAccessLevel(bob, kb)).thenReturn(KbPermissionService.AccessLevel.EDIT);
        assertThatThrownBy(() -> service.deleteAnnotation(bob, 10L, 20L, 9002L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无权删除");

        when(permissionService.resolveAccessLevel(bob, kb)).thenReturn(KbPermissionService.AccessLevel.MANAGE);
        service.deleteAnnotation(bob, 10L, 20L, 9002L);
        verify(annotationMapper).deleteById(9002L);
    }

    @Test
    void validatesVisionCropPayloadAndLogsAudit() throws Exception {
        KnowledgeBase kb = mockKb(10L);
        when(permissionService.requireReadAccess(alice, 10L)).thenReturn(kb);
        when(fileMapper.selectById(20L)).thenReturn(mockFile(20L, 10L));

        assertThatThrownBy(() -> service.explainPreviewCrop(
                alice, 10L, 20L,
                new SourceAnnotationDtos.VisionCropExplainRequest(1, "第 1 页", "javascript:alert(1)", "解释", null)
        )).isInstanceOf(BusinessException.class)
                .hasMessageContaining("格式不合法");

        AiProviderConfig cfg = new AiProviderConfig();
        cfg.setId(501L);
        cfg.setScope("USER");
        cfg.setModelName("gpt-4o-mini");
        cfg.setBaseUrl("https://api.example.com/v1");
        when(aiProviderService.resolveRuntimeProvider(alice, "VISION", null, "PREVIEW_VISION_EXPLAIN"))
                .thenReturn(new AiProviderService.ResolvedProviderRuntime(cfg, "openai/gpt-4o-mini", "sk-test"));

        var pyJson = objectMapper.readTree(
                "{\"explanation_markdown\":\"$E=mc^2$\",\"token_usage\":{\"prompt_tokens\":120,\"completion_tokens\":45,\"total_tokens\":165}}"
        );
        when(aiPythonClient.postInternalJson(eq("/internal/v1/vision/explain-crop"), any(), any()))
                .thenReturn(pyJson);

        String validPng = "data:image/png;base64," + Base64.getEncoder().encodeToString("fake-png-bytes".getBytes());
        var res = service.explainPreviewCrop(
                alice, 10L, 20L,
                new SourceAnnotationDtos.VisionCropExplainRequest(2, "第 2 页", validPng, "请推导该公式", null)
        );
        assertThat(res.explanationMarkdown()).isEqualTo("$E=mc^2$");
        assertThat(res.modelName()).isEqualTo("gpt-4o-mini");
        assertThat(res.totalTokens()).isEqualTo(165);
        verify(aiProviderService).recordCallLog(
                eq(101L), eq(cfg), eq("PREVIEW_VISION_EXPLAIN"),
                eq(120), eq(45), eq(165), anyInt(), eq("SUCCESS"), eq(null)
        );
    }

    private static KnowledgeBase mockKb(Long id) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(id);
        kb.setOwnerUserId(101L);
        return kb;
    }

    private static KbSourceFile mockFile(Long id, Long kbId) {
        KbSourceFile file = new KbSourceFile();
        file.setId(id);
        file.setKbId(kbId);
        file.setOriginalFilename("高等数学讲义.pdf");
        file.setFileExt("pdf");
        return file;
    }
}
