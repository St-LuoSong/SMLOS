package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.SourceAnnotationDtos;
import com.smlos.core.entity.KbSourceAnnotation;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.SysUser;
import com.smlos.core.mapper.KbSourceAnnotationMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * TASK-019 原件互动预览批注管理（私有/组内共享）与框选区域 AI Vision 解析服务。
 * 严格遵守 ADR-010 Single Writer 与 KbPermissionService 统一鉴权边界。
 */
@Service
public class SourceAnnotationService {

    private static final Logger log = LoggerFactory.getLogger(SourceAnnotationService.class);
    private static final Set<String> VALID_TYPES = Set.of("HIGHLIGHT", "NOTE", "AREA");
    private static final Set<String> VALID_COLORS = Set.of("amber", "sky", "emerald", "rose", "violet");
    private static final Set<String> VALID_VISIBILITIES = Set.of("PRIVATE", "WORKGROUP");
    private static final Pattern IMAGE_DATA_URL_PATTERN =
            Pattern.compile("^data:(image/(?:png|jpeg|webp));base64,([A-Za-z0-9+/=\\r\\n]+)$");
    private static final int MAX_CROP_IMAGE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ANCHOR_JSON_LENGTH = 16_000;

    private final KbPermissionService kbPermissionService;
    private final KbSourceFileMapper sourceFileMapper;
    private final KbSourceAnnotationMapper annotationMapper;
    private final SysUserMapper sysUserMapper;
    private final AiProviderService aiProviderService;
    private final AiPythonClient aiPythonClient;
    private final ObjectMapper objectMapper;

    public SourceAnnotationService(
            KbPermissionService kbPermissionService,
            KbSourceFileMapper sourceFileMapper,
            KbSourceAnnotationMapper annotationMapper,
            SysUserMapper sysUserMapper,
            AiProviderService aiProviderService,
            AiPythonClient aiPythonClient,
            ObjectMapper objectMapper
    ) {
        this.kbPermissionService = kbPermissionService;
        this.sourceFileMapper = sourceFileMapper;
        this.annotationMapper = annotationMapper;
        this.sysUserMapper = sysUserMapper;
        this.aiProviderService = aiProviderService;
        this.aiPythonClient = aiPythonClient;
        this.objectMapper = objectMapper;
    }

    public List<SourceAnnotationDtos.AnnotationResponse> listAnnotations(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            Integer pageNo,
            String scope
    ) {
        KnowledgeBase kb = kbPermissionService.requireReadAccess(currentUser, kbId);
        requireSourceFileInKb(kbId, fileId);
        KbPermissionService.AccessLevel access = kbPermissionService.resolveAccessLevel(currentUser, kb);

        LambdaQueryWrapper<KbSourceAnnotation> query = new LambdaQueryWrapper<KbSourceAnnotation>()
                .eq(KbSourceAnnotation::getKbId, kbId)
                .eq(KbSourceAnnotation::getFileId, fileId)
                .orderByAsc(KbSourceAnnotation::getPageNo)
                .orderByAsc(KbSourceAnnotation::getCreatedAt);

        if (pageNo != null && pageNo > 0) {
            query.eq(KbSourceAnnotation::getPageNo, pageNo);
        }

        String normalizedScope = scope == null ? "all" : scope.trim().toLowerCase(Locale.ROOT);
        if ("mine".equals(normalizedScope)) {
            query.eq(KbSourceAnnotation::getUserId, currentUser.userId());
        } else if ("shared".equals(normalizedScope)) {
            query.eq(KbSourceAnnotation::getVisibility, "WORKGROUP");
        } else {
            query.and(w -> w
                    .eq(KbSourceAnnotation::getUserId, currentUser.userId())
                    .or()
                    .eq(KbSourceAnnotation::getVisibility, "WORKGROUP")
            );
        }

        List<KbSourceAnnotation> rows = annotationMapper.selectList(query);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, String> authorNames = resolveAuthorNames(rows);
        boolean isManager = access.atLeast(KbPermissionService.AccessLevel.MANAGE);

        return rows.stream()
                .map(row -> toResponse(row, authorNames, currentUser.userId(), isManager))
                .toList();
    }

