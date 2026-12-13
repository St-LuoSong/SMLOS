package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.DocTemplateDtos;
import com.smlos.core.entity.KbDocTemplate;
import com.smlos.core.mapper.KbDocTemplateMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 原生多形态自建文档模板库服务（TASK-021 / REQ-009 / ADR-016）。
 */
@Service
public class DocTemplateService {

    public static final Set<String> SUPPORTED_FORMATS = Set.of(
            "RICH_TEXT", "SPREADSHEET", "SLIDE_DECK", "MINDMAP", "FLOWCHART"
    );

    private final KbDocTemplateMapper templateMapper;
    private final ObjectMapper objectMapper;

    public DocTemplateService(KbDocTemplateMapper templateMapper, ObjectMapper objectMapper) {
        this.templateMapper = templateMapper;
        this.objectMapper = objectMapper;
    }

    public List<DocTemplateDtos.DocTemplateItemDto> listTemplates(
            AuthenticatedUser currentUser,
            String docFormat,
            String category,
            String keyword
    ) {
        LambdaQueryWrapper<KbDocTemplate> query = new LambdaQueryWrapper<KbDocTemplate>()
                .and(w -> w.eq(KbDocTemplate::getScope, "SYSTEM")
                        .or(u -> u.eq(KbDocTemplate::getScope, "USER")
                                .eq(KbDocTemplate::getOwnerUserId, currentUser.userId())))
                .orderByAsc(KbDocTemplate::getSortOrder)
                .orderByAsc(KbDocTemplate::getId);

        if (docFormat != null && !docFormat.isBlank() && !"ALL".equalsIgnoreCase(docFormat.trim())) {
            String normalized = normalizeDocFormat(docFormat);
            query.eq(KbDocTemplate::getDocFormat, normalized);
        }
        if (category != null && !category.isBlank() && !"ALL".equalsIgnoreCase(category.trim())) {
            query.eq(KbDocTemplate::getCategory, category.trim());
        }

        List<KbDocTemplate> rows = templateMapper.selectList(query);
        String kw = keyword != null ? keyword.trim().toLowerCase(Locale.ROOT) : "";
        return rows.stream()
                .filter(t -> kw.isEmpty() || matchesKeyword(t, kw))
                .map(t -> toItemDto(currentUser, t))
                .toList();
    }

    public DocTemplateDtos.DocTemplateDetailDto getTemplateDetail(AuthenticatedUser currentUser, Long templateId) {
        KbDocTemplate tpl = requireReadableTemplate(currentUser, templateId);
        return toDetailDto(currentUser, tpl);
    }

    public KbDocTemplate requireReadableTemplate(AuthenticatedUser currentUser, Long templateId) {
        KbDocTemplate tpl = templateMapper.selectById(templateId);
        if (tpl == null) {
            throw BusinessException.notFound(40470, "文档模板不存在");
        }
        if ("SYSTEM".equalsIgnoreCase(tpl.getScope())) {
            return tpl;
        }
        if ("USER".equalsIgnoreCase(tpl.getScope()) && currentUser.userId().equals(tpl.getOwnerUserId())) {
            return tpl;
        }
        throw BusinessException.forbidden(40371, "无权访问该私有文档模板");
    }

    @Transactional
    public DocTemplateDtos.DocTemplateDetailDto createUserTemplate(
            AuthenticatedUser currentUser,
            DocTemplateDtos.CreateUserTemplateRequest request
    ) {
        String format = normalizeDocFormat(request.docFormat());
        KbDocTemplate entity = new KbDocTemplate();
        entity.setScope("USER");
        entity.setOwnerUserId(currentUser.userId());
        entity.setDocFormat(format);
        entity.setCategory(request.category() != null && !request.category().isBlank() ? request.category().trim() : "我的模板");
        entity.setName(request.name().trim());
        entity.setDescription(trimToNull(request.description()));
        entity.setCoverIcon(request.coverIcon() != null && !request.coverIcon().isBlank()
                ? request.coverIcon().trim()
                : defaultIconForFormat(format));
        entity.setContentJson(serializeJson(request.contentJson()));
        entity.setContentMarkdown(request.contentMarkdown());
        entity.setSortOrder(500);
        templateMapper.insert(entity);
        KbDocTemplate saved = templateMapper.selectById(entity.getId());
        return toDetailDto(currentUser, saved != null ? saved : entity);
    }

