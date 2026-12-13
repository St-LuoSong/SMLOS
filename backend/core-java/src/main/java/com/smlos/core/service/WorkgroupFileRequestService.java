package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 工作组共享知识库原件变更审批流服务（TASK-020 / REQ-010 / ADR-017）。
 * 轻量 PR 机制：Editor 上传/删除原件须提交待审单（上传落 MinIO 暂存区，未批复不解析不入向量）；
 * 管理员/知识库原所有者可先高保真预览待审原件，再决定通过或驳回；Viewer 严守纯只读。
 */
@Service
public class WorkgroupFileRequestService {

    private static final Set<String> VALID_STATUS_FILTERS = Set.of("ALL", "PENDING", "APPROVED", "REJECTED", "WITHDRAWN");

    private final KbFileChangeRequestMapper requestMapper;
    private final WorkgroupMapper workgroupMapper;
    private final WorkgroupKbShareMapper shareMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbSourceFileMapper sourceFileMapper;
    private final SysUserMapper sysUserMapper;
    private final KbPermissionService permissionService;
    private final KnowledgeBaseService knowledgeBaseService;
    private final MinioStorageService minioStorageService;

    public WorkgroupFileRequestService(
            KbFileChangeRequestMapper requestMapper,
            WorkgroupMapper workgroupMapper,
            WorkgroupKbShareMapper shareMapper,
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbSourceFileMapper sourceFileMapper,
            SysUserMapper sysUserMapper,
            KbPermissionService permissionService,
            KnowledgeBaseService knowledgeBaseService,
            MinioStorageService minioStorageService
    ) {
        this.requestMapper = requestMapper;
        this.workgroupMapper = workgroupMapper;
        this.shareMapper = shareMapper;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.sourceFileMapper = sourceFileMapper;
        this.sysUserMapper = sysUserMapper;
        this.permissionService = permissionService;
        this.knowledgeBaseService = knowledgeBaseService;
        this.minioStorageService = minioStorageService;
    }

    public List<WorkgroupFileRequestDtos.FileChangeRequestItemDto> listRequests(
            AuthenticatedUser currentUser,
            Long groupId,
            String statusFilter,
            Long kbId
    ) {
        requireActiveGroup(groupId);
        String myRole = permissionService.getMemberRole(currentUser.userId(), groupId);
        boolean isGroupManager = "OWNER".equals(myRole) || "ADMIN".equals(myRole);

        List<WorkgroupKbShare> groupShares = shareMapper.selectList(
                new LambdaQueryWrapper<WorkgroupKbShare>().eq(WorkgroupKbShare::getGroupId, groupId)
        );
        Set<Long> sharedKbIds = new HashSet<>();
        for (WorkgroupKbShare s : groupShares) {
            sharedKbIds.add(s.getKbId());
        }
        Map<Long, KnowledgeBase> kbMap = loadKbMap(sharedKbIds);
        Set<Long> myOwnedKbIdsInGroup = new HashSet<>();
        for (KnowledgeBase kb : kbMap.values()) {
            if (currentUser.userId().equals(kb.getOwnerUserId())) {
                myOwnedKbIdsInGroup.add(kb.getId());
            }
        }
        if (myRole == null && myOwnedKbIdsInGroup.isEmpty()) {
            throw BusinessException.forbidden(40360, "您不是该工作组成员，无权查看资料审核队列");
        }

        String normalizedStatus = statusFilter == null || statusFilter.isBlank()
                ? "ALL"
                : statusFilter.trim().toUpperCase(Locale.ROOT);
        if (!VALID_STATUS_FILTERS.contains(normalizedStatus)) {
            normalizedStatus = "ALL";
        }

        LambdaQueryWrapper<KbFileChangeRequest> query = new LambdaQueryWrapper<KbFileChangeRequest>()
                .eq(KbFileChangeRequest::getGroupId, groupId)
                .orderByDesc(KbFileChangeRequest::getCreatedAt);
        if (!"ALL".equals(normalizedStatus)) {
            query.eq(KbFileChangeRequest::getStatus, normalizedStatus);
        }
        if (kbId != null) {
            query.eq(KbFileChangeRequest::getKbId, kbId);
        }

        List<KbFileChangeRequest> raw = requestMapper.selectList(query);
        if (raw.isEmpty()) {
            return List.of();
        }

        // 补充查询已撤回/历史记录中可能已取消共享的 KB 信息
        Set<Long> extraKbIds = new HashSet<>();
        Set<Long> userIds = new HashSet<>();
        for (KbFileChangeRequest r : raw) {
            if (!kbMap.containsKey(r.getKbId())) {
                extraKbIds.add(r.getKbId());
            }
            if (r.getRequesterUserId() != null) userIds.add(r.getRequesterUserId());
            if (r.getReviewerUserId() != null) userIds.add(r.getReviewerUserId());
        }
        if (!extraKbIds.isEmpty()) {
            kbMap.putAll(loadKbMap(extraKbIds));
        }
        Map<Long, SysUser> userMap = loadUserMap(userIds);

        return raw.stream()
                .filter(r -> canViewRequestItem(currentUser, isGroupManager, myRole, kbMap.get(r.getKbId()), r))
                .map(r -> toDto(currentUser, groupId, isGroupManager, kbMap.get(r.getKbId()), userMap, r))
                .toList();
    }

