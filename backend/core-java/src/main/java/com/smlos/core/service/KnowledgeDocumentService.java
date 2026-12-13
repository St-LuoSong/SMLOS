package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.KnowledgeDocumentDtos;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbNodeVersion;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.SysUser;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbNodeVersionMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * TASK-015 在线知识文档编辑、版本历史管理、乐观锁冲突快照、编辑态占用提示、
 * MinIO 授权图片留存与 Qdrant 增量向量更新服务（REQ-003 2.6 / ADR-007 / ADR-010）。
 */
@Service
public class KnowledgeDocumentService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeDocumentService.class);
    private static final long MAX_IMAGE_SIZE_BYTES = 10L * 1024 * 1024;
    private static final Set<String> ALLOWED_IMAGE_EXTS = Set.of("png", "jpg", "jpeg", "webp", "gif");
    private static final Pattern SAFE_IMAGE_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{8,64}\\.(png|jpg|jpeg|webp|gif)$");
    private static final Pattern SAFE_ASSET_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{2,120}\\.(png|jpg|jpeg|webp|gif)$");
    private static final long EDIT_PRESENCE_TTL_MILLIS = 60_000L;

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbNodeMapper kbNodeMapper;
    private final KbNodeVersionMapper kbNodeVersionMapper;
    private final SysUserMapper sysUserMapper;
    private final KnowledgeBaseService knowledgeBaseService;
    private final AiProviderService aiProviderService;
    private final MinioStorageService minioStorageService;
    private final ObjectProvider<AiPythonClient> aiPythonClientProvider;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private KbPermissionService kbPermissionService;

    public KnowledgeDocumentService(
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbNodeMapper kbNodeMapper,
            KbNodeVersionMapper kbNodeVersionMapper,
            SysUserMapper sysUserMapper,
            KnowledgeBaseService knowledgeBaseService,
            AiProviderService aiProviderService,
            MinioStorageService minioStorageService,
            ObjectProvider<AiPythonClient> aiPythonClientProvider,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectMapper objectMapper
    ) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.kbNodeVersionMapper = kbNodeVersionMapper;
        this.sysUserMapper = sysUserMapper;
        this.knowledgeBaseService = knowledgeBaseService;
        this.aiProviderService = aiProviderService;
        this.minioStorageService = minioStorageService;
        this.aiPythonClientProvider = aiPythonClientProvider;
        this.redisTemplateProvider = redisTemplateProvider;
        this.objectMapper = objectMapper;
    }

    public KnowledgeDocumentDtos.NodeDocumentResponse getNodeDocument(
            AuthenticatedUser currentUser,
            Long kbId,
            Long nodeId
    ) {
        requireReadableKb(currentUser, kbId);
        KbNode node = requireNodeInKb(kbId, nodeId);
        List<KnowledgeDocumentDtos.ActiveEditorDto> activeEditors = listActiveEditors(nodeId, currentUser.userId());
        return toDocumentResponse(node, activeEditors, null, "READY");
    }

    public List<KnowledgeDocumentDtos.ActiveEditorDto> heartbeatEditing(
            AuthenticatedUser currentUser,
            Long kbId,
            Long nodeId
    ) {
        requireOwnedKb(currentUser, kbId);
        requireNodeInKb(kbId, nodeId);
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return List.of();
        }
        try {
            String key = editingPresenceKey(nodeId);
            String displayName = resolveSingleUserDisplayName(currentUser.userId(), currentUser.username());
            String value = displayName + "|" + System.currentTimeMillis();
            redis.opsForHash().put(key, String.valueOf(currentUser.userId()), value);
            redis.expire(key, Duration.ofSeconds(90));
        } catch (Exception ex) {
            log.debug("Failed to write editing presence heartbeat for nodeId={}: {}", nodeId, ex.getMessage());
        }
        return listActiveEditors(nodeId, currentUser.userId());
    }

    public void leaveEditing(AuthenticatedUser currentUser, Long kbId, Long nodeId) {
        requireOwnedKb(currentUser, kbId);
        requireNodeInKb(kbId, nodeId);
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            redis.opsForHash().delete(editingPresenceKey(nodeId), String.valueOf(currentUser.userId()));
        } catch (Exception ex) {
            log.debug("Failed to clear editing presence for nodeId={}: {}", nodeId, ex.getMessage());
        }
    }

    @Transactional
    public KnowledgeDocumentDtos.NodeDocumentResponse saveNodeDocument(
            AuthenticatedUser currentUser,
            Long kbId,
            Long nodeId,
            KnowledgeDocumentDtos.SaveNodeDocumentRequest request
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        KbNode node = requireNodeInKb(kbId, nodeId);
        requireWritableDocument(node);
        boolean forceOverwrite = Boolean.TRUE.equals(request.forceOverwrite());

        if (!forceOverwrite
                && request.expectedVersion() != null
                && node.getVersion() != null
                && !request.expectedVersion().equals(node.getVersion())) {
            throw buildVersionConflict(node);
        }

        // 首次保存前若尚未留存基线版本，自动记录当前版本快照，确保用户始终可回退到编辑前状态
        ensureBaselineVersionExists(node, currentUser.userId());

        if (request.title() != null && !request.title().isBlank()) {
            node.setTitle(request.title().trim());
        }
        if (request.summary() != null) {
            node.setSummary(trimToNull(request.summary()));
        }
        if (request.contentMarkdown() != null) {
            node.setContentMarkdown(request.contentMarkdown());
        }
        if (request.contentJson() != null) {
            node.setContentJson(serializeContentJson(request.contentJson()));
        }
        node.setIsUserEdited(1);
        node.setLastModifiedBy(currentUser.userId());

        int updatedRows = kbNodeMapper.updateById(node);
        if (updatedRows == 0) {
            KbNode latest = kbNodeMapper.selectById(nodeId);
            throw buildVersionConflict(latest != null ? latest : node);
        }

        KbNode saved = kbNodeMapper.selectById(nodeId);
        KbNode effective = saved != null ? saved : node;

        String changeSummary = trimToNull(request.changeSummary());
        if (changeSummary == null) {
            changeSummary = forceOverwrite ? "冲突后强制覆盖保存" : "在线文档编辑保存";
        }
        insertVersionSnapshot(effective, currentUser.userId(), changeSummary);
        touchKb(kb, currentUser.userId());

        VectorSyncOutcome syncOutcome = syncNodeVectorsIncremental(currentUser, effective);
        List<KnowledgeDocumentDtos.ActiveEditorDto> activeEditors = listActiveEditors(nodeId, currentUser.userId());
        return toDocumentResponse(effective, activeEditors, syncOutcome.indexedChunks(), syncOutcome.status());
    }

    public List<KnowledgeDocumentDtos.NodeVersionItemDto> listNodeVersions(
            AuthenticatedUser currentUser,
            Long kbId,
            Long nodeId
    ) {
        requireReadableKb(currentUser, kbId);
        requireNodeInKb(kbId, nodeId);

        List<KbNodeVersion> versions = kbNodeVersionMapper.selectList(
                new LambdaQueryWrapper<KbNodeVersion>()
                        .eq(KbNodeVersion::getKbId, kbId)
                        .eq(KbNodeVersion::getNodeId, nodeId)
                        .orderByDesc(KbNodeVersion::getVersionNo)
                        .orderByDesc(KbNodeVersion::getId)
        );
        if (versions.isEmpty()) {
            return List.of();
        }

        Set<Long> editorIds = new HashSet<>();
        for (KbNodeVersion ver : versions) {
            if (ver.getEditorUserId() != null) {
                editorIds.add(ver.getEditorUserId());
            }
        }
        Map<Long, String> nameMap = resolveUserDisplayNames(editorIds);

        List<KnowledgeDocumentDtos.NodeVersionItemDto> result = new ArrayList<>(versions.size());
        for (KbNodeVersion ver : versions) {
            result.add(new KnowledgeDocumentDtos.NodeVersionItemDto(
                    String.valueOf(ver.getId()),
                    String.valueOf(ver.getNodeId()),
                    ver.getVersionNo() != null ? ver.getVersionNo() : 1,
                    ver.getTitle(),
                    ver.getSummary(),
                    ver.getContentMarkdown(),
                    parseContentJson(ver.getContentJson()),
                    ver.getChangeSummary(),
                    ver.getEditorUserId() != null ? String.valueOf(ver.getEditorUserId()) : "",
                    nameMap.getOrDefault(ver.getEditorUserId(), "用户"),
                    ver.getCreatedAt()
            ));
        }
        return result;
    }

    @Transactional
    public KnowledgeDocumentDtos.NodeDocumentResponse restoreNodeVersion(
            AuthenticatedUser currentUser,
            Long kbId,
            Long nodeId,
            Long versionId,
            KnowledgeDocumentDtos.RestoreVersionRequest request
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        KbNode node = requireNodeInKb(kbId, nodeId);
        requireWritableDocument(node);

        if (request != null
                && request.expectedVersion() != null
                && node.getVersion() != null
                && !request.expectedVersion().equals(node.getVersion())) {
            throw buildVersionConflict(node);
        }

        KbNodeVersion target = kbNodeVersionMapper.selectOne(
                new LambdaQueryWrapper<KbNodeVersion>()
                        .eq(KbNodeVersion::getId, versionId)
                        .eq(KbNodeVersion::getKbId, kbId)
                        .eq(KbNodeVersion::getNodeId, nodeId)
                        .last("LIMIT 1")
        );
        if (target == null) {
            throw BusinessException.notFound(40423, "目标历史版本不存在");
        }

        ensureBaselineVersionExists(node, currentUser.userId());

        node.setTitle(target.getTitle());
        node.setSummary(target.getSummary());
        node.setContentMarkdown(target.getContentMarkdown());
        node.setContentJson(target.getContentJson());
        node.setIsUserEdited(1);
        node.setLastModifiedBy(currentUser.userId());

        int updatedRows = kbNodeMapper.updateById(node);
        if (updatedRows == 0) {
            KbNode latest = kbNodeMapper.selectById(nodeId);
            throw buildVersionConflict(latest != null ? latest : node);
        }

        KbNode saved = kbNodeMapper.selectById(nodeId);
        KbNode effective = saved != null ? saved : node;

        String note = request != null ? trimToNull(request.changeSummary()) : null;
        if (note == null) {
            note = "回滚至历史版本 v" + target.getVersionNo();
        }
        insertVersionSnapshot(effective, currentUser.userId(), note);
        touchKb(kb, currentUser.userId());

        VectorSyncOutcome syncOutcome = syncNodeVectorsIncremental(currentUser, effective);
        List<KnowledgeDocumentDtos.ActiveEditorDto> activeEditors = listActiveEditors(nodeId, currentUser.userId());
        return toDocumentResponse(effective, activeEditors, syncOutcome.indexedChunks(), syncOutcome.status());
    }

    public KnowledgeDocumentDtos.KbImageUploadResponse uploadKbImage(
            AuthenticatedUser currentUser,
            Long kbId,
            MultipartFile file
    ) {
        requireOwnedKb(currentUser, kbId);
        if (file == null || file.isEmpty()) {
            throw BusinessException.badRequest(40034, "请选择要上传的图片文件");
        }
        if (file.getSize() > MAX_IMAGE_SIZE_BYTES) {
            throw BusinessException.badRequest(40035, "单张图片大小不能超过 10 MB");
        }

        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename().trim() : "image.png";
        String ext = extractImageExt(originalName, file.getContentType());
        if (!ALLOWED_IMAGE_EXTS.contains(ext)) {
            throw BusinessException.badRequest(40036, "仅支持 PNG / JPG / JPEG / WEBP / GIF 格式图片");
        }

        String imageId = UUID.randomUUID().toString().replace("-", "") + "." + ext;
        String objectKey = buildImageObjectKey(kbId, imageId);
        String mimeType = resolveImageMimeType(ext);

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception ex) {
            throw BusinessException.badRequest(40037, "读取上传图片内容失败");
        }

        minioStorageService.uploadBytes(minioStorageService.getRawBucket(), objectKey, bytes, mimeType);
        String url = "/api/v1/knowledge-bases/" + kbId + "/images/" + imageId;
        return new KnowledgeDocumentDtos.KbImageUploadResponse(
                imageId,
                objectKey,
                url,
                originalName,
                mimeType,
                bytes.length
        );
    }

    public DownloadedKbImage openKbImage(
            AuthenticatedUser currentUser,
            Long kbId,
            String imageId
    ) {
        requireReadableKb(currentUser, kbId);
        if (imageId == null || !SAFE_IMAGE_ID_PATTERN.matcher(imageId).matches()) {
            throw BusinessException.badRequest(40038, "非法的图片资源标识");
        }
        String ext = imageId.substring(imageId.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String objectKey = buildImageObjectKey(kbId, imageId);
        InputStream stream = minioStorageService.downloadStream(minioStorageService.getRawBucket(), objectKey);
        return new DownloadedKbImage(imageId, resolveImageMimeType(ext), stream);
    }

    /**
     * 受鉴权读取解析流水线提取的文档图片/流程图资产（kb-assets/{kbId}/{fileId}/{assetName}）。
     */
    public DownloadedKbImage openParsedAsset(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            String assetName
    ) {
        requireReadableKb(currentUser, kbId);
        if (fileId == null || fileId <= 0) {
            throw BusinessException.badRequest(40039, "非法的源文件标识");
        }
        if (assetName == null
                || assetName.contains("..")
                || assetName.contains("/")
                || assetName.contains("\\")
                || !SAFE_ASSET_NAME_PATTERN.matcher(assetName).matches()) {
            throw BusinessException.badRequest(40040, "非法的文档资产文件名");
        }
        String ext = assetName.substring(assetName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String objectKey = "kb-assets/" + kbId + "/" + fileId + "/" + assetName;
        InputStream stream = minioStorageService.downloadStream(minioStorageService.getRawBucket(), objectKey);
        return new DownloadedKbImage(assetName, resolveImageMimeType(ext), stream);
    }

    private VectorSyncOutcome syncNodeVectorsIncremental(AuthenticatedUser currentUser, KbNode node) {
        AiPythonClient pyClient = aiPythonClientProvider.getIfAvailable();
        if (pyClient == null) {
            return new VectorSyncOutcome(0, "DEGRADED");
        }
        String contentMd = node.getContentMarkdown() != null ? node.getContentMarkdown() : "";
        String summary = node.getSummary() != null ? node.getSummary() : "";
        if (contentMd.isBlank() && summary.isBlank() && (node.getTitle() == null || node.getTitle().isBlank())) {
            pyClient.deleteVectorsByNodeQuietly(node.getKbId(), node.getId());
            return new VectorSyncOutcome(0, "SKIPPED_EMPTY");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kb_id", String.valueOf(node.getKbId()));
        payload.put("node_id", String.valueOf(node.getId()));
        payload.put("title", node.getTitle() != null ? node.getTitle() : "未命名知识文档");
        payload.put("summary", summary);
        payload.put("content_markdown", contentMd);
        payload.put("version", node.getVersion() != null ? node.getVersion() : 1);

        try {
            AiProviderService.ResolvedProviderRuntime embRuntime = aiProviderService.resolveRuntimeProvider(
                    currentUser,
                    "EMBEDDING",
                    null,
                    "DOC_REINDEX"
            );
            if (embRuntime != null) {
                Map<String, Object> emb = new LinkedHashMap<>();
                emb.put("litellm_model", embRuntime.litellmModel());
                emb.put("api_base", embRuntime.config().getBaseUrl());
                emb.put("api_key", embRuntime.decryptedApiKey());
                payload.put("embedding_provider", emb);
            }
        } catch (Exception ignored) {
            // 未配置外部 Embedding 时使用 ai-python 本地混合向量，保障开箱即用
        }

        try {
            JsonNode res = pyClient.upsertNodeVectors(payload);
            int indexed = res != null ? res.path("indexed_chunks").asInt(0) : 0;
            return new VectorSyncOutcome(indexed, indexed > 0 ? "SYNCED" : "SKIPPED_EMPTY");
        } catch (Exception ex) {
            log.warn("Incremental vector upsert failed for kbId={} nodeId={}: {}",
                    node.getKbId(), node.getId(), ex.getMessage());
            return new VectorSyncOutcome(0, "DEGRADED");
        }
    }

    private void ensureBaselineVersionExists(KbNode node, Long fallbackUserId) {
        Long existingCount = kbNodeVersionMapper.selectCount(
                new LambdaQueryWrapper<KbNodeVersion>()
                        .eq(KbNodeVersion::getKbId, node.getKbId())
                        .eq(KbNodeVersion::getNodeId, node.getId())
        );
        if (existingCount != null && existingCount > 0L) {
            return;
        }
        Long editorId = node.getLastModifiedBy() != null ? node.getLastModifiedBy() : fallbackUserId;
        insertVersionSnapshot(node, editorId, "编辑前初始基线快照");
    }

    private void insertVersionSnapshot(KbNode node, Long editorUserId, String changeSummary) {
        KbNodeVersion snapshot = new KbNodeVersion();
        snapshot.setKbId(node.getKbId());
        snapshot.setNodeId(node.getId());
        snapshot.setVersionNo(node.getVersion() != null ? node.getVersion() : 1);
        snapshot.setTitle(node.getTitle() != null ? node.getTitle() : "未命名知识文档");
        snapshot.setSummary(node.getSummary());
        snapshot.setContentMarkdown(node.getContentMarkdown());
        snapshot.setContentJson(node.getContentJson());
        snapshot.setChangeSummary(changeSummary);
        snapshot.setEditorUserId(editorUserId);
        kbNodeVersionMapper.insert(snapshot);
    }

    private BusinessException buildVersionConflict(KbNode latest) {
        int latestVer = latest.getVersion() != null ? latest.getVersion() : 1;
        String editorName = resolveSingleUserDisplayName(latest.getLastModifiedBy(), "协作者");
        KnowledgeDocumentDtos.VersionConflictSnapshot snapshot = new KnowledgeDocumentDtos.VersionConflictSnapshot(
                latestVer,
                latest.getTitle(),
                latest.getSummary(),
                latest.getContentMarkdown(),
                parseContentJson(latest.getContentJson()),
                editorName,
                latest.getUpdatedAt()
        );
        return BusinessException.conflictWithData(
                40930,
                "文档已被其他编辑更新至版本 v" + latestVer + "，请对比最新内容后再选择合并、覆盖或另存为新节点",
                snapshot
        );
    }

    private List<KnowledgeDocumentDtos.ActiveEditorDto> listActiveEditors(Long nodeId, Long currentUserId) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return List.of();
        }
        try {
            String key = editingPresenceKey(nodeId);
            Map<Object, Object> entries = redis.opsForHash().entries(key);
            if (entries == null || entries.isEmpty()) {
                return List.of();
            }
            long now = System.currentTimeMillis();
            List<KnowledgeDocumentDtos.ActiveEditorDto> active = new ArrayList<>();
            List<Object> staleKeys = new ArrayList<>();
            for (Map.Entry<Object, Object> entry : entries.entrySet()) {
                String uid = String.valueOf(entry.getKey());
                String raw = String.valueOf(entry.getValue());
                int sep = raw.lastIndexOf('|');
                if (sep <= 0) {
                    staleKeys.add(entry.getKey());
                    continue;
                }
                String name = raw.substring(0, sep);
                long ts;
                try {
                    ts = Long.parseLong(raw.substring(sep + 1));
                } catch (NumberFormatException ex) {
                    staleKeys.add(entry.getKey());
                    continue;
                }
                if (now - ts > EDIT_PRESENCE_TTL_MILLIS) {
                    staleKeys.add(entry.getKey());
                    continue;
                }
                active.add(new KnowledgeDocumentDtos.ActiveEditorDto(
                        uid,
                        name,
                        Instant.ofEpochMilli(ts).toString(),
                        uid.equals(String.valueOf(currentUserId))
                ));
            }
            if (!staleKeys.isEmpty()) {
                redis.opsForHash().delete(key, staleKeys.toArray());
            }
            return active;
        } catch (Exception ex) {
            log.debug("Failed to read editing presence for nodeId={}: {}", nodeId, ex.getMessage());
            return List.of();
        }
    }

    private KnowledgeDocumentDtos.NodeDocumentResponse toDocumentResponse(
            KbNode node,
            List<KnowledgeDocumentDtos.ActiveEditorDto> activeEditors,
            Integer indexedChunks,
            String vectorSyncStatus
    ) {
        Long versionCountRaw = kbNodeVersionMapper.selectCount(
                new LambdaQueryWrapper<KbNodeVersion>()
                        .eq(KbNodeVersion::getKbId, node.getKbId())
                        .eq(KbNodeVersion::getNodeId, node.getId())
        );
        int versionCount = versionCountRaw != null ? versionCountRaw.intValue() : 0;
        String editorName = resolveSingleUserDisplayName(node.getLastModifiedBy(), "用户");

        return new KnowledgeDocumentDtos.NodeDocumentResponse(
                String.valueOf(node.getId()),
                String.valueOf(node.getKbId()),
                node.getParentId() != null ? String.valueOf(node.getParentId()) : "0",
                node.getNodeType(),
                node.getTitle(),
                node.getSummary(),
                node.getContentMarkdown(),
                parseContentJson(node.getContentJson()),
                knowledgeBaseService.parseSourceAnchors(node.getSourceAnchorsJson()),
                Integer.valueOf(1).equals(node.getIsUserEdited()),
                Integer.valueOf(1).equals(node.getSourceFileRemoved()),
                node.getVersion() != null ? node.getVersion() : 1,
                node.getLastModifiedBy() != null ? String.valueOf(node.getLastModifiedBy()) : "",
                editorName,
                node.getUpdatedAt(),
                versionCount,
                activeEditors,
                indexedChunks,
                vectorSyncStatus,
                node.getDocFormat() != null && !node.getDocFormat().isBlank() ? node.getDocFormat() : "RICH_TEXT",
                node.getCreatedBy() != null ? String.valueOf(node.getCreatedBy()) : null
        );
    }

    private static void requireWritableDocument(KbNode node) {
        if (!node.isNativeDocument()) {
            throw BusinessException.forbidden(40370, "原件解析节点只读，请在自建文档中编辑");
        }
    }

    private KnowledgeBase requireReadableKb(AuthenticatedUser currentUser, Long kbId) {
        if (kbPermissionService != null) {
            return kbPermissionService.requireReadAccess(currentUser, kbId);
        }
        return requireOwnedKb(currentUser, kbId);
    }

    private KnowledgeBase requireOwnedKb(AuthenticatedUser currentUser, Long kbId) {
        if (kbPermissionService != null) {
            return kbPermissionService.requireEditAccess(currentUser, kbId);
        }
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            throw BusinessException.notFound(40420, "课程知识库不存在");
        }
        if (!currentUser.userId().equals(kb.getOwnerUserId())) {
            throw BusinessException.forbidden(40310, "无权操作他人的课程知识库");
        }
        return kb;
    }

    private KbNode requireNodeInKb(Long kbId, Long nodeId) {
        KbNode node = kbNodeMapper.selectOne(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getId, nodeId)
                        .eq(KbNode::getKbId, kbId)
                        .last("LIMIT 1")
        );
        if (node == null) {
            throw BusinessException.notFound(40422, "知识节点不存在");
        }
        return node;
    }

    private void touchKb(KnowledgeBase kb, Long userId) {
        kb.setLastModifiedBy(userId);
        kb.setLastModifiedAt(LocalDateTime.now());
        knowledgeBaseMapper.updateById(kb);
    }

    private Map<Long, String> resolveUserDisplayNames(Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<SysUser> users = sysUserMapper.selectByIds(userIds);
        if (users == null || users.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, String> map = new HashMap<>();
        for (SysUser user : users) {
            String display = (user.getNickname() != null && !user.getNickname().isBlank())
                    ? user.getNickname()
                    : user.getUsername();
            map.put(user.getId(), display);
        }
        return map;
    }

    private String resolveSingleUserDisplayName(Long userId, String fallback) {
        if (userId == null) {
            return fallback;
        }
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            return fallback;
        }
        return (user.getNickname() != null && !user.getNickname().isBlank())
                ? user.getNickname()
                : (user.getUsername() != null ? user.getUsername() : fallback);
    }

    private Object parseContentJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(raw);
        } catch (Exception ex) {
            return null;
        }
    }

    private String serializeContentJson(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String str) {
            String trimmed = str.trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            try {
                objectMapper.readTree(trimmed);
                return trimmed;
            } catch (Exception ex) {
                throw BusinessException.badRequest(40039, "文档结构 JSON 格式不合法");
            }
        }
        try {
            return objectMapper.writeValueAsString(raw);
        } catch (Exception ex) {
            throw BusinessException.badRequest(40039, "文档结构 JSON 序列化失败");
        }
    }

    private String editingPresenceKey(Long nodeId) {
        return "smlos:node:editing:" + nodeId;
    }

    private String buildImageObjectKey(Long kbId, String imageId) {
        return "kb/" + kbId + "/images/" + imageId;
    }

    private String extractImageExt(String filename, String contentType) {
        if (filename != null) {
            int dot = filename.lastIndexOf('.');
            if (dot >= 0 && dot < filename.length() - 1) {
                String ext = filename.substring(dot + 1).toLowerCase(Locale.ROOT);
                if (ALLOWED_IMAGE_EXTS.contains(ext)) {
                    return ext;
                }
            }
        }
        if (contentType != null) {
            String ct = contentType.toLowerCase(Locale.ROOT);
            if (ct.contains("png")) return "png";
            if (ct.contains("jpeg") || ct.contains("jpg")) return "jpg";
            if (ct.contains("webp")) return "webp";
            if (ct.contains("gif")) return "gif";
        }
        return "";
    }

    private String resolveImageMimeType(String ext) {
        return switch (ext) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            case "gif" -> "image/gif";
            default -> "application/octet-stream";
        };
    }

    private String trimToNull(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }

    private record VectorSyncOutcome(int indexedChunks, String status) {}

    public record DownloadedKbImage(String imageId, String mimeType, InputStream stream) {}
}
