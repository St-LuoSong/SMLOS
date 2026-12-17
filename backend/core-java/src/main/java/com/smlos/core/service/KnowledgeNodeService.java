package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.config.SystemDocTemplateSeeder;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.dto.KnowledgeNodeDtos;
import com.smlos.core.entity.KbDocTemplate;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * TASK-014 多级知识目录树管理服务：
 * 负责节点的增删改（含 @Version 乐观锁）、拖拽跨级重排（含环路检测）、
 * 多节点合并、单节点拆分以及单节点 AI 重新整理，严格遵循 ADR-010 MySQL Single Writer。
 */
@Service
public class KnowledgeNodeService {

    private static final Set<String> VALID_NODE_TYPES = Set.of("CHAPTER", "CONCEPT", "NOTE_DOC");

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbNodeMapper kbNodeMapper;
    private final KnowledgeBaseService knowledgeBaseService;
    private final AiProviderService aiProviderService;
    private final ObjectProvider<AiPythonClient> aiPythonClientProvider;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private KbPermissionService kbPermissionService;

    @Autowired(required = false)
    private DocTemplateService docTemplateService;

    void setKbPermissionService(KbPermissionService kbPermissionService) {
        this.kbPermissionService = kbPermissionService;
    }

    void setDocTemplateService(DocTemplateService docTemplateService) {
        this.docTemplateService = docTemplateService;
    }

    public KnowledgeNodeService(
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbNodeMapper kbNodeMapper,
            KnowledgeBaseService knowledgeBaseService,
            AiProviderService aiProviderService,
            ObjectProvider<AiPythonClient> aiPythonClientProvider,
            ObjectMapper objectMapper
    ) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.knowledgeBaseService = knowledgeBaseService;
        this.aiProviderService = aiProviderService;
        this.aiPythonClientProvider = aiPythonClientProvider;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public KnowledgeBaseDtos.KbNodeResponse createNode(
            AuthenticatedUser currentUser,
            Long kbId,
            KnowledgeNodeDtos.CreateNodeRequest request
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        long parentId = request.parentId() != null && request.parentId() > 0 ? request.parentId() : 0L;
        if (parentId > 0L) {
            requireNodeInKb(kbId, parentId);
        }

        List<KbNode> siblings = listSiblings(kbId, parentId);
        int nextOrder = siblings.stream()
                .map(KbNode::getSortOrder)
                .filter(Objects::nonNull)
                .max(Integer::compareTo)
                .orElse(0) + 1;

        String resolvedFormat = DocTemplateService.normalizeDocFormat(request.docFormat());
        String templateJson = null;
        String templateMd = null;
        if (request.templateId() != null) {
            if (docTemplateService == null) {
                throw BusinessException.internalError("模板服务未初始化");
            }
            KbDocTemplate tpl = docTemplateService.requireReadableTemplate(currentUser, request.templateId());
            resolvedFormat = DocTemplateService.normalizeDocFormat(tpl.getDocFormat());
            templateJson = tpl.getContentJson();
            templateMd = tpl.getContentMarkdown();
        }

        KbNode node = KbNode.newNative(currentUser.userId(), resolvedFormat);
        node.setKbId(kbId);
        node.setParentId(parentId);
        node.setNodeType(normalizeNodeType(request.nodeType(), parentId == 0L ? "CHAPTER" : "CONCEPT"));
        node.setTitle(request.title().trim());
        node.setSummary(trimToNull(request.summary()));

        String md = trimToNull(request.contentMarkdown());
        if (md != null) {
            node.setContentMarkdown(md);
        } else if (templateMd != null && !templateMd.isBlank()) {
            node.setContentMarkdown(templateMd);
        } else {
            node.setContentMarkdown(node.getSummary());
        }

        if (request.contentJson() != null) {
            node.setContentJson(serializeOptionalJson(request.contentJson()));
        } else if (templateJson != null && !templateJson.isBlank()) {
            node.setContentJson(templateJson);
        } else if ("SPREADSHEET".equals(resolvedFormat)) {
            node.setContentJson(SystemDocTemplateSeeder.createBlankWorkbookJson(objectMapper, node.getTitle()));
        } else if ("SLIDE_DECK".equals(resolvedFormat)) {
            node.setContentJson(SystemDocTemplateSeeder.createBlankSlideDeckJson(objectMapper, node.getTitle()));
        } else if ("MINDMAP".equals(resolvedFormat)) {
            node.setContentJson(SystemDocTemplateSeeder.createBlankMindmapJson(objectMapper, node.getTitle()));
        } else if ("FLOWCHART".equals(resolvedFormat)) {
            node.setContentJson(SystemDocTemplateSeeder.createBlankFlowchartJson(objectMapper, node.getTitle()));
        }

        node.setSourceFileRemoved(0);
        node.setSortOrder(nextOrder);
        node.setVersion(1);
        node.setLastModifiedBy(currentUser.userId());
        kbNodeMapper.insert(node);

        touchKb(kb, currentUser.userId());
        KbNode created = kbNodeMapper.selectById(node.getId());
        return toNodeResponse(created != null ? created : node, List.of());
    }