    @Transactional
    public WorkgroupFileRequestDtos.FileChangeRequestItemDto submitUploadRequest(
            AuthenticatedUser currentUser,
            Long groupId,
            Long kbId,
            MultipartFile file,
            String reason,
            boolean autoStage2
    ) {
        requireActiveGroup(groupId);
        KnowledgeBase kb = requireSubmittableSharedKb(currentUser, groupId, kbId);

        if (file == null || file.isEmpty()) {
            throw BusinessException.badRequest(40041, "请选择非空文件后再提交上传审核申请");
        }
        String safeName = knowledgeBaseService.sanitizeFilename(file.getOriginalFilename());
        String ext = knowledgeBaseService.extractExtension(safeName);
        knowledgeBaseService.validateExtensionAndSize(safeName, ext, file.getSize());

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw BusinessException.badRequest(40044, "读取待审核文件流失败：" + safeName);
        }

        String sha256 = knowledgeBaseService.computeSha256(bytes);
        KbSourceFile duplicateFormal = sourceFileMapper.selectOne(
                new LambdaQueryWrapper<KbSourceFile>()
                        .eq(KbSourceFile::getKbId, kbId)
                        .eq(KbSourceFile::getContentSha256, sha256)
                        .last("LIMIT 1")
        );
        if (duplicateFormal != null) {
            throw BusinessException.conflict(
                    40910,
                    "知识库中已存在内容完全相同的原件「" + duplicateFormal.getOriginalFilename() + "」，无需重复提交"
            );
        }

        KbFileChangeRequest duplicatePending = requestMapper.selectOne(
                new LambdaQueryWrapper<KbFileChangeRequest>()
                        .eq(KbFileChangeRequest::getKbId, kbId)
                        .eq(KbFileChangeRequest::getRequestType, "ADD")
                        .eq(KbFileChangeRequest::getStatus, "PENDING")
                        .eq(KbFileChangeRequest::getContentSha256, sha256)
                        .last("LIMIT 1")
        );
        if (duplicatePending != null) {
            throw BusinessException.conflict(
                    40964,
                    "该文件已在审核队列中等待审批（「" + duplicatePending.getOriginalFilename() + "」），请勿重复提交"
            );
        }

        String bucket = minioStorageService.getRawBucket();
        String mimeType = knowledgeBaseService.resolveMimeType(file.getContentType(), ext);
        String stagingToken = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String stagingKey = "kb-staging/" + kbId + "/" + stagingToken + "_" + safeName;
        minioStorageService.uploadBytes(bucket, stagingKey, bytes, mimeType);

