package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.SysUser;
import com.smlos.core.entity.WorkgroupKbShare;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.mapper.WorkgroupKbShareMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class KnowledgeBaseService {

    public static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "pdf", "doc", "docx", "txt", "md", "rtf",
            "xls", "xlsx", "csv",
            "ppt", "pptx",
            "png", "jpg", "jpeg", "webp"
    );

    public static final long MAX_FILE_SIZE_BYTES = 50L * 1024L * 1024L;
    private static final DateTimeFormatter YM_FMT = DateTimeFormatter.ofPattern("yyyyMM");

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbSourceFileMapper sourceFileMapper;
    private final KbNodeMapper kbNodeMapper;
    private final SysUserMapper sysUserMapper;
    private final MinioStorageService minioStorageService;
    private final ObjectProvider<AsyncTaskService> asyncTaskServiceProvider;
    private final ObjectProvider<AiPythonClient> aiPythonClientProvider;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private KbPermissionService kbPermissionService;

    @Autowired(required = false)
    private WorkgroupKbShareMapper workgroupKbShareMapper;

    @Autowired(required = false)
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    public KnowledgeBaseService(
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbSourceFileMapper sourceFileMapper,
            KbNodeMapper kbNodeMapper,
            SysUserMapper sysUserMapper,
            MinioStorageService minioStorageService,
            ObjectProvider<AsyncTaskService> asyncTaskServiceProvider,
            ObjectProvider<AiPythonClient> aiPythonClientProvider,
            ObjectMapper objectMapper
    ) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.sourceFileMapper = sourceFileMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.sysUserMapper = sysUserMapper;
        this.minioStorageService = minioStorageService;
        this.asyncTaskServiceProvider = asyncTaskServiceProvider;
        this.aiPythonClientProvider = aiPythonClientProvider;
        this.objectMapper = objectMapper;
    }

    public List<KnowledgeBaseDtos.KbResponse> listKnowledgeBases(
            AuthenticatedUser currentUser,
            String keyword,
            String category,
            String archivedMode,
            String sortBy
    ) {
        Map<Long, KbPermissionService.AccessLevel> sharedMap = kbPermissionService != null
                ? kbPermissionService.resolveSharedKbAccessMap(currentUser.userId())
                : Collections.emptyMap();

        LambdaQueryWrapper<KnowledgeBase> query = new LambdaQueryWrapper<KnowledgeBase>();
        if (sharedMap.isEmpty()) {
            query.eq(KnowledgeBase::getOwnerUserId, currentUser.userId());
        } else {
            query.and(w -> w.eq(KnowledgeBase::getOwnerUserId, currentUser.userId())
                    .or()
                    .in(KnowledgeBase::getId, sharedMap.keySet()));
        }

        if ("active".equalsIgnoreCase(archivedMode)) {
            query.eq(KnowledgeBase::getIsArchived, 0);
        } else if ("archived".equalsIgnoreCase(archivedMode)) {
            query.eq(KnowledgeBase::getIsArchived, 1);
        }

        if (category != null && !category.isBlank()) {
            query.eq(KnowledgeBase::getCategory, category.trim());
        }

        List<KnowledgeBase> list = knowledgeBaseMapper.selectList(query);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().toLowerCase(Locale.ROOT);
            list = list.stream().filter(kb -> matchesKeyword(kb, kw)).toList();
        }

        List<KnowledgeBase> mutable = new ArrayList<>(list);
        if ("createdAt".equalsIgnoreCase(sortBy)) {
            mutable.sort(Comparator.comparing(KnowledgeBase::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())));
        } else if ("name".equalsIgnoreCase(sortBy)) {
            mutable.sort(Comparator.comparing(kb -> kb.getName() != null ? kb.getName().toLowerCase(Locale.ROOT) : ""));
        } else {
            mutable.sort(Comparator.comparing(KnowledgeBase::getLastModifiedAt, Comparator.nullsLast(Comparator.reverseOrder())));
        }

        Map<Long, String> userNames = resolveUserDisplayNames(mutable);
        Map<Long, KbStats> statsMap = batchLoadKbStats(mutable);
        return mutable.stream()
                .map(kb -> {
                    KbPermissionService.AccessLevel level = currentUser.userId().equals(kb.getOwnerUserId())
                            ? KbPermissionService.AccessLevel.OWNER
                            : sharedMap.getOrDefault(kb.getId(), KbPermissionService.AccessLevel.READ);
                    return buildKbResponse(
                            currentUser,
                            kb,
                            userNames.getOrDefault(kb.getLastModifiedBy(), "未知用户"),
                            level,
                            statsMap.get(kb.getId())
                    );
                })
                .toList();
    }

    public KnowledgeBaseDtos.KbResponse getKnowledgeBase(AuthenticatedUser currentUser, Long kbId) {
        KnowledgeBase kb = requireReadableKb(currentUser, kbId);
        KbPermissionService.AccessLevel level = kbPermissionService != null
                ? kbPermissionService.resolveAccessLevel(currentUser, kb)
                : KbPermissionService.AccessLevel.OWNER;
        Map<Long, String> names = resolveUserDisplayNames(List.of(kb));
        return buildKbResponse(currentUser, kb, names.getOrDefault(kb.getLastModifiedBy(), currentUser.username()), level);
    }

    @Transactional
    public KnowledgeBaseDtos.KbResponse createKnowledgeBase(
            AuthenticatedUser currentUser,
            KnowledgeBaseDtos.CreateKbRequest request
    ) {
        LocalDateTime now = LocalDateTime.now();
        KnowledgeBase kb = new KnowledgeBase();
        kb.setOwnerUserId(currentUser.userId());
        kb.setName(request.name().trim());
        kb.setDescription(normalizeOptional(request.description()));
        kb.setCategory(normalizeOptional(request.category()));
        kb.setTagsJson(serializeTags(request.tags()));
        kb.setIsArchived(0);
        kb.setSharedGroupCount(0);
        kb.setLastModifiedBy(currentUser.userId());
        kb.setLastModifiedAt(now);
        knowledgeBaseMapper.insert(kb);

        KnowledgeBase saved = knowledgeBaseMapper.selectById(kb.getId());
        Map<Long, String> names = resolveUserDisplayNames(List.of(saved));
        return buildKbResponse(saved, names.getOrDefault(saved.getLastModifiedBy(), currentUser.username()));
    }

    @Transactional
    public KnowledgeBaseDtos.KbResponse updateKnowledgeBase(
            AuthenticatedUser currentUser,
            Long kbId,
            KnowledgeBaseDtos.UpdateKbRequest request
    ) {
        KnowledgeBase kb = requireManageableKb(currentUser, kbId);
        kb.setName(request.name().trim());
        kb.setDescription(normalizeOptional(request.description()));
        kb.setCategory(normalizeOptional(request.category()));
        kb.setTagsJson(serializeTags(request.tags()));
        kb.setLastModifiedBy(currentUser.userId());
        kb.setLastModifiedAt(LocalDateTime.now());
        knowledgeBaseMapper.updateById(kb);

        KnowledgeBase saved = knowledgeBaseMapper.selectById(kbId);
        KbPermissionService.AccessLevel level = kbPermissionService != null
                ? kbPermissionService.resolveAccessLevel(currentUser, saved)
                : KbPermissionService.AccessLevel.OWNER;
        Map<Long, String> names = resolveUserDisplayNames(List.of(saved));
        return buildKbResponse(currentUser, saved, names.getOrDefault(saved.getLastModifiedBy(), currentUser.username()), level);
    }

    @Transactional
    public KnowledgeBaseDtos.KbResponse toggleArchive(AuthenticatedUser currentUser, Long kbId) {
        KnowledgeBase kb = requireManageableKb(currentUser, kbId);
        kb.setIsArchived(Integer.valueOf(1).equals(kb.getIsArchived()) ? 0 : 1);
        kb.setLastModifiedBy(currentUser.userId());
        kb.setLastModifiedAt(LocalDateTime.now());
        knowledgeBaseMapper.updateById(kb);

        KnowledgeBase saved = knowledgeBaseMapper.selectById(kbId);
        KbPermissionService.AccessLevel level = kbPermissionService != null
                ? kbPermissionService.resolveAccessLevel(currentUser, saved)
                : KbPermissionService.AccessLevel.OWNER;
        Map<Long, String> names = resolveUserDisplayNames(List.of(saved));
        return buildKbResponse(currentUser, saved, names.getOrDefault(saved.getLastModifiedBy(), currentUser.username()), level);
    }

    @Transactional
    public void deleteKnowledgeBase(AuthenticatedUser currentUser, Long kbId) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        if (workgroupKbShareMapper != null) {
            workgroupKbShareMapper.delete(
                    new LambdaQueryWrapper<WorkgroupKbShare>().eq(WorkgroupKbShare::getKbId, kbId)
            );
        }
        List<KbSourceFile> files = sourceFileMapper.selectList(
                new LambdaQueryWrapper<KbSourceFile>().eq(KbSourceFile::getKbId, kbId)
        );
        for (KbSourceFile file : files) {
            sourceFileMapper.deleteById(file.getId());
            removeSourceAfterCommit(file, true);
        }
        kbNodeMapper.delete(new LambdaQueryWrapper<KbNode>().eq(KbNode::getKbId, kbId));
        if (jdbcTemplate != null) {
            // 同步清理关联版本快照、原件批注与工作组暂存审批记录，消除删库后的孤儿数据
            jdbcTemplate.update("DELETE FROM kb_node_version WHERE kb_id = ?", kbId);
            jdbcTemplate.update("DELETE FROM kb_source_annotation WHERE kb_id = ?", kbId);
            jdbcTemplate.update("DELETE FROM kb_file_change_request WHERE kb_id = ?", kbId);
        }
        knowledgeBaseMapper.deleteById(kb.getId());
        Runnable cleanupKbMinioPrefixes = () -> {
            minioStorageService.removeObjectsByPrefixQuietly(minioStorageService.getRawBucket(), "kb/" + kbId + "/images/");
            minioStorageService.removeObjectsByPrefixQuietly(minioStorageService.getRawBucket(), "kb-staging/" + kbId + "/");
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cleanupKbMinioPrefixes.run();
                }
            });
        } else {
            cleanupKbMinioPrefixes.run();
        }
        AiPythonClient pyClient = aiPythonClientProvider.getIfAvailable();
        if (pyClient != null) {
            pyClient.deleteVectorsByKbQuietly(kbId);
        }
    }

    public List<KnowledgeBaseDtos.KbSourceFileResponse> listSourceFiles(AuthenticatedUser currentUser, Long kbId) {
        requireReadableKb(currentUser, kbId);
        List<KbSourceFile> files = sourceFileMapper.selectList(
                new LambdaQueryWrapper<KbSourceFile>()
                        .eq(KbSourceFile::getKbId, kbId)
                        .orderByDesc(KbSourceFile::getCreatedAt)
        );
        AsyncTaskService taskService = asyncTaskServiceProvider.getIfAvailable();
        Map<Long, AsyncTaskService.FileComplexityInfo> complexityMap = taskService != null
                ? taskService.getFileComplexitySummaryMap(kbId)
                : Collections.emptyMap();
        return files.stream()
                .map(f -> toFileResponse(f, complexityMap.getOrDefault(f.getId(), AsyncTaskService.FileComplexityInfo.empty())))
                .toList();
    }

    @Transactional
    public KnowledgeBaseDtos.BatchUploadResponse uploadSourceFiles(
            AuthenticatedUser currentUser,
            Long kbId,
            MultipartFile[] files,
            boolean autoStage2
    ) {
        KnowledgeBase kb = requireDirectFileManageableKb(
                currentUser,
                kbId,
                "工作组编辑者不能直接上传原件，请提交资料上传审核申请"
        );
        if (files == null || files.length == 0) {
            throw BusinessException.badRequest(40040, "请选择至少一个文件上传");
        }

        List<KbSourceFile> uploadedEntities = new ArrayList<>();
        List<KnowledgeBaseDtos.UploadFailureItem> skipped = new ArrayList<>();
        BusinessException singleFileException = null;

        for (MultipartFile file : files) {
            String originalName = sanitizeFilename(file.getOriginalFilename());
            try {
                KbSourceFile saved = processSingleUpload(currentUser, kb, file, originalName, autoStage2);
                uploadedEntities.add(saved);
            } catch (BusinessException ex) {
                if (files.length == 1) {
                    singleFileException = ex;
                }
                skipped.add(new KnowledgeBaseDtos.UploadFailureItem(originalName, ex.getCode(), ex.getMessage()));
            }
        }

        if (singleFileException != null) {
            throw singleFileException;
        }
        if (!uploadedEntities.isEmpty()) {
            kb.setLastModifiedBy(currentUser.userId());
            kb.setLastModifiedAt(LocalDateTime.now());
            knowledgeBaseMapper.updateById(kb);

            AsyncTaskService taskService = asyncTaskServiceProvider.getIfAvailable();
            if (taskService != null) {
                for (KbSourceFile savedFile : uploadedEntities) {
                    taskService.enqueueStage1Parse(currentUser, kb, savedFile);
                }
            }
        }
        List<KnowledgeBaseDtos.KbSourceFileResponse> uploaded = uploadedEntities.stream()
                .map(this::toFileResponse)
                .toList();
        return new KnowledgeBaseDtos.BatchUploadResponse(uploaded, skipped);
    }

    public DownloadedSourceFile openSourceFileForDownload(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId
    ) {
        return openSourceFileForDownload(currentUser, kbId, fileId, null);
    }

    public DownloadedSourceFile openSourceFileForDownload(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            String ifNoneMatch
    ) {
        requireReadableKb(currentUser, kbId);
        KbSourceFile file = sourceFileMapper.selectById(fileId);
        if (file == null || !kbId.equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "未找到该原始资料文件");
        }
        String etag = "\"smlos-dl-" + (file.getContentSha256() != null && !file.getContentSha256().isBlank()
                ? file.getContentSha256().trim()
                : String.valueOf(file.getId())) + "\"";
        if (ifNoneMatch != null && !ifNoneMatch.isBlank()) {
            for (String candidate : ifNoneMatch.split(",")) {
                String trimmed = candidate.trim();
                if ("*".equals(trimmed) || etag.equals(trimmed) || ("W/" + etag).equals(trimmed)) {
                    return new DownloadedSourceFile(
                            file.getOriginalFilename(),
                            file.getMimeType() != null && !file.getMimeType().isBlank()
                                    ? file.getMimeType()
                                    : "application/octet-stream",
                            file.getFileSizeBytes() != null ? file.getFileSizeBytes() : -1L,
                            null,
                            etag,
                            true
                    );
                }
            }
        }
        InputStream stream = minioStorageService.downloadStream(file.getMinioBucket(), file.getMinioObjectKey());
        return new DownloadedSourceFile(
                file.getOriginalFilename(),
                file.getMimeType() != null && !file.getMimeType().isBlank()
                        ? file.getMimeType()
                        : "application/octet-stream",
                file.getFileSizeBytes() != null ? file.getFileSizeBytes() : -1L,
                stream,
                etag,
                false
        );
    }

    /**
     * REQ-003 2.5 删除原文件一致性策略：
     * 默认保留已被人工修改或关联多份资料的知识节点，并标记 source_file_removed = 1；
     * 若 deleteUneditedNodes = true，则一并删除仅由此文件生成且未经人工编辑（is_user_edited = 0）的知识节点。
     */
    @Transactional
    public KnowledgeBaseDtos.FileDeleteResult deleteSourceFile(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            boolean deleteUneditedNodes
    ) {
        KnowledgeBase kb = requireDirectFileManageableKb(
                currentUser,
                kbId,
                "工作组编辑者不能直接删除原件，请提交删除审核申请"
        );
        return deleteSourceFileInternal(currentUser, kb, fileId, deleteUneditedNodes);
    }

    /**
     * 供工作组审批流通过后复用的正式删除原件实现（由调用方提前校验审批权）。
     */
    @Transactional
    public KnowledgeBaseDtos.FileDeleteResult deleteSourceFileInternal(
            AuthenticatedUser operator,
            KnowledgeBase kb,
            Long fileId,
            boolean deleteUneditedNodes
    ) {
        Long kbId = kb.getId();
        KbSourceFile file = sourceFileMapper.selectById(fileId);
        if (file == null || !kbId.equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "未找到该原始资料文件");
        }

        List<KbNode> nodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>().eq(KbNode::getKbId, kbId)
        );
        int deletedNodes = 0;
        int preservedMarked = 0;
        String targetFileIdStr = String.valueOf(fileId);

        for (KbNode node : nodes) {
            Set<String> referencedFileIds = extractAnchorFileIds(node.getSourceAnchorsJson());
            if (!referencedFileIds.contains(targetFileIdStr)) {
                continue;
            }
            boolean onlyFromThisFile = referencedFileIds.size() == 1;
            boolean userEdited = node.isNativeDocument() || Integer.valueOf(1).equals(node.getIsUserEdited());

            if (deleteUneditedNodes && onlyFromThisFile && !userEdited) {
                kbNodeMapper.deleteById(node.getId());
                deletedNodes++;
            } else {
                node.setSourceFileRemoved(1);
                node.setLastModifiedBy(operator.userId());
                kbNodeMapper.updateById(node);
                preservedMarked++;
            }
        }

        sourceFileMapper.deleteById(file.getId());
        removeSourceAfterCommit(file, preservedMarked == 0);
        // 一致性资产清理：若该原件无保留节点继续引用，同步清除解析产生的 MinIO 图片/流程图资产前缀
        AiPythonClient pyClient = aiPythonClientProvider.getIfAvailable();
        if (pyClient != null) {
            pyClient.deleteVectorsByFileQuietly(kbId, fileId);
        }

        kb.setLastModifiedBy(operator.userId());
        kb.setLastModifiedAt(LocalDateTime.now());
        knowledgeBaseMapper.updateById(kb);

        return new KnowledgeBaseDtos.FileDeleteResult(
                String.valueOf(fileId),
                deletedNodes,
                preservedMarked
        );
    }

    /**
     * 供工作组审批流批准上传申请后复用：将暂存字节转正为正式原件并派发阶段 1 异步解析。
     */
    @Transactional
    public KbSourceFile ingestApprovedStagingFile(
            AuthenticatedUser approver,
            KnowledgeBase kb,
            Long originalUploaderUserId,
            String originalFilename,
            String mimeType,
            byte[] bytes,
            boolean autoStage2
    ) {
        String safeName = sanitizeFilename(originalFilename);
        String ext = extractExtension(safeName);
        validateExtensionAndSize(safeName, ext, bytes != null ? bytes.length : 0L);

        String sha256 = computeSha256(bytes);
        KbSourceFile duplicate = sourceFileMapper.selectOne(
                new LambdaQueryWrapper<KbSourceFile>()
                        .eq(KbSourceFile::getKbId, kb.getId())
                        .eq(KbSourceFile::getContentSha256, sha256)
                        .last("LIMIT 1")
        );
        if (duplicate != null) {
            throw BusinessException.conflict(
                    40910,
                    "知识库中已存在内容完全相同的原件「" + duplicate.getOriginalFilename() + "」，无法重复入库"
            );
        }

        String bucket = minioStorageService.getRawBucket();
        String ym = LocalDateTime.now().format(YM_FMT);
        String uniquePrefix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String objectKey = "kb/" + kb.getId() + "/" + ym + "/" + uniquePrefix + "_" + safeName;
        String resolvedMime = resolveMimeType(mimeType, ext);

        minioStorageService.uploadBytes(bucket, objectKey, bytes, resolvedMime);

        KbSourceFile entity = new KbSourceFile();
        entity.setKbId(kb.getId());
        entity.setUploaderUserId(originalUploaderUserId != null ? originalUploaderUserId : approver.userId());
        entity.setOriginalFilename(safeName);
        entity.setFileExt(ext);
        entity.setMimeType(resolvedMime);
        entity.setFileSizeBytes((long) bytes.length);
        entity.setContentSha256(sha256);
        entity.setMinioBucket(bucket);
        entity.setMinioObjectKey(objectKey);
        entity.setStage1Status("UPLOADED");
        entity.setStage2Status(autoStage2 ? "PENDING" : "SKIPPED");
        sourceFileMapper.insert(entity);

        KbSourceFile savedFile = sourceFileMapper.selectById(entity.getId());
        kb.setLastModifiedBy(approver.userId());
        kb.setLastModifiedAt(LocalDateTime.now());
        knowledgeBaseMapper.updateById(kb);

        AsyncTaskService taskService = asyncTaskServiceProvider.getIfAvailable();
        if (taskService != null && savedFile != null) {
            taskService.enqueueStage1Parse(approver, kb, savedFile);
        }
        return savedFile != null ? savedFile : entity;
    }

    KnowledgeBase requireDirectFileManageableKb(AuthenticatedUser currentUser, Long kbId, String forbiddenMessage) {
        if (kbPermissionService != null) {
            return kbPermissionService.requireDirectFileManageAccess(currentUser, kbId, forbiddenMessage);
        }
        return requireOwnedKb(currentUser, kbId);
    }

    void validateExtensionAndSize(String originalName, String ext, long sizeBytes) {
        if (sizeBytes <= 0) {
            throw BusinessException.badRequest(40041, "文件内容为空：" + originalName);
        }
        if (sizeBytes > MAX_FILE_SIZE_BYTES) {
            throw BusinessException.badRequest(40042, "单文件大小不能超过 50MB：" + originalName);
        }
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw BusinessException.badRequest(40043, "不支持的文件格式（." + ext + "）：" + originalName);
        }
    }

    private void removeSourceAfterCommit(KbSourceFile file, boolean removeAssets) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                minioStorageService.removeObjectQuietly(file.getMinioBucket(), file.getMinioObjectKey());
                if (removeAssets) {
                    minioStorageService.removeObjectsByPrefixQuietly(file.getMinioBucket(),
                            "kb-assets/" + file.getKbId() + "/" + file.getId() + "/");
                }
                if ("docx".equals(file.getFileExt()) || "pptx".equals(file.getFileExt())) {
                    minioStorageService.removeObjectsByPrefixQuietly(file.getMinioBucket(), SourcePreviewService.prefix(file));
                }
            }
        });
    }

    public KnowledgeBaseDtos.KbOutlineResponse listKnowledgeBaseNodes(
            AuthenticatedUser currentUser,
            Long kbId,
            String keyword
    ) {
        return listKnowledgeBaseNodes(currentUser, kbId, keyword, true);
    }

    public KnowledgeBaseDtos.KbOutlineResponse listKnowledgeBaseNodes(
            AuthenticatedUser currentUser,
            Long kbId,
            String keyword,
            boolean includeContent
    ) {
        requireReadableKb(currentUser, kbId);
        String kw = keyword != null ? keyword.trim().toLowerCase(Locale.ROOT) : "";
        LambdaQueryWrapper<KbNode> nodeQuery = new LambdaQueryWrapper<KbNode>()
                .eq(KbNode::getKbId, kbId)
                .orderByAsc(KbNode::getParentId)
                .orderByAsc(KbNode::getSortOrder)
                .orderByAsc(KbNode::getId);
        // 轻量目录模式跳过 content_markdown / content_json 超大字段，将详情页首屏载荷从 500KB+ 压缩至 ~10KB
        if (!includeContent && kw.isEmpty()) {
            nodeQuery.select(KbNode.class, info -> {
                String col = info.getColumn();
                return !"content_markdown".equalsIgnoreCase(col) && !"content_json".equalsIgnoreCase(col);
            });
        }
        List<KbNode> allNodes = kbNodeMapper.selectList(nodeQuery);
        if (allNodes.isEmpty()) {
            return new KnowledgeBaseDtos.KbOutlineResponse(String.valueOf(kbId), 0, List.of());
        }

        Map<Long, KbNode> byId = new HashMap<>();
        Map<Long, List<KbNode>> childrenMap = new HashMap<>();
        for (KbNode node : allNodes) {
            byId.put(node.getId(), node);
            long pid = node.getParentId() != null ? node.getParentId() : 0L;
            childrenMap.computeIfAbsent(pid, k -> new ArrayList<>()).add(node);
        }

        Set<Long> visibleIds = null;
        if (!kw.isEmpty()) {
            visibleIds = new HashSet<>();
            for (KbNode node : allNodes) {
                if (matchesNodeKeyword(node, kw)) {
                    // 保留命中节点及其所有祖先节点以维护完整目录树路径
                    Long cur = node.getId();
                    int guard = 0;
                    while (cur != null && cur != 0L && guard++ < 32) {
                        visibleIds.add(cur);
                        KbNode parent = byId.get(cur);
                        cur = parent != null ? parent.getParentId() : null;
                    }
                }
            }
        }

        List<KnowledgeBaseDtos.KbNodeResponse> roots = new ArrayList<>();
        for (KbNode node : allNodes) {
            long pid = node.getParentId() != null ? node.getParentId() : 0L;
            if (pid == 0L || !byId.containsKey(pid)) {
                if (visibleIds == null || visibleIds.contains(node.getId())) {
                    roots.add(buildNodeTreeResponse(node, childrenMap, visibleIds, 0));
                }
            }
        }
        int totalVisible = visibleIds != null ? visibleIds.size() : allNodes.size();
        return new KnowledgeBaseDtos.KbOutlineResponse(String.valueOf(kbId), totalVisible, roots);
    }

    public KnowledgeBaseDtos.KbNodeResponse getKnowledgeBaseNode(
            AuthenticatedUser currentUser,
            Long kbId,
            Long nodeId
    ) {
        requireReadableKb(currentUser, kbId);
        KbNode node = kbNodeMapper.selectOne(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getId, nodeId)
                        .eq(KbNode::getKbId, kbId)
                        .last("LIMIT 1")
        );
        if (node == null) {
            throw BusinessException.notFound(40422, "知识节点不存在");
        }
        return toNodeResponse(node, List.of());
    }

    /**
     * 拉取指定原件的全量解析切片（来自 Qdrant scroll，不限 20/24 条分页截断），
     * 解决 300+ 页大 PDF 仅显示前几个摘要节点的问题。
     */
    public KnowledgeBaseDtos.FileChunksResponse listSourceFileChunks(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId
    ) {
        requireReadableKb(currentUser, kbId);
        KbSourceFile file = sourceFileMapper.selectById(fileId);
        if (file == null || !kbId.equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "未找到该原始资料文件");
        }
        AiPythonClient pyClient = aiPythonClientProvider.getIfAvailable();
        if (pyClient == null) {
            return new KnowledgeBaseDtos.FileChunksResponse(
                    String.valueOf(kbId),
                    String.valueOf(fileId),
                    file.getOriginalFilename(),
                    0,
                    List.of()
            );
        }
        try {
            JsonNode resp = pyClient.fetchFileChunks(kbId, fileId);
            List<KnowledgeBaseDtos.FileChunkItemDto> chunks = new ArrayList<>();
            JsonNode arr = resp != null ? resp.path("chunks") : null;
            if (arr != null && arr.isArray()) {
                for (JsonNode item : arr) {
                    Integer pageNo = item.has("page_no") && !item.get("page_no").isNull()
                            ? item.get("page_no").asInt()
                            : null;
                    chunks.add(new KnowledgeBaseDtos.FileChunkItemDto(
                            item.path("chunk_id").asText(""),
                            item.path("chunk_index").asInt(chunks.size()),
                            pageNo,
                            item.path("location_label").asText(""),
                            item.path("section_title").asText(""),
                            item.path("text").asText("")
                    ));
                }
            }
            return new KnowledgeBaseDtos.FileChunksResponse(
                    String.valueOf(kbId),
                    String.valueOf(fileId),
                    file.getOriginalFilename(),
                    chunks.size(),
                    chunks
            );
        } catch (Exception ex) {
            return new KnowledgeBaseDtos.FileChunksResponse(
                    String.valueOf(kbId),
                    String.valueOf(fileId),
                    file.getOriginalFilename(),
                    0,
                    List.of()
            );
        }
    }

    public List<KnowledgeBaseDtos.SourceAnchorDto> parseSourceAnchors(String anchorsJson) {
        if (anchorsJson == null || anchorsJson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(anchorsJson);
            if (!root.isArray()) {
                return List.of();
            }
            List<KnowledgeBaseDtos.SourceAnchorDto> list = new ArrayList<>();
            for (JsonNode item : root) {
                String fid = item.path("file_id").asText("");
                String fname = item.path("filename").asText("");
                Integer pageNo = item.has("page_no") && !item.get("page_no").isNull()
                        ? item.get("page_no").asInt()
                        : null;
                String loc = item.path("location_label").asText("");
                if (!fid.isBlank() || !fname.isBlank()) {
                    list.add(new KnowledgeBaseDtos.SourceAnchorDto(fid, fname, pageNo, loc));
                }
            }
            return list;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private boolean matchesNodeKeyword(KbNode node, String kw) {
        if (node.getTitle() != null && node.getTitle().toLowerCase(Locale.ROOT).contains(kw)) {
            return true;
        }
        if (node.getSummary() != null && node.getSummary().toLowerCase(Locale.ROOT).contains(kw)) {
            return true;
        }
        return node.getContentMarkdown() != null && node.getContentMarkdown().toLowerCase(Locale.ROOT).contains(kw);
    }

    private KnowledgeBaseDtos.KbNodeResponse buildNodeTreeResponse(
            KbNode node,
            Map<Long, List<KbNode>> childrenMap,
            Set<Long> visibleIds,
            int depth
    ) {
        List<KnowledgeBaseDtos.KbNodeResponse> childResponses = new ArrayList<>();
        if (depth < 16) {
            List<KbNode> children = childrenMap.getOrDefault(node.getId(), List.of());
            for (KbNode child : children) {
                if (visibleIds == null || visibleIds.contains(child.getId())) {
                    childResponses.add(buildNodeTreeResponse(child, childrenMap, visibleIds, depth + 1));
                }
            }
        }
        return toNodeResponse(node, childResponses);
    }

    private KnowledgeBaseDtos.KbNodeResponse toNodeResponse(
            KbNode node,
            List<KnowledgeBaseDtos.KbNodeResponse> children
    ) {
        return new KnowledgeBaseDtos.KbNodeResponse(
                String.valueOf(node.getId()),
                String.valueOf(node.getKbId()),
                String.valueOf(node.getParentId() != null ? node.getParentId() : 0L),
                node.getNodeType(),
                node.getTitle(),
                node.getSummary(),
                node.getContentMarkdown(),
                parseSourceAnchors(node.getSourceAnchorsJson()),
                Integer.valueOf(1).equals(node.getIsUserEdited()),
                Integer.valueOf(1).equals(node.getSourceFileRemoved()),
                node.getSortOrder() != null ? node.getSortOrder() : 0,
                node.getVersion() != null ? node.getVersion() : 1,
                node.getUpdatedAt(),
                node.getAssetOrigin(),
                node.getDocFormat(),
                node.getCreatedBy() == null ? null : node.getCreatedBy().toString(),
                children
        );
    }

    public KnowledgeBase requireReadableKb(AuthenticatedUser currentUser, Long kbId) {
        if (kbPermissionService != null) {
            return kbPermissionService.requireReadAccess(currentUser, kbId);
        }
        return requireOwnedKb(currentUser, kbId);
    }

    public KnowledgeBase requireEditableKb(AuthenticatedUser currentUser, Long kbId) {
        if (kbPermissionService != null) {
            return kbPermissionService.requireEditAccess(currentUser, kbId);
        }
        return requireOwnedKb(currentUser, kbId);
    }

    public KnowledgeBase requireManageableKb(AuthenticatedUser currentUser, Long kbId) {
        if (kbPermissionService != null) {
            return kbPermissionService.requireManageAccess(currentUser, kbId);
        }
        return requireOwnedKb(currentUser, kbId);
    }

    public KnowledgeBase requireOwnedKb(AuthenticatedUser currentUser, Long kbId) {
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            throw BusinessException.notFound(40420, "知识库不存在");
        }
        if (!currentUser.userId().equals(kb.getOwnerUserId())) {
            throw BusinessException.forbidden(40310, "无权访问或操作他人的知识库");
        }
        return kb;
    }

    private KbSourceFile processSingleUpload(
            AuthenticatedUser currentUser,
            KnowledgeBase kb,
            MultipartFile file,
            String originalName,
            boolean autoStage2
    ) {
        if (file.isEmpty()) {
            throw BusinessException.badRequest(40041, "文件内容为空：" + originalName);
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw BusinessException.badRequest(40042, "单文件大小不能超过 50MB：" + originalName);
        }

        String ext = extractExtension(originalName);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw BusinessException.badRequest(40043, "不支持的文件格式（." + ext + "）：" + originalName);
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw BusinessException.badRequest(40044, "读取上传文件流失败：" + originalName);
        }

        String sha256 = computeSha256(bytes);
        KbSourceFile duplicate = sourceFileMapper.selectOne(
                new LambdaQueryWrapper<KbSourceFile>()
                        .eq(KbSourceFile::getKbId, kb.getId())
                        .eq(KbSourceFile::getContentSha256, sha256)
                        .last("LIMIT 1")
        );
        if (duplicate != null) {
            throw BusinessException.conflict(
                    40910,
                    "知识库中已存在内容完全相同的原件「" + duplicate.getOriginalFilename() + "」，已跳过重复上传"
            );
        }

        String bucket = minioStorageService.getRawBucket();
        String ym = LocalDateTime.now().format(YM_FMT);
        String uniquePrefix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String objectKey = "kb/" + kb.getId() + "/" + ym + "/" + uniquePrefix + "_" + originalName;
        String mimeType = resolveMimeType(file.getContentType(), ext);

        minioStorageService.uploadBytes(bucket, objectKey, bytes, mimeType);

        KbSourceFile entity = new KbSourceFile();
        entity.setKbId(kb.getId());
        entity.setUploaderUserId(currentUser.userId());
        entity.setOriginalFilename(originalName);
        entity.setFileExt(ext);
        entity.setMimeType(mimeType);
        entity.setFileSizeBytes((long) bytes.length);
        entity.setContentSha256(sha256);
        entity.setMinioBucket(bucket);
        entity.setMinioObjectKey(objectKey);
        entity.setStage1Status("UPLOADED");
        entity.setStage2Status(autoStage2 ? "PENDING" : "SKIPPED");
        sourceFileMapper.insert(entity);

        return sourceFileMapper.selectById(entity.getId());
    }

    private record KbStats(long fileCount, long totalSize, long nodeCount) {}

    private Map<Long, KbStats> batchLoadKbStats(List<KnowledgeBase> kbs) {
        if (kbs == null || kbs.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> kbIds = kbs.stream().map(KnowledgeBase::getId).toList();
        Map<Long, long[]> fileAgg = new HashMap<>();
        List<KbSourceFile> allFiles = sourceFileMapper.selectList(
                new LambdaQueryWrapper<KbSourceFile>()
                        .select(KbSourceFile::getKbId, KbSourceFile::getFileSizeBytes)
                        .in(KbSourceFile::getKbId, kbIds)
        );
        if (allFiles != null) {
            for (KbSourceFile f : allFiles) {
                long[] pair = fileAgg.computeIfAbsent(f.getKbId(), k -> new long[2]);
                pair[0] += 1;
                pair[1] += (f.getFileSizeBytes() != null ? f.getFileSizeBytes() : 0L);
            }
        }
        Map<Long, Long> nodeAgg = new HashMap<>();
        List<KbNode> allNodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>()
                        .select(KbNode::getKbId)
                        .in(KbNode::getKbId, kbIds)
        );
        if (allNodes != null) {
            for (KbNode n : allNodes) {
                nodeAgg.merge(n.getKbId(), 1L, Long::sum);
            }
        }
        Map<Long, KbStats> out = new HashMap<>(kbIds.size());
        for (Long id : kbIds) {
            long[] f = fileAgg.getOrDefault(id, new long[2]);
            out.put(id, new KbStats(f[0], f[1], nodeAgg.getOrDefault(id, 0L)));
        }
        return out;
    }

    private KnowledgeBaseDtos.KbResponse buildKbResponse(KnowledgeBase kb, String modifierName) {
        return buildKbResponse(null, kb, modifierName, KbPermissionService.AccessLevel.OWNER, null);
    }

    private KnowledgeBaseDtos.KbResponse buildKbResponse(
            AuthenticatedUser currentUser,
            KnowledgeBase kb,
            String modifierName,
            KbPermissionService.AccessLevel level
    ) {
        return buildKbResponse(currentUser, kb, modifierName, level, null);
    }

    private KnowledgeBaseDtos.KbResponse buildKbResponse(
            AuthenticatedUser currentUser,
            KnowledgeBase kb,
            String modifierName,
            KbPermissionService.AccessLevel level,
            KbStats preloadedStats
    ) {
        long fileCount;
        long totalSize;
        Long nodeCount;
        if (preloadedStats != null) {
            fileCount = preloadedStats.fileCount();
            totalSize = preloadedStats.totalSize();
            nodeCount = preloadedStats.nodeCount();
        } else {
            List<KbSourceFile> files = sourceFileMapper.selectList(
                    new LambdaQueryWrapper<KbSourceFile>()
                            .select(KbSourceFile::getId, KbSourceFile::getFileSizeBytes)
                            .eq(KbSourceFile::getKbId, kb.getId())
            );
            fileCount = files.size();
            totalSize = files.stream()
                    .mapToLong(f -> f.getFileSizeBytes() != null ? f.getFileSizeBytes() : 0L)
                    .sum();
            nodeCount = kbNodeMapper.selectCount(
                    new LambdaQueryWrapper<KbNode>().eq(KbNode::getKbId, kb.getId())
            );
        }
        KbPermissionService.AccessLevel eff = level != null ? level : KbPermissionService.AccessLevel.OWNER;
        boolean canDirectManage = (currentUser == null || kbPermissionService == null)
                ? eff.atLeast(KbPermissionService.AccessLevel.MANAGE)
                : kbPermissionService.canDirectManageSourceFiles(currentUser, kb);
        Long approvalGroupId = (!canDirectManage && eff.atLeast(KbPermissionService.AccessLevel.EDIT)
                && currentUser != null && kbPermissionService != null)
                ? kbPermissionService.findApprovalGroupIdForEditor(currentUser, kb)
                : null;
        boolean canRequestFileChange = approvalGroupId != null;

        return new KnowledgeBaseDtos.KbResponse(
                String.valueOf(kb.getId()),
                String.valueOf(kb.getOwnerUserId()),
                kb.getName(),
                kb.getDescription(),
                kb.getCategory(),
                parseTags(kb.getTagsJson()),
                Integer.valueOf(1).equals(kb.getIsArchived()),
                kb.getSharedGroupCount() != null ? kb.getSharedGroupCount() : 0,
                fileCount,
                nodeCount != null ? nodeCount : 0L,
                totalSize,
                String.valueOf(kb.getLastModifiedBy()),
                modifierName,
                kb.getLastModifiedAt(),
                kb.getCreatedAt(),
                kb.getUpdatedAt(),
                eff.name(),
                eff.atLeast(KbPermissionService.AccessLevel.EDIT),
                canDirectManage,
                eff.atLeast(KbPermissionService.AccessLevel.OWNER),
                canRequestFileChange,
                approvalGroupId != null ? String.valueOf(approvalGroupId) : null
        );
    }

    private KnowledgeBaseDtos.KbSourceFileResponse toFileResponse(KbSourceFile file) {
        return toFileResponse(file, AsyncTaskService.FileComplexityInfo.empty());
    }

    private KnowledgeBaseDtos.KbSourceFileResponse toFileResponse(
            KbSourceFile file,
            AsyncTaskService.FileComplexityInfo complexity
    ) {
        return new KnowledgeBaseDtos.KbSourceFileResponse(
                String.valueOf(file.getId()),
                String.valueOf(file.getKbId()),
                String.valueOf(file.getUploaderUserId()),
                file.getOriginalFilename(),
                file.getFileExt(),
                file.getMimeType(),
                file.getFileSizeBytes() != null ? file.getFileSizeBytes() : 0L,
                file.getContentSha256(),
                file.getPageCount(),
                file.getStage1Status(),
                file.getStage2Status(),
                file.getPreviewStatus(),
                file.getPreviewAttempt(),
                file.getParseError(),
                file.getCreatedAt(),
                file.getUpdatedAt(),
                complexity.complexPageCount(),
                complexity.formulaPageCount(),
                complexity.scannedPageCount(),
                complexity.visionEnhanced()
        );
    }

    private Map<Long, String> resolveUserDisplayNames(List<KnowledgeBase> list) {
        Set<Long> userIds = new HashSet<>();
        for (KnowledgeBase kb : list) {
            if (kb.getLastModifiedBy() != null) {
                userIds.add(kb.getLastModifiedBy());
            }
        }
        if (userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<SysUser> users = sysUserMapper.selectByIds(userIds);
        Map<Long, String> map = new HashMap<>();
        for (SysUser user : users) {
            String display = (user.getNickname() != null && !user.getNickname().isBlank())
                    ? user.getNickname()
                    : user.getUsername();
            map.put(user.getId(), display);
        }
        return map;
    }

    private boolean matchesKeyword(KnowledgeBase kb, String kw) {
        if (kb.getName() != null && kb.getName().toLowerCase(Locale.ROOT).contains(kw)) {
            return true;
        }
        if (kb.getDescription() != null && kb.getDescription().toLowerCase(Locale.ROOT).contains(kw)) {
            return true;
        }
        if (kb.getCategory() != null && kb.getCategory().toLowerCase(Locale.ROOT).contains(kw)) {
            return true;
        }
        for (String tag : parseTags(kb.getTagsJson())) {
            if (tag.toLowerCase(Locale.ROOT).contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private String serializeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return "[]";
        }
        Set<String> deduped = new LinkedHashSet<>();
        for (String tag : tags) {
            if (tag != null && !tag.isBlank()) {
                deduped.add(tag.trim());
            }
        }
        try {
            return objectMapper.writeValueAsString(deduped);
        } catch (Exception ex) {
            return "[]";
        }
    }

    private List<String> parseTags(String tagsJson) {
        if (tagsJson == null || tagsJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(tagsJson, new TypeReference<List<String>>() {});
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private Set<String> extractAnchorFileIds(String anchorsJson) {
        if (anchorsJson == null || anchorsJson.isBlank()) {
            return Collections.emptySet();
        }
        Set<String> ids = new HashSet<>();
        try {
            JsonNode root = objectMapper.readTree(anchorsJson);
            if (root.isArray()) {
                for (JsonNode item : root) {
                    String fid = item.path("file_id").asText("");
                    if (fid.isBlank()) {
                        fid = item.path("fileId").asText("");
                    }
                    if (!fid.isBlank()) {
                        ids.add(fid);
                    }
                }
            }
        } catch (Exception ignored) {
            // ignore malformed anchor json
        }
        return ids;
    }

    String sanitizeFilename(String rawName) {
        String name = (rawName == null || rawName.isBlank()) ? "unnamed_file" : rawName.trim();
        name = name.replace("\\", "/");
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replace("..", "").trim();
        if (name.isEmpty()) {
            return "unnamed_file";
        }
        return name.length() > 200 ? name.substring(name.length() - 200) : name;
    }

    String extractExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot <= 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    String computeSha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    String resolveMimeType(String clientContentType, String ext) {
        // 严禁信任客户端上传的 Content-Type（防止伪造 text/html 或畸形 MIME 引发下载 500/XSS），统一按白名单扩展名映射
        String safeExt = ext != null ? ext.trim().toLowerCase(Locale.ROOT) : "";
        return switch (safeExt) {
            case "pdf" -> "application/pdf";
            case "md" -> "text/markdown; charset=utf-8";
            case "txt" -> "text/plain; charset=utf-8";
            case "csv" -> "text/csv; charset=utf-8";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            default -> "application/octet-stream";
        };
    }

    private String normalizeOptional(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public record DownloadedSourceFile(
            String filename,
            String mimeType,
            long contentLength,
            InputStream stream,
            String etag,
            boolean notModified
    ) {}
}