    @Transactional
    public SourceAnnotationDtos.AnnotationResponse createAnnotation(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            SourceAnnotationDtos.CreateAnnotationRequest request
    ) {
        KnowledgeBase kb = kbPermissionService.requireReadAccess(currentUser, kbId);
        requireSourceFileInKb(kbId, fileId);
        KbPermissionService.AccessLevel access = kbPermissionService.resolveAccessLevel(currentUser, kb);

        String quote = trimToNull(request.quoteText());
        String note = trimToNull(request.noteContent());
        String anchorJson = serializeAnchor(request.anchor());
        if (quote == null && note == null && anchorJson == null) {
            throw BusinessException.badRequest(40051, "请至少提供划词摘录、批注内容或框选区域之一");
        }

        int pageNo = request.pageNo() != null && request.pageNo() > 0 ? request.pageNo() : 1;
        String type = normalizeEnum(request.annotationType(), VALID_TYPES, "HIGHLIGHT");
        String color = normalizeColor(request.color());
        String visibility = normalizeEnum(request.visibility(), VALID_VISIBILITIES, "PRIVATE");

        KbSourceAnnotation entity = new KbSourceAnnotation();
        entity.setKbId(kbId);
        entity.setFileId(fileId);
        entity.setUserId(currentUser.userId());
        entity.setPageNo(pageNo);
        entity.setLocationLabel(trimToNull(request.locationLabel()) != null
                ? trimToNull(request.locationLabel())
                : "第 " + pageNo + " 页");
        entity.setAnnotationType(type);
        entity.setColor(color);
        entity.setQuoteText(quote);
        entity.setNoteContent(note);
        entity.setAnchorJson(anchorJson);
        entity.setVisibility(visibility);
        annotationMapper.insert(entity);

        KbSourceAnnotation saved = annotationMapper.selectById(entity.getId());
        KbSourceAnnotation target = saved != null ? saved : entity;
        Map<Long, String> names = resolveAuthorNames(List.of(target));
        return toResponse(target, names, currentUser.userId(), access.atLeast(KbPermissionService.AccessLevel.MANAGE));
    }

    @Transactional
    public SourceAnnotationDtos.AnnotationResponse updateAnnotation(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            Long annotationId,
            SourceAnnotationDtos.UpdateAnnotationRequest request
    ) {
        KnowledgeBase kb = kbPermissionService.requireReadAccess(currentUser, kbId);
        requireSourceFileInKb(kbId, fileId);
        KbSourceAnnotation existing = requireAnnotationInFile(kbId, fileId, annotationId);
        if (!currentUser.userId().equals(existing.getUserId())) {
            throw BusinessException.forbidden(40351, "仅批注作者本人可以编辑该批注或切换共享状态");
        }

        if (request.color() != null && !request.color().isBlank()) {
            existing.setColor(normalizeColor(request.color()));
        }
        if (request.noteContent() != null) {
            existing.setNoteContent(trimToNull(request.noteContent()));
        }
        if (request.visibility() != null && !request.visibility().isBlank()) {
            existing.setVisibility(normalizeEnum(request.visibility(), VALID_VISIBILITIES, existing.getVisibility()));
        }
        annotationMapper.updateById(existing);

        KbSourceAnnotation refreshed = annotationMapper.selectById(annotationId);
        KbSourceAnnotation target = refreshed != null ? refreshed : existing;
        KbPermissionService.AccessLevel access = kbPermissionService.resolveAccessLevel(currentUser, kb);
        Map<Long, String> names = resolveAuthorNames(List.of(target));
        return toResponse(target, names, currentUser.userId(), access.atLeast(KbPermissionService.AccessLevel.MANAGE));
    }