    @Transactional
    public KnowledgeBaseDtos.KbNodeResponse updateNode(
            AuthenticatedUser currentUser,
            Long kbId,
            Long nodeId,
            KnowledgeNodeDtos.UpdateNodeRequest request
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        KbNode node = requireNodeInKb(kbId, nodeId);

        if (request.expectedVersion() != null
                && node.getVersion() != null
                && !request.expectedVersion().equals(node.getVersion())) {
            throw BusinessException.conflict(
                    40930,
                    "节点已被其他编辑更新（当前版本 v" + node.getVersion() + "），请刷新后重试"
            );
        }

        if (request.title() != null && !request.title().isBlank()) {
            node.setTitle(request.title().trim());
        }
        if (request.nodeType() != null && !request.nodeType().isBlank()) {
            node.setNodeType(normalizeNodeType(request.nodeType(), node.getNodeType()));
        }
        if (request.summary() != null) {
            node.setSummary(trimToNull(request.summary()));
        }
        if (request.contentMarkdown() != null) {
            node.setContentMarkdown(request.contentMarkdown());
        }
        node.setIsUserEdited(1);
        node.setLastModifiedBy(currentUser.userId());

        int updatedRows = kbNodeMapper.updateById(node);
        if (updatedRows == 0) {
            throw BusinessException.conflict(40930, "节点版本已发生并发变更，请刷新后重试");
        }
        touchKb(kb, currentUser.userId());

        KbNode refreshed = kbNodeMapper.selectById(nodeId);
        return toNodeResponse(refreshed != null ? refreshed : node, List.of());
    }

