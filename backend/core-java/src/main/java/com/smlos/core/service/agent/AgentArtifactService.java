package com.smlos.core.service.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.AgentDtos;
import com.smlos.core.entity.AgentArtifact;
import com.smlos.core.entity.AgentRun;
import com.smlos.core.mapper.AgentArtifactMapper;
import com.smlos.core.mapper.AgentRunMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 工作成果中心轻量索引服务（TASK-028 / REQ-013 / ADR-024）。
 * 不重复存储文档或试卷正文，仅维护 Agent 产物与既有 kb_node / exam_paper / vocab_book 的溯源映射，
 * 点击预览/编辑/下载直接复用 SMLOS 现有多形态编辑器与导出链路。
 */
@Service
public class AgentArtifactService {

    public static final Set<String> VALID_TYPES = Set.of(
            "RICH_TEXT", "MINDMAP", "FLOWCHART", "SPREADSHEET", "SLIDE_DECK",
            "EXAM_PAPER", "EXPORT_FILE", "VOCAB_BOOK"
    );

    private final AgentArtifactMapper artifactMapper;
    private final AgentRunMapper runMapper;

    public AgentArtifactService(AgentArtifactMapper artifactMapper, AgentRunMapper runMapper) {
        this.artifactMapper = artifactMapper;
        this.runMapper = runMapper;
    }

    @Transactional
    public AgentDtos.ArtifactResponse registerArtifact(
            Long userId,
            Long runId,
            Long stepId,
            Long kbId,
            String artifactType,
            String title,
            String targetEntityType,
            Long targetEntityId,
            String targetRoute,
            String summary,
            String fileFormat,
            long sizeBytes
    ) {
        LocalDateTime now = LocalDateTime.now();
        AgentArtifact entity = new AgentArtifact();
        entity.setUserId(userId);
        entity.setRunId(runId);
        entity.setStepId(stepId);
        entity.setKbId(kbId);
        entity.setArtifactType(artifactType);
        entity.setTitle(title != null && !title.isBlank() ? title.trim() : "未命名成果");
        entity.setTargetEntityType(targetEntityType);
        entity.setTargetEntityId(targetEntityId);
        entity.setTargetRoute(targetRoute);
        entity.setSummary(summary != null && summary.length() > 1000 ? summary.substring(0, 1000) : summary);
        entity.setFileFormat(fileFormat);
        entity.setSizeBytes(Math.max(0L, sizeBytes));
        entity.setDeleted(0);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        artifactMapper.insert(entity);
        return toResponse(entity, null);
    }

    public List<AgentDtos.ArtifactResponse> listArtifacts(
            AuthenticatedUser currentUser,
            String artifactType,
            Long runId,
            String keyword,
            int limit
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        LambdaQueryWrapper<AgentArtifact> query = new LambdaQueryWrapper<AgentArtifact>()
                .eq(AgentArtifact::getUserId, currentUser.userId())
                .orderByDesc(AgentArtifact::getCreatedAt)
                .orderByDesc(AgentArtifact::getId)
                .last("LIMIT " + safeLimit);

        if (artifactType != null && !artifactType.isBlank() && !"ALL".equalsIgnoreCase(artifactType.trim())) {
            String norm = artifactType.trim().toUpperCase(Locale.ROOT);
            if (VALID_TYPES.contains(norm)) {
                query.eq(AgentArtifact::getArtifactType, norm);
            }
        }
        if (runId != null) {
            query.eq(AgentArtifact::getRunId, runId);
        }

        List<AgentArtifact> rows = artifactMapper.selectList(query);
        String kw = keyword != null ? keyword.trim().toLowerCase(Locale.ROOT) : "";
        if (!kw.isEmpty()) {
            rows = rows.stream()
                    .filter(a -> (a.getTitle() != null && a.getTitle().toLowerCase(Locale.ROOT).contains(kw))
                            || (a.getSummary() != null && a.getSummary().toLowerCase(Locale.ROOT).contains(kw)))
                    .toList();
        }
        Map<Long, String> runTitles = resolveRunTitles(rows);
        return rows.stream()
                .map(a -> toResponse(a, a.getRunId() != null ? runTitles.get(a.getRunId()) : null))
                .toList();
    }

    public List<AgentDtos.ArtifactResponse> listByRun(Long userId, Long runId) {
        List<AgentArtifact> rows = artifactMapper.selectList(
                new LambdaQueryWrapper<AgentArtifact>()
                        .eq(AgentArtifact::getUserId, userId)
                        .eq(AgentArtifact::getRunId, runId)
                        .orderByAsc(AgentArtifact::getCreatedAt)
                        .orderByAsc(AgentArtifact::getId)
        );
        return rows.stream().map(a -> toResponse(a, null)).toList();
    }

    @Transactional
    public AgentDtos.ArtifactResponse updateArtifact(
            AuthenticatedUser currentUser,
            Long artifactId,
            AgentDtos.UpdateArtifactRequest req
    ) {
        AgentArtifact artifact = requireOwnedArtifact(currentUser, artifactId);
        artifact.setTitle(req.title().trim());
        if (req.summary() != null) {
            artifact.setSummary(req.summary().trim());
        }
        artifact.setUpdatedAt(LocalDateTime.now());
        artifactMapper.updateById(artifact);
        String runTitle = null;
        if (artifact.getRunId() != null) {
            AgentRun run = runMapper.selectById(artifact.getRunId());
            if (run != null) {
                runTitle = run.getTitle();
            }
        }
        return toResponse(artifact, runTitle);
    }

    @Transactional
    public void deleteArtifact(AuthenticatedUser currentUser, Long artifactId) {
        requireOwnedArtifact(currentUser, artifactId);
        artifactMapper.deleteById(artifactId);
    }

    private AgentArtifact requireOwnedArtifact(AuthenticatedUser currentUser, Long artifactId) {
        AgentArtifact artifact = artifactMapper.selectById(artifactId);
        if (artifact == null) {
            throw BusinessException.notFound(40492, "工作成果不存在");
        }
        if (!currentUser.userId().equals(artifact.getUserId())) {
            throw BusinessException.forbidden(40392, "无权访问或修改他人的工作成果");
        }
        return artifact;
    }

    private Map<Long, String> resolveRunTitles(List<AgentArtifact> rows) {
        Set<Long> runIds = rows.stream()
                .map(AgentArtifact::getRunId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (runIds.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, String> map = new HashMap<>();
        for (AgentRun r : runMapper.selectByIds(runIds)) {
            map.put(r.getId(), r.getTitle());
        }
        return map;
    }

    public AgentDtos.ArtifactResponse toResponse(AgentArtifact a, String runTitle) {
        return new AgentDtos.ArtifactResponse(
                String.valueOf(a.getId()),
                a.getRunId() != null ? String.valueOf(a.getRunId()) : null,
                runTitle,
                a.getStepId() != null ? String.valueOf(a.getStepId()) : null,
                a.getKbId() != null ? String.valueOf(a.getKbId()) : null,
                a.getArtifactType(),
                a.getTitle(),
                a.getTargetEntityType(),
                String.valueOf(a.getTargetEntityId()),
                a.getTargetRoute(),
                a.getSummary(),
                a.getFileFormat(),
                a.getSizeBytes() != null ? a.getSizeBytes() : 0L,
                a.getCreatedAt(),
                a.getUpdatedAt()
        );
    }
}
