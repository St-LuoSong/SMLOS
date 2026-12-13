package com.smlos.core.service;

import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.WorkgroupFileRequestDtos;
import com.smlos.core.entity.KbFileChangeRequest;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.SysUser;
import com.smlos.core.entity.Workgroup;
import com.smlos.core.entity.WorkgroupKbShare;
import com.smlos.core.mapper.KbFileChangeRequestMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.mapper.WorkgroupKbShareMapper;
import com.smlos.core.mapper.WorkgroupMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkgroupFileRequestServiceTest {

    @Mock private KbFileChangeRequestMapper requestMapper;
    @Mock private WorkgroupMapper workgroupMapper;
    @Mock private WorkgroupKbShareMapper shareMapper;
    @Mock private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock private KbSourceFileMapper sourceFileMapper;
    @Mock private SysUserMapper sysUserMapper;
    @Mock private KbPermissionService permissionService;
    @Mock private KnowledgeBaseService knowledgeBaseService;
    @Mock private MinioStorageService minioStorageService;

    private WorkgroupFileRequestService service;
    private AuthenticatedUser admin;
    private AuthenticatedUser editor;
    private AuthenticatedUser viewer;
    private AuthenticatedUser outsider;
    private Workgroup group;
    private KnowledgeBase kb;
    private WorkgroupKbShare editShare;

    @BeforeEach
    void setUp() {
        service = new WorkgroupFileRequestService(
                requestMapper,
                workgroupMapper,
                shareMapper,
                knowledgeBaseMapper,
                sourceFileMapper,
                sysUserMapper,
                permissionService,
                knowledgeBaseService,
                minioStorageService
        );
        admin = new AuthenticatedUser(1L, "admin1", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        editor = new AuthenticatedUser(2L, "editor1", "USER", 2L, "j2", Instant.now().plusSeconds(3600));
        viewer = new AuthenticatedUser(3L, "viewer1", "USER", 3L, "j3", Instant.now().plusSeconds(3600));
        outsider = new AuthenticatedUser(4L, "outsider1", "USER", 4L, "j4", Instant.now().plusSeconds(3600));

        group = new Workgroup();
        group.setId(50L);
        group.setName("考研冲刺组");
        group.setOwnerUserId(1L);

        kb = new KnowledgeBase();
        kb.setId(100L);
        kb.setOwnerUserId(1L);
        kb.setName("操作系统核心库");

        editShare = new WorkgroupKbShare();
        editShare.setId(500L);
        editShare.setGroupId(50L);
        editShare.setKbId(100L);
        editShare.setPermission("EDIT");
    }

    @Test
    void editorSubmitsUploadRequestToStagingWithoutIngestingFormalFile() {
        when(workgroupMapper.selectById(50L)).thenReturn(group);
        when(permissionService.getMemberRole(2L, 50L)).thenReturn("EDITOR");
        when(shareMapper.selectOne(any())).thenReturn(editShare);
        when(knowledgeBaseMapper.selectById(100L)).thenReturn(kb);
        when(knowledgeBaseService.sanitizeFilename("os_notes.pdf")).thenReturn("os_notes.pdf");
        when(knowledgeBaseService.extractExtension("os_notes.pdf")).thenReturn("pdf");
        when(knowledgeBaseService.computeSha256(any())).thenReturn("abc123sha");
        when(knowledgeBaseService.resolveMimeType(any(), eq("pdf"))).thenReturn("application/pdf");
        when(sourceFileMapper.selectOne(any())).thenReturn(null);
        when(requestMapper.selectOne(any())).thenReturn(null);
        when(minioStorageService.getRawBucket()).thenReturn("smlos-raw-files");
        doAnswer(inv -> {
            KbFileChangeRequest r = inv.getArgument(0);
            r.setId(9001L);
            return 1;
        }).when(requestMapper).insert(any(KbFileChangeRequest.class));
        when(requestMapper.selectById(9001L)).thenAnswer(inv -> {
            KbFileChangeRequest r = new KbFileChangeRequest();
            r.setId(9001L);
            r.setGroupId(50L);
            r.setKbId(100L);
            r.setRequestType("ADD");
            r.setOriginalFilename("os_notes.pdf");
            r.setFileExt("pdf");
            r.setMimeType("application/pdf");
            r.setFileSizeBytes(12L);
            r.setStagingBucket("smlos-raw-files");
            r.setStagingObjectKey("kb-staging/100/token_os_notes.pdf");
            r.setRequesterUserId(2L);
            r.setStatus("PENDING");
            return r;
        });
        when(permissionService.isGroupAdminOrOwner(2L, 50L)).thenReturn(false);
        SysUser u2 = new SysUser();
        u2.setId(2L);
        u2.setUsername("editor1");
        u2.setNickname("编辑小王");
        when(sysUserMapper.selectByIds(any())).thenReturn(List.of(u2));

        MockMultipartFile file = new MockMultipartFile(
                "file", "os_notes.pdf", "application/pdf", "%PDF-1.4 demo".getBytes(StandardCharsets.UTF_8)
        );
        WorkgroupFileRequestDtos.FileChangeRequestItemDto dto =
                service.submitUploadRequest(editor, 50L, 100L, file, "补充第四章课件", true);

        assertThat(dto.status()).isEqualTo("PENDING");
        assertThat(dto.requestType()).isEqualTo("ADD");
        assertThat(dto.canApprove()).isFalse();
        assertThat(dto.canWithdraw()).isTrue();
        assertThat(dto.canPreview()).isTrue();

        ArgumentCaptor<String> keyCap = ArgumentCaptor.forClass(String.class);
        verify(minioStorageService).uploadBytes(eq("smlos-raw-files"), keyCap.capture(), any(), eq("application/pdf"));
        assertThat(keyCap.getValue()).startsWith("kb-staging/100/");
        verify(knowledgeBaseService, never()).ingestApprovedStagingFile(any(), any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void viewerAndReadOnlyShareAreForbiddenFromSubmittingRequests() {
        when(workgroupMapper.selectById(50L)).thenReturn(group);
        when(permissionService.getMemberRole(3L, 50L)).thenReturn("VIEWER");

        MockMultipartFile file = new MockMultipartFile("file", "a.pdf", "application/pdf", "pdf".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.submitUploadRequest(viewer, 50L, 100L, file, "try", true))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> service.submitDeleteRequest(viewer, 50L,
                new WorkgroupFileRequestDtos.SubmitDeleteFileRequest(100L, 88L, "try", false)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // READ-only share blocks even EDITOR
        WorkgroupKbShare readShare = new WorkgroupKbShare();
        readShare.setGroupId(50L);
        readShare.setKbId(100L);
        readShare.setPermission("READ");
        when(permissionService.getMemberRole(2L, 50L)).thenReturn("EDITOR");
        when(shareMapper.selectOne(any())).thenReturn(readShare);

        assertThatThrownBy(() -> service.submitUploadRequest(editor, 50L, 100L, file, "try", true))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void previewRejectsViewerAndOutsider() {
        KbFileChangeRequest req = new KbFileChangeRequest();
        req.setId(9001L);
        req.setGroupId(50L);
        req.setKbId(100L);
        req.setRequestType("ADD");
        req.setOriginalFilename("os.pdf");
        req.setFileExt("pdf");
        req.setRequesterUserId(2L);
        req.setStatus("PENDING");

        when(workgroupMapper.selectById(50L)).thenReturn(group);
        when(requestMapper.selectById(9001L)).thenReturn(req);
        when(knowledgeBaseMapper.selectById(100L)).thenReturn(kb);
        when(permissionService.canApproveRequestsForKb(viewer, 50L, kb)).thenReturn(false);
        when(permissionService.canApproveRequestsForKb(outsider, 50L, kb)).thenReturn(false);

        assertThatThrownBy(() -> service.openRequestPreview(viewer, 50L, 9001L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.openRequestPreview(outsider, 50L, 9001L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void approveAddIngestsFormalFileAndCleansStagingWhileRejectingEditorSelfApprove() {
        KbFileChangeRequest req = new KbFileChangeRequest();
        req.setId(9001L);
        req.setGroupId(50L);
        req.setKbId(100L);
        req.setRequestType("ADD");
        req.setOriginalFilename("os.pdf");
        req.setFileExt("pdf");
        req.setMimeType("application/pdf");
        req.setStagingBucket("smlos-raw-files");
        req.setStagingObjectKey("kb-staging/100/token_os.pdf");
        req.setAutoStage2(1);
        req.setRequesterUserId(2L);
        req.setStatus("PENDING");

        when(workgroupMapper.selectById(50L)).thenReturn(group);
        when(requestMapper.selectById(9001L)).thenReturn(req);
        when(knowledgeBaseMapper.selectById(100L)).thenReturn(kb);
        when(permissionService.canApproveRequestsForKb(editor, 50L, kb)).thenReturn(false);

        // Editor cannot self-approve
        assertThatThrownBy(() -> service.approveRequest(editor, 50L, 9001L, "ok"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // Admin approves
        when(permissionService.canApproveRequestsForKb(admin, 50L, kb)).thenReturn(true);
        when(requestMapper.transitionFromPending(eq(9001L), eq("APPROVED"), eq(1L), eq("质量合格"), any())).thenReturn(1);
        when(minioStorageService.downloadStream("smlos-raw-files", "kb-staging/100/token_os.pdf"))
                .thenReturn(new ByteArrayInputStream("pdf-bytes".getBytes(StandardCharsets.UTF_8)));

        KbSourceFile formal = new KbSourceFile();
        formal.setId(777L);
        when(knowledgeBaseService.ingestApprovedStagingFile(eq(admin), eq(kb), eq(2L), eq("os.pdf"), eq("application/pdf"), any(), eq(true)))
                .thenReturn(formal);
        when(permissionService.isGroupAdminOrOwner(1L, 50L)).thenReturn(true);
        when(sysUserMapper.selectByIds(any())).thenReturn(List.of());

        WorkgroupFileRequestDtos.FileChangeRequestItemDto res = service.approveRequest(admin, 50L, 9001L, "质量合格");
        assertThat(res.status()).isEqualTo("APPROVED");
        assertThat(res.targetFileId()).isEqualTo("777");
        verify(minioStorageService).removeObjectQuietly("smlos-raw-files", "kb-staging/100/token_os.pdf");
    }

    @Test
    void concurrentDoubleApproveThrowsConflictAndWithdrawEnforcesRequesterOwnership() {
        KbFileChangeRequest req = new KbFileChangeRequest();
        req.setId(9002L);
        req.setGroupId(50L);
        req.setKbId(100L);
        req.setRequestType("DELETE");
        req.setTargetFileId(88L);
        req.setOriginalFilename("old.pdf");
        req.setFileExt("pdf");
        req.setRequesterUserId(2L);
        req.setStatus("PENDING");

        when(workgroupMapper.selectById(50L)).thenReturn(group);
        when(requestMapper.selectById(9002L)).thenReturn(req);
        when(knowledgeBaseMapper.selectById(100L)).thenReturn(kb);
        when(permissionService.canApproveRequestsForKb(admin, 50L, kb)).thenReturn(true);
        when(requestMapper.transitionFromPending(eq(9002L), eq("APPROVED"), eq(1L), any(), any())).thenReturn(0);

        assertThatThrownBy(() -> service.approveRequest(admin, 50L, 9002L, "ok"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.CONFLICT));
        verify(knowledgeBaseService, never()).deleteSourceFileInternal(any(), any(), anyLong(), anyBoolean());

        // Admin cannot withdraw editor's request
        assertThatThrownBy(() -> service.withdrawRequest(admin, 50L, 9002L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // Editor withdraws own request
        when(requestMapper.transitionFromPending(eq(9002L), eq("WITHDRAWN"), eq(2L), anyString(), any())).thenReturn(1);
        when(sysUserMapper.selectByIds(any())).thenReturn(List.of());
        req.setStatus("WITHDRAWN");
        WorkgroupFileRequestDtos.FileChangeRequestItemDto withdrawn = service.withdrawRequest(editor, 50L, 9002L);
        assertThat(withdrawn.status()).isEqualTo("WITHDRAWN");
    }
}