    @Transactional
    public void deleteAnnotation(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            Long annotationId
    ) {
        KnowledgeBase kb = kbPermissionService.requireReadAccess(currentUser, kbId);
        requireSourceFileInKb(kbId, fileId);
        KbSourceAnnotation existing = requireAnnotationInFile(kbId, fileId, annotationId);
        KbPermissionService.AccessLevel access = kbPermissionService.resolveAccessLevel(currentUser, kb);
        boolean canDelete = currentUser.userId().equals(existing.getUserId())
                || access.atLeast(KbPermissionService.AccessLevel.MANAGE);
        if (!canDelete) {
            throw BusinessException.forbidden(40352, "无权删除他人创建的原件批注");
        }
        annotationMapper.deleteById(annotationId);
    }

    public SourceAnnotationDtos.VisionCropExplainResponse explainPreviewCrop(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            SourceAnnotationDtos.VisionCropExplainRequest request
    ) {
        kbPermissionService.requireReadAccess(currentUser, kbId);
        KbSourceFile file = requireSourceFileInKb(kbId, fileId);

        String rawDataUrl = request.imageDataUrl() == null ? "" : request.imageDataUrl().trim();
        Matcher matcher = IMAGE_DATA_URL_PATTERN.matcher(rawDataUrl);
        if (!matcher.matches()) {
            throw BusinessException.badRequest(40052, "框选截图格式不合法，仅支持 PNG/JPEG/WEBP 图像");
        }
        String mimeType = matcher.group(1);
        String base64Body = matcher.group(2).replaceAll("\\s+", "");
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64Body);
        } catch (IllegalArgumentException ex) {
            throw BusinessException.badRequest(40052, "框选截图 Base64 数据损坏");
        }
        if (decoded.length == 0 || decoded.length > MAX_CROP_IMAGE_BYTES) {
            throw BusinessException.badRequest(40053, "框选截图大小需在 1B ~ 4MB 之间");
        }

        AiProviderService.ResolvedProviderRuntime runtime = aiProviderService.resolveRuntimeProvider(
                currentUser,
                "VISION",
                request.providerId(),
                "PREVIEW_VISION_EXPLAIN"
        );

        Map<String, Object> providerMap = new LinkedHashMap<>();
        providerMap.put("litellm_model", runtime.litellmModel());
        providerMap.put("api_base", runtime.config().getBaseUrl());
        providerMap.put("api_key", runtime.decryptedApiKey());

        int pageNo = request.pageNo() != null && request.pageNo() > 0 ? request.pageNo() : 1;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("image_base64", base64Body);
        payload.put("mime_type", mimeType);
        payload.put("filename", file.getOriginalFilename());
        payload.put("page_no", pageNo);
        payload.put("location_label", trimToNull(request.locationLabel()) != null
                ? trimToNull(request.locationLabel())
                : "第 " + pageNo + " 页");
        payload.put("prompt", trimToNull(request.prompt()));
        payload.put("vision_provider", providerMap);

        long startMs = System.currentTimeMillis();
        try {
            JsonNode result = aiPythonClient.postInternalJson(
                    "/internal/v1/vision/explain-crop",
                    payload,
                    Duration.ofSeconds(75)
            );
            int latencyMs = (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startMs);
            String markdown = result.path("explanation_markdown").asText("");
            JsonNode usage = result.path("token_usage");
            int promptTokens = usage.path("prompt_tokens").asInt(0);
            int completionTokens = usage.path("completion_tokens").asInt(0);
            int totalTokens = usage.path("total_tokens").asInt(promptTokens + completionTokens);

            aiProviderService.recordCallLog(
                    currentUser.userId(),
                    runtime.config(),
                    "PREVIEW_VISION_EXPLAIN",
                    promptTokens,
                    completionTokens,
                    totalTokens,
                    latencyMs,
                    "SUCCESS",
                    null
            );

            return new SourceAnnotationDtos.VisionCropExplainResponse(
                    markdown,
                    runtime.config().getModelName(),
                    promptTokens,
                    completionTokens,
                    totalTokens
            );
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            int latencyMs = (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startMs);
            aiProviderService.recordCallLog(
                    currentUser.userId(),
                    runtime.config(),
                    "PREVIEW_VISION_EXPLAIN",
                    0,
                    0,
                    0,
                    latencyMs,
                    "FAILED",
                    ex.getMessage()
            );
            log.warn("Preview crop Vision explain failed for kb={} file={}: {}", kbId, fileId, ex.getMessage());
            throw BusinessException.internalError("AI Vision 截图解析失败，请稍后重试或检查 Vision 模型配置");
        }
    }

    private KbSourceFile requireSourceFileInKb(Long kbId, Long fileId) {
        KbSourceFile file = sourceFileMapper.selectById(fileId);
        if (file == null || !kbId.equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "未找到该原始资料文件");
        }
        return file;
    }

    private KbSourceAnnotation requireAnnotationInFile(Long kbId, Long fileId, Long annotationId) {
        KbSourceAnnotation row = annotationMapper.selectById(annotationId);
        if (row == null || !kbId.equals(row.getKbId()) || !fileId.equals(row.getFileId())) {
            throw BusinessException.notFound(40451, "未找到该原件批注");
        }
        return row;
    }

    private Map<Long, String> resolveAuthorNames(List<KbSourceAnnotation> rows) {
        Set<Long> userIds = rows.stream()
                .map(KbSourceAnnotation::getUserId)
                .filter(id -> id != null)
                .collect(Collectors.toSet());
        if (userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<SysUser> users = sysUserMapper.selectByIds(userIds);
        Map<Long, String> result = new HashMap<>();
        for (SysUser u : users) {
            String display = u.getNickname() != null && !u.getNickname().isBlank()
                    ? u.getNickname().trim()
                    : u.getUsername();
            result.put(u.getId(), display);
        }
        return result;
    }

    private SourceAnnotationDtos.AnnotationResponse toResponse(
            KbSourceAnnotation row,
            Map<Long, String> authorNames,
            Long currentUserId,
            boolean isManager
    ) {
        boolean isAuthor = currentUserId != null && currentUserId.equals(row.getUserId());
        return new SourceAnnotationDtos.AnnotationResponse(
                String.valueOf(row.getId()),
                String.valueOf(row.getKbId()),
                String.valueOf(row.getFileId()),
                String.valueOf(row.getUserId()),
                authorNames.getOrDefault(row.getUserId(), "用户#" + row.getUserId()),
                row.getPageNo() != null ? row.getPageNo() : 1,
                row.getLocationLabel(),
                row.getAnnotationType() != null ? row.getAnnotationType() : "HIGHLIGHT",
                row.getColor() != null ? row.getColor() : "amber",
                row.getQuoteText(),
                row.getNoteContent(),
                parseAnchor(row.getAnchorJson()),
                row.getVisibility() != null ? row.getVisibility() : "PRIVATE",
                isAuthor,
                isAuthor || isManager,
                row.getCreatedAt(),
                row.getUpdatedAt()
        );
    }

    private String serializeAnchor(JsonNode anchor) {
        if (anchor == null || anchor.isNull()) {
            return null;
        }
        try {
            String json = objectMapper.writeValueAsString(anchor);
            if (json.length() > MAX_ANCHOR_JSON_LENGTH) {
                throw BusinessException.badRequest(40054, "批注锚点坐标数据过大");
            }
            return json;
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw BusinessException.badRequest(40054, "批注锚点坐标序列化失败");
        }
    }

    private JsonNode parseAnchor(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String normalizeEnum(String raw, Set<String> allowed, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(upper)) {
            throw BusinessException.badRequest(40055, "不支持的参数值：" + raw);
        }
        return upper;
    }

    private static String normalizeColor(String raw) {
        if (raw == null || raw.isBlank()) {
            return "amber";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (!VALID_COLORS.contains(lower)) {
            throw BusinessException.badRequest(40055, "不支持的高亮颜色：" + raw);
        }
        return lower;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