    @Transactional
    public void deleteUserTemplate(AuthenticatedUser currentUser, Long templateId) {
        KbDocTemplate tpl = templateMapper.selectById(templateId);
        if (tpl == null) {
            throw BusinessException.notFound(40470, "文档模板不存在");
        }
        if (!"USER".equalsIgnoreCase(tpl.getScope()) || !currentUser.userId().equals(tpl.getOwnerUserId())) {
            throw BusinessException.forbidden(40372, "仅可删除本人创建的个人模板，系统内置模板不可删除");
        }
        templateMapper.deleteById(templateId);
    }

    public static String normalizeDocFormat(String raw) {
        if (raw == null || raw.isBlank()) {
            return "RICH_TEXT";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_FORMATS.contains(upper)) {
            throw BusinessException.badRequest(40070, "不支持的原生文档格式：" + raw);
        }
        return upper;
    }

    private String defaultIconForFormat(String format) {
        return switch (format) {
            case "SPREADSHEET" -> "table";
            case "SLIDE_DECK" -> "presentation";
            case "MINDMAP" -> "git-branch";
            case "FLOWCHART" -> "workflow";
            default -> "file-text";
        };
    }

    private boolean matchesKeyword(KbDocTemplate t, String kw) {
        if (t.getName() != null && t.getName().toLowerCase(Locale.ROOT).contains(kw)) return true;
        if (t.getDescription() != null && t.getDescription().toLowerCase(Locale.ROOT).contains(kw)) return true;
        if (t.getCategory() != null && t.getCategory().toLowerCase(Locale.ROOT).contains(kw)) return true;
        return false;
    }

    private DocTemplateDtos.DocTemplateItemDto toItemDto(AuthenticatedUser user, KbDocTemplate t) {
        boolean canDelete = "USER".equalsIgnoreCase(t.getScope()) && user.userId().equals(t.getOwnerUserId());
        return new DocTemplateDtos.DocTemplateItemDto(
                String.valueOf(t.getId()),
                t.getScope(),
                t.getOwnerUserId() != null ? String.valueOf(t.getOwnerUserId()) : null,
                t.getDocFormat(),
                t.getCategory(),
                t.getName(),
                t.getDescription(),
                t.getCoverIcon(),
                buildSnippet(t.getContentMarkdown()),
                t.getSortOrder() != null ? t.getSortOrder() : 100,
                canDelete,
                t.getUpdatedAt()
        );
    }

    private DocTemplateDtos.DocTemplateDetailDto toDetailDto(AuthenticatedUser user, KbDocTemplate t) {
        boolean canDelete = "USER".equalsIgnoreCase(t.getScope()) && user.userId().equals(t.getOwnerUserId());
        return new DocTemplateDtos.DocTemplateDetailDto(
                String.valueOf(t.getId()),
                t.getScope(),
                t.getOwnerUserId() != null ? String.valueOf(t.getOwnerUserId()) : null,
                t.getDocFormat(),
                t.getCategory(),
                t.getName(),
                t.getDescription(),
                t.getCoverIcon(),
                parseJson(t.getContentJson()),
                t.getContentMarkdown(),
                t.getSortOrder() != null ? t.getSortOrder() : 100,
                canDelete,
                t.getUpdatedAt()
        );
    }

    private String buildSnippet(String md) {
        if (md == null || md.isBlank()) return "";
        String cleaned = md.replaceAll("[#>*`|_\\-]+", " ").replaceAll("\\s+", " ").trim();
        return cleaned.length() > 110 ? cleaned.substring(0, 110) + "…" : cleaned;
    }

    private Object parseJson(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return objectMapper.readTree(raw);
        } catch (Exception ex) {
            return null;
        }
    }

    private String serializeJson(Object raw) {
        if (raw == null) return null;
        if (raw instanceof String s) {
            String trimmed = s.trim();
            if (trimmed.isEmpty()) return null;
            try {
                objectMapper.readTree(trimmed);
                return trimmed;
            } catch (Exception ex) {
                throw BusinessException.badRequest(40039, "模板结构 JSON 格式不合法");
            }
        }
        try {
            return objectMapper.writeValueAsString(raw);
        } catch (Exception ex) {
            throw BusinessException.badRequest(40039, "模板结构 JSON 序列化失败");
        }
    }

    private String trimToNull(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }
}
