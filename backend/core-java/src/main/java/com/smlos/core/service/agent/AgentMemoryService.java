package com.smlos.core.service.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.AgentDtos;
import com.smlos.core.entity.AgentUserMemory;
import com.smlos.core.mapper.AgentUserMemoryMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 长期学习者记忆管理服务（TASK-028 / REQ-014 / ADR-022）。
 * 严格按 user_id 隔离个人记忆，支持透明查看、手工编辑、开关启停与物理删除一键遗忘。
 */
@Service
public class AgentMemoryService {

    public static final Set<String> VALID_CATEGORIES = Set.of(
            "WEAK_POINT", "LEARNING_GOAL", "STYLE_PREF", "COURSE_CONTEXT"
    );

    private final AgentUserMemoryMapper memoryMapper;

    public AgentMemoryService(AgentUserMemoryMapper memoryMapper) {
        this.memoryMapper = memoryMapper;
    }

    public List<AgentDtos.MemoryResponse> listMemories(
            AuthenticatedUser currentUser,
            String category,
            Boolean enabledOnly
    ) {
        LambdaQueryWrapper<AgentUserMemory> query = new LambdaQueryWrapper<AgentUserMemory>()
                .eq(AgentUserMemory::getUserId, currentUser.userId())
                .orderByDesc(AgentUserMemory::getEnabled)
                .orderByDesc(AgentUserMemory::getUpdatedAt)
                .orderByDesc(AgentUserMemory::getId);

        if (category != null && !category.isBlank() && !"ALL".equalsIgnoreCase(category.trim())) {
            query.eq(AgentUserMemory::getCategory, normalizeCategory(category));
        }
        if (Boolean.TRUE.equals(enabledOnly)) {
            query.eq(AgentUserMemory::getEnabled, 1);
        }
        return memoryMapper.selectList(query).stream().map(this::toResponse).toList();
    }