    @Transactional
    public KnowledgeBaseDtos.KbOutlineResponse reorderNode(
            AuthenticatedUser currentUser,
            Long kbId,
            KnowledgeNodeDtos.ReorderNodeRequest request
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        KbNode moving = requireNodeInKb(kbId, request.nodeId());
        long targetParentId = request.targetParentId() != null && request.targetParentId() > 0
                ? request.targetParentId()
                : 0L;

        if (targetParentId == moving.getId()) {
            throw BusinessException.badRequest(40031, "不能将节点拖拽到自身内部");
        }

        List<KbNode> allNodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getKbId, kbId)
                        .eq(KbNode::getAssetOrigin, "NATIVE")
                        .orderByAsc(KbNode::getSortOrder)
                        .orderByAsc(KbNode::getId)
        );
        Map<Long, KbNode> byId = new HashMap<>();
        for (KbNode n : allNodes) {
            byId.put(n.getId(), n);
        }

        if (targetParentId > 0L) {
            if (!byId.containsKey(targetParentId)) {
                throw BusinessException.notFound(40422, "目标父节点不存在");
            }
            // 环路检测：向上追溯 targetParentId 的祖先链，禁止落在 moving 的子树内
            Long cursor = targetParentId;
            int guard = 0;
            while (cursor != null && cursor > 0L && guard++ < 64) {
                if (cursor.equals(moving.getId())) {
                    throw BusinessException.badRequest(40031, "不能将父节点拖拽至其子节点下（会造成目录循环）");
                }
                KbNode anc = byId.get(cursor);
                cursor = anc != null ? anc.getParentId() : 0L;
            }
        }

        List<KbNode> targetSiblings = new ArrayList<>();
        for (KbNode n : allNodes) {
            long pid = n.getParentId() != null ? n.getParentId() : 0L;
            if (pid == targetParentId && !n.getId().equals(moving.getId())) {
                targetSiblings.add(n);
            }
        }
        targetSiblings.sort(Comparator.comparingInt((KbNode n) -> n.getSortOrder() != null ? n.getSortOrder() : 0)
                .thenComparingLong(KbNode::getId));

        int insertIdx = request.targetIndex() != null ? request.targetIndex() : targetSiblings.size();
        insertIdx = Math.max(0, Math.min(insertIdx, targetSiblings.size()));

        moving.setParentId(targetParentId);
        moving.setIsUserEdited(1);
        moving.setLastModifiedBy(currentUser.userId());
        targetSiblings.add(insertIdx, moving);

        for (int i = 0; i < targetSiblings.size(); i++) {
            KbNode sib = targetSiblings.get(i);
            int expectedOrder = i + 1;
            if (sib.getId().equals(moving.getId()) || !Objects.equals(sib.getSortOrder(), expectedOrder)) {
                sib.setSortOrder(expectedOrder);
                sib.setLastModifiedBy(currentUser.userId());
                kbNodeMapper.updateById(sib);
            }
        }

        touchKb(kb, currentUser.userId());
        return knowledgeBaseService.listKnowledgeBaseNodes(currentUser, kbId, null);
    }

    @Transactional
    public KnowledgeBaseDtos.KbNodeResponse mergeNodes(
            AuthenticatedUser currentUser,
            Long kbId,
            KnowledgeNodeDtos.MergeNodesRequest request
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        List<Long> uniqueIds = new ArrayList<>(new LinkedHashSet<>(request.nodeIds()));
        if (uniqueIds.size() < 2) {
            throw BusinessException.badRequest(40032, "请至少选择两个不同的知识节点进行合并");
        }

        List<KbNode> selected = new ArrayList<>();
        for (Long id : uniqueIds) {
            selected.add(requireNodeInKb(kbId, id));
        }

        KbNode primary = selected.get(0);
        List<KbNode> absorbed = selected.subList(1, selected.size());
        Set<Long> absorbedIds = new HashSet<>();
        for (KbNode n : absorbed) {
            absorbedIds.add(n.getId());
        }

        // 校验被吸收节点不能是主节点的祖先（否则主节点失去合法父节点）
        List<KbNode> allNodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>().eq(KbNode::getKbId, kbId)
        );
        Map<Long, KbNode> byId = new HashMap<>();
        for (KbNode n : allNodes) {
            byId.put(n.getId(), n);
        }
        Long ancestorCursor = primary.getParentId();
        int guard = 0;
        while (ancestorCursor != null && ancestorCursor > 0L && guard++ < 64) {
            if (absorbedIds.contains(ancestorCursor)) {
                primary.setParentId(byId.get(ancestorCursor).getParentId());
            }
            KbNode anc = byId.get(ancestorCursor);
            ancestorCursor = anc != null ? anc.getParentId() : 0L;
        }

        StringBuilder summaryBuf = new StringBuilder();
        StringBuilder mdBuf = new StringBuilder();
        List<Map<String, Object>> mergedAnchors = new ArrayList<>();
        Set<String> anchorKeys = new HashSet<>();

        for (int i = 0; i < selected.size(); i++) {
            KbNode item = selected.get(i);
            if (item.getSummary() != null && !item.getSummary().isBlank()) {
                if (!summaryBuf.isEmpty()) summaryBuf.append("；");
                summaryBuf.append(item.getSummary().trim());
            }
            String body = trimToNull(item.getContentMarkdown());
            if (body == null) body = trimToNull(item.getSummary());
            if (i > 0) mdBuf.append("\n\n---\n\n");
            mdBuf.append("### ").append(item.getTitle()).append("\n\n");
            if (body != null) {
                mdBuf.append(body);
            }
            collectUniqueAnchors(item.getSourceAnchorsJson(), mergedAnchors, anchorKeys);
        }

        if (request.targetTitle() != null && !request.targetTitle().isBlank()) {
            primary.setTitle(request.targetTitle().trim());
        }
        if (request.targetNodeType() != null && !request.targetNodeType().isBlank()) {
            primary.setNodeType(normalizeNodeType(request.targetNodeType(), primary.getNodeType()));
        }
        primary.setSummary(truncate(summaryBuf.toString(), 900));
        primary.setContentMarkdown(mdBuf.toString());
        if (!mergedAnchors.isEmpty()) {
            primary.setSourceAnchorsJson(writeJson(mergedAnchors));
        }
        primary.setIsUserEdited(1);
        primary.setLastModifiedBy(currentUser.userId());
        kbNodeMapper.updateById(primary);

        // 将被吸收节点的子节点平滑迁移至主节点下
        int childOrder = listSiblings(kbId, primary.getId()).size();
        for (KbNode n : allNodes) {
            if (n.getParentId() != null && absorbedIds.contains(n.getParentId()) && !absorbedIds.contains(n.getId()) && !n.getId().equals(primary.getId())) {
                n.setParentId(primary.getId());
                n.setSortOrder(++childOrder);
                n.setLastModifiedBy(currentUser.userId());
                kbNodeMapper.updateById(n);
            }
        }

        AiPythonClient pyClient = aiPythonClientProvider.getIfAvailable();
        boolean canDeleteAnyNode = kbPermissionService == null
                || kbPermissionService.canDirectManageSourceFiles(currentUser, kb);
        if (!canDeleteAnyNode) {
            for (KbNode abs : absorbed) {
                if (!currentUser.userId().equals(abs.getCreatedBy())) {
                    throw BusinessException.forbidden(40327, "工作组编辑者仅可合并删除本人创建的自建文档，涉及他人文档需管理员权限");
                }
            }
        }
        for (KbNode abs : absorbed) {
            kbNodeMapper.deleteById(abs.getId());
            if (pyClient != null) {
                pyClient.deleteVectorsByNodeQuietly(kbId, abs.getId());
            }
        }

        touchKb(kb, currentUser.userId());
        KbNode refreshed = kbNodeMapper.selectById(primary.getId());
        return toNodeResponse(refreshed != null ? refreshed : primary, List.of());
    }

    @Transactional
    public List<KnowledgeBaseDtos.KbNodeResponse> splitNode(
            AuthenticatedUser currentUser,
            Long kbId,
            Long nodeId,
            KnowledgeNodeDtos.SplitNodeRequest request
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        KbNode source = requireNodeInKb(kbId, nodeId);

        List<KnowledgeNodeDtos.SplitSectionInput> parts =
                request != null && request.sections() != null && !request.sections().isEmpty()
                        ? request.sections()
                        : autoSplitMarkdownSections(source);

        if (parts.size() < 2) {
            throw BusinessException.badRequest(40033, "当前节点内容较短，无法自动拆分，请手动填写至少 2 个拆分子项");
        }

        boolean asSiblings = request != null && "SIBLINGS".equalsIgnoreCase(request.mode());
        long targetParentId = asSiblings
                ? (source.getParentId() != null ? source.getParentId() : 0L)
                : source.getId();

        int baseOrder = listSiblings(kbId, targetParentId).stream()
                .map(KbNode::getSortOrder)
                .filter(Objects::nonNull)
                .max(Integer::compareTo)
                .orElse(0);

        List<KnowledgeBaseDtos.KbNodeResponse> createdResponses = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            KnowledgeNodeDtos.SplitSectionInput sec = parts.get(i);
            KbNode child = KbNode.newRichText(currentUser.userId());
            child.setKbId(kbId);
            child.setParentId(targetParentId);
            child.setNodeType(asSiblings ? source.getNodeType() : "CONCEPT");
            child.setTitle(truncate(sec.title().trim(), 240));
            String content = trimToNull(sec.contentMarkdown());
            String summary = trimToNull(sec.summary());
            if (summary == null && content != null) {
                summary = truncate(content.replace('\n', ' '), 240);
            }
            child.setSummary(summary);
            child.setContentMarkdown(content != null ? content : summary);
            child.setSourceAnchorsJson(source.getSourceAnchorsJson());
            child.setSourceFileRemoved(source.getSourceFileRemoved() != null ? source.getSourceFileRemoved() : 0);
            child.setSortOrder(baseOrder + i + 1);
            child.setVersion(1);
            child.setLastModifiedBy(currentUser.userId());
            kbNodeMapper.insert(child);

            KbNode inserted = kbNodeMapper.selectById(child.getId());
            createdResponses.add(toNodeResponse(inserted != null ? inserted : child, List.of()));
        }

        source.setIsUserEdited(1);
        source.setLastModifiedBy(currentUser.userId());
        kbNodeMapper.updateById(source);
        touchKb(kb, currentUser.userId());
        return createdResponses;
    }

    @Transactional
    public KnowledgeNodeDtos.DeleteNodeResult deleteNode(
            AuthenticatedUser currentUser,
            Long kbId,
            Long nodeId,
            boolean cascadeChildren
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        KbNode target = requireNodeInKb(kbId, nodeId);

        List<KbNode> allNodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>().eq(KbNode::getKbId, kbId)
        );
        Map<Long, KbNode> nodeById = new HashMap<>();
        Map<Long, List<KbNode>> childrenMap = new HashMap<>();
        for (KbNode n : allNodes) {
            nodeById.put(n.getId(), n);
            long pid = n.getParentId() != null ? n.getParentId() : 0L;
            childrenMap.computeIfAbsent(pid, k -> new ArrayList<>()).add(n);
        }

        // TASK-020 / REQ-010: 工作组 Editor 仅可直接删除本人创建的原生自建文档（级联时校验整个子树）
        boolean canDeleteAnyNode = kbPermissionService == null
                || kbPermissionService.canDirectManageSourceFiles(currentUser, kb);
        if (!canDeleteAnyNode) {
            if (!currentUser.userId().equals(target.getCreatedBy())) {
                throw BusinessException.forbidden(40327, "工作组编辑者仅可直接删除本人创建的自建文档，删除他人创建的文档需管理员权限");
            }
            if (cascadeChildren) {
                List<Long> subtreeIds = new ArrayList<>();
                collectSubtreeIds(nodeId, childrenMap, subtreeIds, new HashSet<>());
                for (Long sid : subtreeIds) {
                    KbNode sub = nodeById.get(sid);
                    if (sub != null && !currentUser.userId().equals(sub.getCreatedBy())) {
                        throw BusinessException.forbidden(40327, "子树中包含他人创建的自建文档，工作组编辑者无权级联删除");
                    }
                }
            }
        }

        int deletedCount = 0;
        int promotedCount = 0;

        AiPythonClient pyClient = aiPythonClientProvider.getIfAvailable();
        if (cascadeChildren) {
            List<Long> toDelete = new ArrayList<>();
            collectSubtreeIds(nodeId, childrenMap, toDelete, new HashSet<>());
            for (Long id : toDelete) {
                kbNodeMapper.deleteById(id);
                if (pyClient != null) {
                    pyClient.deleteVectorsByNodeQuietly(kbId, id);
                }
                deletedCount++;
            }
        } else {
            long parentId = target.getParentId() != null ? target.getParentId() : 0L;
            for (KbNode child : childrenMap.getOrDefault(nodeId, List.of())) {
                child.setParentId(parentId);
                child.setLastModifiedBy(currentUser.userId());
                kbNodeMapper.updateById(child);
                promotedCount++;
            }
            kbNodeMapper.deleteById(nodeId);
            if (pyClient != null) {
                pyClient.deleteVectorsByNodeQuietly(kbId, nodeId);
            }
            deletedCount = 1;
        }

        touchKb(kb, currentUser.userId());
        return new KnowledgeNodeDtos.DeleteNodeResult(String.valueOf(nodeId), deletedCount, promotedCount);
    }

    @Transactional
    public KnowledgeNodeDtos.ReorganizeNodeResponse reorganizeNode(
            AuthenticatedUser currentUser,
            Long kbId,
            Long nodeId,
            KnowledgeNodeDtos.ReorganizeNodeRequest request
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        KbNode node = requireNodeInKb(kbId, nodeId);

        AiPythonClient pyClient = aiPythonClientProvider.getIfAvailable();
        if (pyClient == null) {
            throw BusinessException.internalError("AI 处理服务未初始化");
        }

        boolean suggestChildren = request != null && Boolean.TRUE.equals(request.suggestChildren());
        boolean applyImmediately = request == null || request.applyImmediately() == null || request.applyImmediately();

        AiProviderService.ResolvedProviderRuntime chatRuntime = null;
        try {
            chatRuntime = aiProviderService.resolveRuntimeProvider(
                    currentUser,
                    "CHAT",
                    request != null ? request.providerId() : null,
                    "DOC_STAGE2"
            );
        } catch (Exception ignored) {
            // 未配置模型时交由 ai-python 确定性结构重整降级处理
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kb_id", String.valueOf(kbId));
        payload.put("title", node.getTitle());
        payload.put("summary", node.getSummary() != null ? node.getSummary() : "");
        payload.put("content_markdown", node.getContentMarkdown() != null ? node.getContentMarkdown() : "");
        if (request != null && request.instruction() != null && !request.instruction().isBlank()) {
            payload.put("instruction", request.instruction().trim());
        }
        payload.put("suggest_children", suggestChildren);
        if (chatRuntime != null) {
            Map<String, Object> cp = new LinkedHashMap<>();
            cp.put("litellm_model", chatRuntime.litellmModel());
            cp.put("api_base", chatRuntime.config().getBaseUrl());
            cp.put("api_key", chatRuntime.decryptedApiKey());
            cp.put("supports_reasoning_effort", Integer.valueOf(1).equals(chatRuntime.config().getSupportsReasoningEffort()));
            payload.put("chat_provider", cp);
        }

        long startMs = System.currentTimeMillis();
        JsonNode result = pyClient.reorganizeNode(payload);
        int latencyMs = (int) Math.max(1L, System.currentTimeMillis() - startMs);

        String mode = result.path("mode").asText("heuristic");
        String nextTitle = result.path("title").asText(node.getTitle());
        String nextSummary = result.path("summary").asText(node.getSummary() != null ? node.getSummary() : "");
        String nextMd = result.path("content_markdown").asText(node.getContentMarkdown() != null ? node.getContentMarkdown() : "");

        List<String> keywords = new ArrayList<>();
        if (result.has("keywords") && result.get("keywords").isArray()) {
            for (JsonNode k : result.get("keywords")) {
                if (!k.asText("").isBlank()) keywords.add(k.asText());
            }
        }

        List<KnowledgeNodeDtos.SuggestedChildDto> suggestedChildren = new ArrayList<>();
        if (result.has("suggested_children") && result.get("suggested_children").isArray()) {
            for (JsonNode c : result.get("suggested_children")) {
                String ct = c.path("title").asText("").trim();
                if (!ct.isBlank()) {
                    suggestedChildren.add(new KnowledgeNodeDtos.SuggestedChildDto(
                            ct,
                            c.path("summary").asText(""),
                            c.path("content_markdown").asText("")
                    ));
                }
            }
        }

        // 审计记录 AI Token 用量
        if (chatRuntime != null && result.has("token_usage") && result.get("token_usage").isObject()) {
            JsonNode u = result.get("token_usage");
            aiProviderService.recordCallLog(
                    currentUser.userId(),
                    chatRuntime.config(),
                    "DOC_STAGE2",
                    u.path("prompt_tokens").asInt(0),
                    u.path("completion_tokens").asInt(0),
                    u.path("total_tokens").asInt(0),
                    latencyMs,
                    "SUCCESS",
                    null
            );
        }

        List<KnowledgeBaseDtos.KbNodeResponse> createdChildren = new ArrayList<>();
        if (applyImmediately) {
            node.setTitle(truncate(nextTitle, 240));
            node.setSummary(truncate(nextSummary, 900));
            node.setContentMarkdown(nextMd);
            node.setIsUserEdited(1);
            node.setLastModifiedBy(currentUser.userId());
            kbNodeMapper.updateById(node);

            if (suggestChildren && !suggestedChildren.isEmpty()) {
                int order = listSiblings(kbId, node.getId()).size();
                for (KnowledgeNodeDtos.SuggestedChildDto sc : suggestedChildren) {
                    KbNode child = KbNode.newRichText(currentUser.userId());
                    child.setKbId(kbId);
                    child.setParentId(node.getId());
                    child.setNodeType("CONCEPT");
                    child.setTitle(truncate(sc.title(), 240));
                    child.setSummary(truncate(sc.summary(), 500));
                    child.setContentMarkdown(sc.contentMarkdown() != null && !sc.contentMarkdown().isBlank()
                            ? sc.contentMarkdown()
                            : sc.summary());
                    child.setSourceAnchorsJson(node.getSourceAnchorsJson());
                    child.setSourceFileRemoved(node.getSourceFileRemoved() != null ? node.getSourceFileRemoved() : 0);
                    child.setSortOrder(++order);
                    child.setVersion(1);
                    child.setLastModifiedBy(currentUser.userId());
                    kbNodeMapper.insert(child);
                    KbNode inserted = kbNodeMapper.selectById(child.getId());
                    createdChildren.add(toNodeResponse(inserted != null ? inserted : child, List.of()));
                }
            }
            touchKb(kb, currentUser.userId());
        }

        KbNode latest = kbNodeMapper.selectById(nodeId);
        return new KnowledgeNodeDtos.ReorganizeNodeResponse(
                toNodeResponse(latest != null ? latest : node, createdChildren),
                mode,
                keywords,
                suggestedChildren,
                createdChildren
        );
    }

    private List<KnowledgeNodeDtos.SplitSectionInput> autoSplitMarkdownSections(KbNode source) {
        String raw = source.getContentMarkdown() != null ? source.getContentMarkdown() : source.getSummary();
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String normalized = raw.replace("\r\n", "\n").trim();
        // 优先按二级/三级 Markdown 标题拆分
        String[] lines = normalized.split("\n");
        List<KnowledgeNodeDtos.SplitSectionInput> byHeadings = new ArrayList<>();
        String curTitle = null;
        StringBuilder curBody = new StringBuilder();
        for (String line : lines) {
            String t = line.trim();
            if (t.matches("^#{1,3}\\s+.+")) {
                if (curTitle != null && !curBody.isEmpty()) {
                    byHeadings.add(new KnowledgeNodeDtos.SplitSectionInput(curTitle, null, curBody.toString().trim()));
                }
                curTitle = t.replaceFirst("^#{1,3}\\s+", "").trim();
                curBody.setLength(0);
            } else {
                curBody.append(line).append("\n");
            }
        }
        if (curTitle != null && !curBody.isEmpty()) {
            byHeadings.add(new KnowledgeNodeDtos.SplitSectionInput(curTitle, null, curBody.toString().trim()));
        }
        if (byHeadings.size() >= 2) {
            return byHeadings;
        }

        // 回退按空行段落拆分
        String[] paras = normalized.split("\\n{2,}");
        List<KnowledgeNodeDtos.SplitSectionInput> byParas = new ArrayList<>();
        int idx = 1;
        for (String p : paras) {
            String trimmed = p.trim();
            if (!trimmed.isEmpty()) {
                byParas.add(new KnowledgeNodeDtos.SplitSectionInput(
                        source.getTitle() + " · 拆分段 " + (idx++),
                        truncate(trimmed.replace('\n', ' '), 180),
                        trimmed
                ));
            }
        }
        return byParas;
    }

    private void collectSubtreeIds(
            Long rootId,
            Map<Long, List<KbNode>> childrenMap,
            List<Long> out,
            Set<Long> visited
    ) {
        if (!visited.add(rootId)) return;
        out.add(rootId);
        for (KbNode child : childrenMap.getOrDefault(rootId, List.of())) {
            collectSubtreeIds(child.getId(), childrenMap, out, visited);
        }
    }

    private void collectUniqueAnchors(
            String anchorsJson,
            List<Map<String, Object>> out,
            Set<String> seenKeys
    ) {
        if (anchorsJson == null || anchorsJson.isBlank()) return;
        try {
            JsonNode arr = objectMapper.readTree(anchorsJson);
            if (!arr.isArray()) return;
            for (JsonNode item : arr) {
                String fid = item.path("file_id").asText("");
                String fname = item.path("filename").asText("");
                Integer pageNo = item.has("page_no") && !item.get("page_no").isNull()
                        ? item.get("page_no").asInt()
                        : null;
                String loc = item.path("location_label").asText("");
                String key = fid + "|" + pageNo + "|" + loc;
                if (seenKeys.add(key)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("file_id", fid);
                    m.put("filename", fname);
                    m.put("page_no", pageNo);
                    m.put("location_label", loc);
                    out.add(m);
                }
            }
        } catch (Exception ignored) {
            // ignore malformed anchor json
        }
    }

    private List<KbNode> listSiblings(Long kbId, Long parentId) {
        return kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getKbId, kbId)
                        .eq(KbNode::getAssetOrigin, "NATIVE")
                        .eq(KbNode::getParentId, parentId)
                        .orderByAsc(KbNode::getSortOrder)
                        .orderByAsc(KbNode::getId)
        );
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
        if (!node.isNativeDocument()) {
            throw BusinessException.forbidden(40370, "原件解析节点只读，请在自建文档中编辑");
        }
        return node;
    }

    private void touchKb(KnowledgeBase kb, Long userId) {
        kb.setLastModifiedBy(userId);
        kb.setLastModifiedAt(LocalDateTime.now());
        knowledgeBaseMapper.updateById(kb);
    }

    private KnowledgeBaseDtos.KbNodeResponse toNodeResponse(
            KbNode node,
            List<KnowledgeBaseDtos.KbNodeResponse> children
    ) {
        return new KnowledgeBaseDtos.KbNodeResponse(
                String.valueOf(node.getId()),
                String.valueOf(node.getKbId()),
                node.getParentId() != null ? String.valueOf(node.getParentId()) : "0",
                node.getNodeType(),
                node.getTitle(),
                node.getSummary(),
                node.getContentMarkdown(),
                knowledgeBaseService.parseSourceAnchors(node.getSourceAnchorsJson()),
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

    private String normalizeNodeType(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback != null ? fallback : "CONCEPT";
        }
        String upper = raw.trim().toUpperCase();
        return VALID_NODE_TYPES.contains(upper) ? upper : (fallback != null ? fallback : "CONCEPT");
    }

    private String trimToNull(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }

    private String truncate(String raw, int maxLen) {
        if (raw == null) return null;
        return raw.length() > maxLen ? raw.substring(0, maxLen) : raw;
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "[]";
        }
    }

    private String serializeOptionalJson(Object raw) {
        if (raw == null) return null;
        if (raw instanceof String s) {
            String t = s.trim();
            return t.isEmpty() ? null : t;
        }
        try {
            return objectMapper.writeValueAsString(raw);
        } catch (Exception ex) {
            throw BusinessException.badRequest(40039, "文档结构 JSON 序列化失败");
        }
    }
}