        KbFileChangeRequest entity = new KbFileChangeRequest();
        entity.setGroupId(groupId);
        entity.setKbId(kbId);
        entity.setRequestType("ADD");
        entity.setOriginalFilename(safeName);
        entity.setFileExt(ext);
        entity.setMimeType(mimeType);
        entity.setFileSizeBytes((long) bytes.length);
        entity.setContentSha256(sha256);
        entity.setStagingBucket(bucket);
        entity.setStagingObjectKey(stagingKey);
        entity.setAutoStage2(autoStage2 ? 1 : 0);
        entity.setDeleteUneditedNodes(0);
        entity.setRequesterUserId(currentUser.userId());
        entity.setReason(trimToNull(reason));
        entity.setStatus("PENDING");
        requestMapper.insert(entity);

        KbFileChangeRequest saved = requestMapper.selectById(entity.getId());
        KbFileChangeRequest target = saved != null ? saved : entity;
        boolean isManager = permissionService.isGroupAdminOrOwner(currentUser.userId(), groupId);
        Map<Long, SysUser> users = loadUserMap(Set.of(currentUser.userId()));
        return toDto(currentUser, groupId, isManager, kb, users, target);
    }

    @Transactional
    public WorkgroupFileRequestDtos.FileChangeRequestItemDto submitDeleteRequest(
            AuthenticatedUser currentUser,
            Long groupId,
            WorkgroupFileRequestDtos.SubmitDeleteFileRequest req
    ) {
        requireActiveGroup(groupId);
        KnowledgeBase kb = requireSubmittableSharedKb(currentUser, groupId, req.kbId());

        KbSourceFile file = sourceFileMapper.selectById(req.fileId());
        if (file == null || !kb.getId().equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "未找到该原始资料文件");
        }

        KbFileChangeRequest duplicatePending = requestMapper.selectOne(
                new LambdaQueryWrapper<KbFileChangeRequest>()
                        .eq(KbFileChangeRequest::getKbId, kb.getId())
                        .eq(KbFileChangeRequest::getRequestType, "DELETE")
                        .eq(KbFileChangeRequest::getTargetFileId, file.getId())
                        .eq(KbFileChangeRequest::getStatus, "PENDING")
                        .last("LIMIT 1")
        );
        if (duplicatePending != null) {
            throw BusinessException.conflict(40965, "该原件已存在待审批的删除申请，请等待管理员处理");
        }

        KbFileChangeRequest entity = new KbFileChangeRequest();
        entity.setGroupId(groupId);
        entity.setKbId(kb.getId());
        entity.setRequestType("DELETE");
        entity.setTargetFileId(file.getId());
        entity.setOriginalFilename(file.getOriginalFilename());
        entity.setFileExt(file.getFileExt());
        entity.setMimeType(file.getMimeType());
        entity.setFileSizeBytes(file.getFileSizeBytes() != null ? file.getFileSizeBytes() : 0L);
        entity.setContentSha256(file.getContentSha256());
        entity.setAutoStage2(0);
        entity.setDeleteUneditedNodes(Boolean.TRUE.equals(req.deleteUneditedNodes()) ? 1 : 0);
        entity.setRequesterUserId(currentUser.userId());
        entity.setReason(trimToNull(req.reason()));
        entity.setStatus("PENDING");
        requestMapper.insert(entity);

        KbFileChangeRequest saved = requestMapper.selectById(entity.getId());
        KbFileChangeRequest target = saved != null ? saved : entity;
        boolean isManager = permissionService.isGroupAdminOrOwner(currentUser.userId(), groupId);
        Map<Long, SysUser> users = loadUserMap(Set.of(currentUser.userId()));
        return toDto(currentUser, groupId, isManager, kb, users, target);
    }

    public PreviewPayload openRequestPreview(
            AuthenticatedUser currentUser,
            Long groupId,
            Long requestId
    ) {
        requireActiveGroup(groupId);
        KbFileChangeRequest req = requireRequestInGroup(groupId, requestId);
        KnowledgeBase kb = knowledgeBaseMapper.selectById(req.getKbId());
        if (!canPreviewRequest(currentUser, groupId, kb, req)) {
            throw BusinessException.forbidden(40366, "仅提交者、工作组管理员或知识库所有者可预览待审原件");
        }

        String mediaType = safePreviewMediaType(req.getFileExt());
        if ("ADD".equals(req.getRequestType())) {
            if ("PENDING".equals(req.getStatus())) {
                if (req.getStagingBucket() == null || req.getStagingObjectKey() == null) {
                    throw BusinessException.notFound(40466, "待审暂存文件不存在");
                }
                InputStream stream = minioStorageService.downloadStream(req.getStagingBucket(), req.getStagingObjectKey());
                return new PreviewPayload(req.getOriginalFilename(), mediaType, stream);
            }
            if ("APPROVED".equals(req.getStatus()) && req.getTargetFileId() != null) {
                KbSourceFile formal = sourceFileMapper.selectById(req.getTargetFileId());
                if (formal != null) {
                    InputStream stream = minioStorageService.downloadStream(formal.getMinioBucket(), formal.getMinioObjectKey());
                    return new PreviewPayload(formal.getOriginalFilename(), mediaType, stream);
                }
            }
            throw BusinessException.notFound(40467, "该审核单暂存文件已清理，无法预览");
        }

        // DELETE request: preview the live formal file if it still exists
        if (req.getTargetFileId() == null) {
            throw BusinessException.notFound(40421, "目标原件不存在");
        }
        KbSourceFile formal = sourceFileMapper.selectById(req.getTargetFileId());
        if (formal == null) {
            throw BusinessException.notFound(40421, "目标原件已被移除，无法预览");
        }
        InputStream stream = minioStorageService.downloadStream(formal.getMinioBucket(), formal.getMinioObjectKey());
        return new PreviewPayload(formal.getOriginalFilename(), safePreviewMediaType(formal.getFileExt()), stream);
    }

    @Transactional
    public WorkgroupFileRequestDtos.FileChangeRequestItemDto approveRequest(
            AuthenticatedUser currentUser,
            Long groupId,
            Long requestId,
            String comment
    ) {
        requireActiveGroup(groupId);
        KbFileChangeRequest req = requireRequestInGroup(groupId, requestId);
        KnowledgeBase kb = knowledgeBaseMapper.selectById(req.getKbId());
        if (kb == null) {
            throw BusinessException.notFound(40420, "目标课程知识库不存在");
        }
        if (!permissionService.canApproveRequestsForKb(currentUser, groupId, kb)) {
            throw BusinessException.forbidden(40367, "仅工作组管理员或知识库所有者可审批资料变更申请");
        }
        ensureKbStillSharedOrOwned(currentUser, groupId, kb);

        LocalDateTime now = LocalDateTime.now();
        int updated = requestMapper.transitionFromPending(
                req.getId(),
                "APPROVED",
                currentUser.userId(),
                trimToNull(comment),
                now
        );
        if (updated == 0) {
            throw BusinessException.conflict(40966, "该申请已被处理或撤回，请刷新列表");
        }

        if ("ADD".equals(req.getRequestType())) {
            byte[] bytes;
            try (InputStream is = minioStorageService.downloadStream(req.getStagingBucket(), req.getStagingObjectKey())) {
                bytes = is.readAllBytes();
            } catch (IOException ex) {
                throw BusinessException.internalError("读取待审暂存文件失败，请稍后重试");
            }
            KbSourceFile formal = knowledgeBaseService.ingestApprovedStagingFile(
                    currentUser,
                    kb,
                    req.getRequesterUserId(),
                    req.getOriginalFilename(),
                    req.getMimeType(),
                    bytes,
                    Integer.valueOf(1).equals(req.getAutoStage2())
            );
            req.setTargetFileId(formal.getId());
            req.setStatus("APPROVED");
            req.setReviewerUserId(currentUser.userId());
            req.setReviewComment(trimToNull(comment));
            req.setReviewedAt(now);
            requestMapper.updateById(req);

            String stagingBucket = req.getStagingBucket();
            String stagingKey = req.getStagingObjectKey();
            runAfterCommitOrNow(() -> minioStorageService.removeObjectQuietly(stagingBucket, stagingKey));
        } else if ("DELETE".equals(req.getRequestType())) {
            if (req.getTargetFileId() == null) {
                throw BusinessException.notFound(40421, "目标原件不存在");
            }
            knowledgeBaseService.deleteSourceFileInternal(
                    currentUser,
                    kb,
                    req.getTargetFileId(),
                    Integer.valueOf(1).equals(req.getDeleteUneditedNodes())
            );
        }

        KbFileChangeRequest refreshed = requestMapper.selectById(req.getId());
        KbFileChangeRequest finalReq = refreshed != null ? refreshed : req;
        return buildSingleDto(currentUser, groupId, kb, finalReq);
    }

    @Transactional
    public WorkgroupFileRequestDtos.FileChangeRequestItemDto rejectRequest(
            AuthenticatedUser currentUser,
            Long groupId,
            Long requestId,
            String comment
    ) {
        requireActiveGroup(groupId);
        KbFileChangeRequest req = requireRequestInGroup(groupId, requestId);
        KnowledgeBase kb = knowledgeBaseMapper.selectById(req.getKbId());
        if (kb == null || !permissionService.canApproveRequestsForKb(currentUser, groupId, kb)) {
            throw BusinessException.forbidden(40367, "仅工作组管理员或知识库所有者可驳回资料变更申请");
        }

        LocalDateTime now = LocalDateTime.now();
        int updated = requestMapper.transitionFromPending(
                req.getId(),
                "REJECTED",
                currentUser.userId(),
                trimToNull(comment),
                now
        );
        if (updated == 0) {
            throw BusinessException.conflict(40966, "该申请已被处理或撤回，请刷新列表");
        }

        if ("ADD".equals(req.getRequestType()) && req.getStagingBucket() != null && req.getStagingObjectKey() != null) {
            String stagingBucket = req.getStagingBucket();
            String stagingKey = req.getStagingObjectKey();
            runAfterCommitOrNow(() -> minioStorageService.removeObjectQuietly(stagingBucket, stagingKey));
        }

        KbFileChangeRequest refreshed = requestMapper.selectById(req.getId());
        return buildSingleDto(currentUser, groupId, kb, refreshed != null ? refreshed : req);
    }

    @Transactional
    public WorkgroupFileRequestDtos.FileChangeRequestItemDto withdrawRequest(
            AuthenticatedUser currentUser,
            Long groupId,
            Long requestId
    ) {
        requireActiveGroup(groupId);
        KbFileChangeRequest req = requireRequestInGroup(groupId, requestId);
        if (!currentUser.userId().equals(req.getRequesterUserId())) {
            throw BusinessException.forbidden(40368, "仅申请提交人本人可撤回待审申请");
        }

        LocalDateTime now = LocalDateTime.now();
        int updated = requestMapper.transitionFromPending(
                req.getId(),
                "WITHDRAWN",
                currentUser.userId(),
                "提交人主动撤回",
                now
        );
        if (updated == 0) {
            throw BusinessException.conflict(40966, "该申请已被处理或撤回，无法重复撤回");
        }

        if ("ADD".equals(req.getRequestType()) && req.getStagingBucket() != null && req.getStagingObjectKey() != null) {
            String stagingBucket = req.getStagingBucket();
            String stagingKey = req.getStagingObjectKey();
            runAfterCommitOrNow(() -> minioStorageService.removeObjectQuietly(stagingBucket, stagingKey));
        }

        KnowledgeBase kb = knowledgeBaseMapper.selectById(req.getKbId());
        KbFileChangeRequest refreshed = requestMapper.selectById(req.getId());
        return buildSingleDto(currentUser, groupId, kb, refreshed != null ? refreshed : req);
    }

    private Workgroup requireActiveGroup(Long groupId) {
        Workgroup group = workgroupMapper.selectById(groupId);
        if (group == null) {
            throw BusinessException.notFound(40460, "工作组不存在或已解散");
        }
        return group;
    }

    private KnowledgeBase requireSubmittableSharedKb(AuthenticatedUser currentUser, Long groupId, Long kbId) {
        String role = permissionService.getMemberRole(currentUser.userId(), groupId);
        if (role == null) {
            throw BusinessException.forbidden(40360, "您不是该工作组成员，无权提交资料变更申请");
        }
        if ("VIEWER".equals(role)) {
            throw BusinessException.forbidden(40328, "工作组只读成员仅可查看资料，无权提交上传或删除申请");
        }
        WorkgroupKbShare share = shareMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupKbShare>()
                        .eq(WorkgroupKbShare::getGroupId, groupId)
                        .eq(WorkgroupKbShare::getKbId, kbId)
                        .last("LIMIT 1")
        );
        if (share == null) {
            throw BusinessException.notFound(40463, "该知识库尚未共享至当前工作组");
        }
        if (!KbPermissionService.sharePermissionToCap(share.getPermission()).atLeast(KbPermissionService.AccessLevel.EDIT)) {
            throw BusinessException.forbidden(40329, "该知识库在当前工作组为只读共享，不允许提交原件变更申请");
        }
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            throw BusinessException.notFound(40420, "课程知识库不存在");
        }
        return kb;
    }

    private void ensureKbStillSharedOrOwned(AuthenticatedUser currentUser, Long groupId, KnowledgeBase kb) {
        if (currentUser.userId().equals(kb.getOwnerUserId())) {
            return;
        }
        WorkgroupKbShare share = shareMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupKbShare>()
                        .eq(WorkgroupKbShare::getGroupId, groupId)
                        .eq(WorkgroupKbShare::getKbId, kb.getId())
                        .last("LIMIT 1")
        );
        if (share == null || !KbPermissionService.sharePermissionToCap(share.getPermission()).atLeast(KbPermissionService.AccessLevel.EDIT)) {
            throw BusinessException.forbidden(40329, "该知识库已取消共享或降级为只读，无法批准原件变更");
        }
    }

    private KbFileChangeRequest requireRequestInGroup(Long groupId, Long requestId) {
        KbFileChangeRequest req = requestMapper.selectById(requestId);
        if (req == null || !groupId.equals(req.getGroupId())) {
            throw BusinessException.notFound(40465, "资料审核申请单不存在");
        }
        return req;
    }

    private boolean canViewRequestItem(
            AuthenticatedUser currentUser,
            boolean isGroupManager,
            String myRole,
            KnowledgeBase kb,
            KbFileChangeRequest req
    ) {
        if (isGroupManager) {
            return true;
        }
        if (kb != null && currentUser.userId().equals(kb.getOwnerUserId())) {
            return true;
        }
        if (currentUser.userId().equals(req.getRequesterUserId())) {
            return true;
        }
        // 只读成员与非提交人不可窥探未审核暂存内容，已通过的历史记录按需也不暴露暂存单
        return false;
    }

    private boolean canPreviewRequest(
            AuthenticatedUser currentUser,
            Long groupId,
            KnowledgeBase kb,
            KbFileChangeRequest req
    ) {
        if (currentUser.userId().equals(req.getRequesterUserId())) {
            return true;
        }
        if ("ADMIN".equalsIgnoreCase(currentUser.role())) {
            return true;
        }
        return permissionService.canApproveRequestsForKb(currentUser, groupId, kb);
    }

    private String safePreviewMediaType(String ext) {
        String normalized = ext == null ? "" : ext.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            case "txt", "md", "csv", "rtf" -> "text/plain;charset=UTF-8";
            case "xlsx", "xls" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "docx", "doc" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "pptx", "ppt" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            default -> throw new BusinessException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, 41501, "暂不支持在线预览该格式");
        };
    }

    private WorkgroupFileRequestDtos.FileChangeRequestItemDto buildSingleDto(
            AuthenticatedUser currentUser,
            Long groupId,
            KnowledgeBase kb,
            KbFileChangeRequest req
    ) {
        Set<Long> uids = new HashSet<>();
        if (req.getRequesterUserId() != null) uids.add(req.getRequesterUserId());
        if (req.getReviewerUserId() != null) uids.add(req.getReviewerUserId());
        boolean isManager = permissionService.isGroupAdminOrOwner(currentUser.userId(), groupId);
        return toDto(currentUser, groupId, isManager, kb, loadUserMap(uids), req);
    }

    private WorkgroupFileRequestDtos.FileChangeRequestItemDto toDto(
            AuthenticatedUser currentUser,
            Long groupId,
            boolean isGroupManager,
            KnowledgeBase kb,
            Map<Long, SysUser> userMap,
            KbFileChangeRequest req
    ) {
        boolean isPending = "PENDING".equals(req.getStatus());
        boolean canApprove = isPending && (isGroupManager || (kb != null && currentUser.userId().equals(kb.getOwnerUserId())));
        boolean canWithdraw = isPending && currentUser.userId().equals(req.getRequesterUserId());
        boolean previewAvailable = ("ADD".equals(req.getRequestType()) && ("PENDING".equals(req.getStatus()) || ("APPROVED".equals(req.getStatus()) && req.getTargetFileId() != null)))
                || ("DELETE".equals(req.getRequestType()) && "PENDING".equals(req.getStatus()) && req.getTargetFileId() != null);
        boolean canPreview = previewAvailable && canPreviewRequest(currentUser, groupId, kb, req);

        SysUser requester = req.getRequesterUserId() != null ? userMap.get(req.getRequesterUserId()) : null;
        SysUser reviewer = req.getReviewerUserId() != null ? userMap.get(req.getReviewerUserId()) : null;

        return new WorkgroupFileRequestDtos.FileChangeRequestItemDto(
                String.valueOf(req.getId()),
                String.valueOf(req.getGroupId()),
                String.valueOf(req.getKbId()),
                kb != null ? kb.getName() : "知识库 #" + req.getKbId(),
                req.getRequestType(),
                req.getTargetFileId() != null ? String.valueOf(req.getTargetFileId()) : null,
                req.getOriginalFilename(),
                req.getFileExt(),
                req.getMimeType(),
                req.getFileSizeBytes() != null ? req.getFileSizeBytes() : 0L,
                req.getContentSha256(),
                Integer.valueOf(1).equals(req.getAutoStage2()),
                Integer.valueOf(1).equals(req.getDeleteUneditedNodes()),
                String.valueOf(req.getRequesterUserId()),
                requester != null ? displayName(requester) : "成员",
                req.getReason(),
                req.getStatus(),
                req.getReviewerUserId() != null ? String.valueOf(req.getReviewerUserId()) : null,
                reviewer != null ? displayName(reviewer) : null,
                req.getReviewComment(),
                req.getReviewedAt(),
                req.getCreatedAt(),
                canApprove,
                canWithdraw,
                canPreview
        );
    }

    private Map<Long, KnowledgeBase> loadKbMap(Set<Long> kbIds) {
        if (kbIds == null || kbIds.isEmpty()) {
            return new HashMap<>();
        }
        Map<Long, KnowledgeBase> map = new HashMap<>();
        for (KnowledgeBase kb : knowledgeBaseMapper.selectByIds(kbIds)) {
            map.put(kb.getId(), kb);
        }
        return map;
    }

    private Map<Long, SysUser> loadUserMap(Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, SysUser> map = new HashMap<>();
        for (SysUser u : sysUserMapper.selectByIds(userIds)) {
            map.put(u.getId(), u);
        }
        return map;
    }

    private String displayName(SysUser u) {
        return (u.getNickname() != null && !u.getNickname().isBlank()) ? u.getNickname() : u.getUsername();
    }

    private String trimToNull(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }

    private void runAfterCommitOrNow(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    public record PreviewPayload(String filename, String mediaType, InputStream stream) {}
}