    /**
     * 组装注入 Agent Prompt 的活跃长期记忆列表（最多 12 条，严格仅限当前用户）。
     */
    public List<Map<String, Object>> loadActiveMemoriesForPrompt(Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 20));
        List<AgentUserMemory> rows = memoryMapper.selectList(
                new LambdaQueryWrapper<AgentUserMemory>()
                        .eq(AgentUserMemory::getUserId, userId)
                        .eq(AgentUserMemory::getEnabled, 1)
                        .orderByDesc(AgentUserMemory::getConfidence)
                        .orderByDesc(AgentUserMemory::getUpdatedAt)
                        .last("LIMIT " + safeLimit)
        );
        return rows.stream().map(m -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", String.valueOf(m.getId()));
            item.put("category", m.getCategory());
            item.put("subject_tag", m.getSubjectTag() != null ? m.getSubjectTag() : "");
            item.put("memory_key", m.getMemoryKey());
            item.put("content", m.getContent());
            item.put("confidence", m.getConfidence() != null ? m.getConfidence().doubleValue() : 0.85);
            return item;
        }).toList();
    }

    @Transactional
    public AgentDtos.MemoryResponse upsertMemory(
            AuthenticatedUser currentUser,
            AgentDtos.UpsertMemoryRequest req,
            Long sourceRunId
    ) {
        String category = normalizeCategory(req.category());
        String content = req.content() != null ? req.content().trim() : "";
        if (content.isBlank()) {
            throw BusinessException.badRequest(40096, "记忆内容不能为空");
        }
        String subjectTag = trimToNull(req.subjectTag(), 64);
        String memoryKey = resolveMemoryKey(req.memoryKey(), subjectTag, content);
        BigDecimal confidence = BigDecimal.valueOf(
                req.confidence() != null ? Math.max(0.1, Math.min(1.0, req.confidence())) : 0.85
        ).setScale(3, RoundingMode.HALF_UP);
        int enabled = req.enabled() == null || req.enabled() ? 1 : 0;

        AgentUserMemory existing = memoryMapper.selectOne(
                new LambdaQueryWrapper<AgentUserMemory>()
                        .eq(AgentUserMemory::getUserId, currentUser.userId())
                        .eq(AgentUserMemory::getCategory, category)
                        .eq(AgentUserMemory::getMemoryKey, memoryKey)
                        .last("LIMIT 1")
        );
        LocalDateTime now = LocalDateTime.now();
        if (existing != null) {
            existing.setSubjectTag(subjectTag);
            existing.setContent(content);
            existing.setConfidence(confidence);
            existing.setEnabled(enabled);
            if (sourceRunId != null) {
                existing.setSourceRunId(sourceRunId);
            }
            existing.setUpdatedAt(now);
            memoryMapper.updateById(existing);
            return toResponse(existing);
        }

        AgentUserMemory created = new AgentUserMemory();
        created.setUserId(currentUser.userId());
        created.setCategory(category);
        created.setSubjectTag(subjectTag);
        created.setMemoryKey(memoryKey);
        created.setContent(content);
        created.setConfidence(confidence);
        created.setSourceRunId(sourceRunId);
        created.setEnabled(enabled);
        created.setCreatedAt(now);
        created.setUpdatedAt(now);
        try {
            memoryMapper.insert(created);
            return toResponse(created);
        } catch (DuplicateKeyException dup) {
            AgentUserMemory concurrent = memoryMapper.selectOne(
                    new LambdaQueryWrapper<AgentUserMemory>()
                            .eq(AgentUserMemory::getUserId, currentUser.userId())
                            .eq(AgentUserMemory::getCategory, category)
                            .eq(AgentUserMemory::getMemoryKey, memoryKey)
                            .last("LIMIT 1")
            );
            if (concurrent == null) {
                throw dup;
            }
            concurrent.setContent(content);
            concurrent.setSubjectTag(subjectTag);
            concurrent.setConfidence(confidence);
            concurrent.setEnabled(enabled);
            concurrent.setUpdatedAt(now);
            memoryMapper.updateById(concurrent);
            return toResponse(concurrent);
        }
    }

    @Transactional
    public AgentDtos.MemoryResponse updateMemory(
            AuthenticatedUser currentUser,
            Long memoryId,
            AgentDtos.UpsertMemoryRequest req
    ) {
        AgentUserMemory memory = requireOwnedMemory(currentUser, memoryId);
        if (req.category() != null && !req.category().isBlank()) {
            memory.setCategory(normalizeCategory(req.category()));
        }
        if (req.subjectTag() != null) {
            memory.setSubjectTag(trimToNull(req.subjectTag(), 64));
        }
        if (req.content() != null && !req.content().isBlank()) {
            memory.setContent(req.content().trim());
        }
        if (req.confidence() != null) {
            memory.setConfidence(BigDecimal.valueOf(Math.max(0.1, Math.min(1.0, req.confidence())))
                    .setScale(3, RoundingMode.HALF_UP));
        }
        if (req.enabled() != null) {
            memory.setEnabled(req.enabled() ? 1 : 0);
        }
        memory.setUpdatedAt(LocalDateTime.now());
        memoryMapper.updateById(memory);
        return toResponse(memory);
    }

    /**
     * 一键遗忘：物理删除个人记忆，同时避免唯一键软删残留冲突。
     */
    @Transactional
    public void deleteMemory(AuthenticatedUser currentUser, Long memoryId) {
        requireOwnedMemory(currentUser, memoryId);
        memoryMapper.deleteById(memoryId);
    }

    private AgentUserMemory requireOwnedMemory(AuthenticatedUser currentUser, Long memoryId) {
        AgentUserMemory memory = memoryMapper.selectById(memoryId);
        if (memory == null) {
            throw BusinessException.notFound(40491, "学习者记忆不存在");
        }
        if (!currentUser.userId().equals(memory.getUserId())) {
            throw BusinessException.forbidden(40391, "无权访问或修改他人的学习者记忆");
        }
        return memory;
    }

    public static String normalizeCategory(String raw) {
        if (raw == null || raw.isBlank()) {
            throw BusinessException.badRequest(40095, "记忆分类不能为空");
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_CATEGORIES.contains(norm)) {
            throw BusinessException.badRequest(40095, "不支持的记忆分类：" + raw);
        }
        return norm;
    }

    private static String resolveMemoryKey(String rawKey, String subjectTag, String content) {
        if (rawKey != null && !rawKey.isBlank()) {
            String clean = rawKey.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "_");
            return clean.length() > 128 ? clean.substring(0, 128) : clean;
        }
        String seed = (subjectTag != null ? subjectTag.toLowerCase(Locale.ROOT) + ":" : "")
                + content.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(seed.getBytes(StandardCharsets.UTF_8));
            return "auto_" + HexFormat.of().formatHex(digest).substring(0, 24);
        } catch (Exception ex) {
            return "auto_" + Integer.toHexString(seed.hashCode());
        }
    }

    private static String trimToNull(String raw, int maxLen) {
        if (raw == null) return null;
        String t = raw.trim();
        if (t.isEmpty()) return null;
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }

    private AgentDtos.MemoryResponse toResponse(AgentUserMemory m) {
        return new AgentDtos.MemoryResponse(
                String.valueOf(m.getId()),
                m.getCategory(),
                m.getSubjectTag(),
                m.getMemoryKey(),
                m.getContent(),
                m.getConfidence() != null ? m.getConfidence().doubleValue() : 0.85,
                m.getSourceRunId() != null ? String.valueOf(m.getSourceRunId()) : null,
                Integer.valueOf(1).equals(m.getEnabled()),
                m.getCreatedAt(),
                m.getUpdatedAt()
        );
    }
}
