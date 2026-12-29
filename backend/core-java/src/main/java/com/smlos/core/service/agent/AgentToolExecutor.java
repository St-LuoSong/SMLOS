package com.smlos.core.service.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.AgentDtos;
import com.smlos.core.dto.DashboardDtos;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.dto.ExamTemplateDtos;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.dto.KnowledgeNodeDtos;
import com.smlos.core.dto.MistakeDtos;
import com.smlos.core.dto.VocabDtos;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.service.AiProviderService;
import com.smlos.core.service.AiPythonClient;
import com.smlos.core.service.ExamService;
import com.smlos.core.service.ExamTemplateService;
import com.smlos.core.service.KnowledgeBaseService;
import com.smlos.core.service.KnowledgeNodeService;
import com.smlos.core.service.LearningDiagnosisService;
import com.smlos.core.service.MistakeBookService;
import com.smlos.core.service.VocabService;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SMLOS Agent 域内工具执行器（TASK-028 / REQ-013 / ADR-021）。
 * 全部 12 个内置工具均直接调用现有真实业务服务，强制经过 AuthenticatedUser RBAC 鉴权与考前防泄密校验，
 * 并对超长输出进行结构化裁剪（保留 ID、页码与引用锚点）及自动登记工作成果中心索引。
 */
@Service
public class AgentToolExecutor {

    private static final int MAX_OBSERVATION_CHARS = 2400;

    public record ToolExecutionResult(
            boolean success,
            String summary,
            String observationJson,
            List<Map<String, Object>> citations,
            AgentDtos.ArtifactResponse createdArtifact,
            String errorMessage
    ) {
        public static ToolExecutionResult ok(
                String summary,
                String observationJson,
                List<Map<String, Object>> citations,
                AgentDtos.ArtifactResponse artifact
        ) {
            return new ToolExecutionResult(true, summary, observationJson, citations, artifact, null);
        }

        public static ToolExecutionResult fail(String errorMessage) {
            String safeErr = errorMessage != null && !errorMessage.isBlank() ? errorMessage : "工具执行失败";
            return new ToolExecutionResult(false, safeErr, "{\"error\":\"" + escapeJson(safeErr) + "\"}", List.of(), null, safeErr);
        }

        private static String escapeJson(String s) {
            return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
        }
    }

    private final AgentToolRegistry toolRegistry;
    private final KnowledgeBaseService knowledgeBaseService;
    private final KnowledgeNodeService knowledgeNodeService;
    private final MistakeBookService mistakeBookService;
    private final LearningDiagnosisService learningDiagnosisService;
    private final VocabService vocabService;
    private final ExamService examService;
    private final ExamTemplateService examTemplateService;
    private final AiProviderService aiProviderService;
    private final AiPythonClient aiPythonClient;
    private final AgentMemoryService memoryService;
    private final AgentArtifactService artifactService;
    private final ObjectMapper objectMapper;

    public AgentToolExecutor(
            AgentToolRegistry toolRegistry,
            KnowledgeBaseService knowledgeBaseService,
            KnowledgeNodeService knowledgeNodeService,
            MistakeBookService mistakeBookService,
            LearningDiagnosisService learningDiagnosisService,
            VocabService vocabService,
            ExamService examService,
            ExamTemplateService examTemplateService,
            AiProviderService aiProviderService,
            AiPythonClient aiPythonClient,
            AgentMemoryService memoryService,
            AgentArtifactService artifactService,
            ObjectMapper objectMapper
    ) {
        this.toolRegistry = toolRegistry;
        this.knowledgeBaseService = knowledgeBaseService;
        this.knowledgeNodeService = knowledgeNodeService;
        this.mistakeBookService = mistakeBookService;
        this.learningDiagnosisService = learningDiagnosisService;
        this.vocabService = vocabService;
        this.examService = examService;
        this.examTemplateService = examTemplateService;
        this.aiProviderService = aiProviderService;
        this.aiPythonClient = aiPythonClient;
        this.memoryService = memoryService;
        this.artifactService = artifactService;
        this.objectMapper = objectMapper;
    }

    public String resolveKbNameQuietly(AuthenticatedUser user, Long kbId) {
        if (kbId == null) return null;
        try {
            KnowledgeBase kb = knowledgeBaseService.requireReadableKb(user, kbId);
            return kb.getName();
        } catch (Exception ignored) {
            return null;
        }
    }

    public ToolExecutionResult execute(
            AuthenticatedUser currentUser,
            Long runId,
            Long stepId,
            Long defaultKbId,
            String toolName,
            Map<String, Object> rawArgs
    ) {
        if (toolRegistry.isForbiddenToolName(toolName)) {
            return ToolExecutionResult.fail("安全拦截：该操作属于禁止调用的敏感/越权范围，已拒绝执行。");
        }
        Map<String, Object> args = rawArgs != null ? rawArgs : Map.of();
        try {
            return switch (toolName) {
                case "list_user_kbs" -> execListUserKbs(currentUser, args);
                case "search_kb_hybrid" -> execSearchKbHybrid(currentUser, defaultKbId, args);
                case "get_kb_outline" -> execGetKbOutline(currentUser, defaultKbId, args);
                case "query_mistake_book" -> execQueryMistakeBook(currentUser, defaultKbId, args);
                case "get_learning_diagnosis" -> execGetLearningDiagnosis(currentUser, args);
                case "get_vocab_due_summary" -> execGetVocabDueSummary(currentUser, args);
                case "list_exam_templates" -> execListExamTemplates(currentUser, args);
                case "create_kb_note" -> execCreateKbNote(currentUser, runId, stepId, defaultKbId, args);
                case "create_kb_mindmap" -> execCreateKbMindmap(currentUser, runId, stepId, defaultKbId, args);
                case "generate_targeted_exam" -> execGenerateTargetedExam(currentUser, runId, stepId, defaultKbId, args);
                case "add_words_to_vocab_book" -> execAddWordsToVocabBook(currentUser, runId, stepId, args);
                case "save_learner_memory" -> execSaveLearnerMemory(currentUser, runId, args);
                default -> ToolExecutionResult.fail("未注册的后端工具：" + toolName);
            };
        } catch (BusinessException ex) {
            return ToolExecutionResult.fail(ex.getMessage());
        } catch (Exception ex) {
            return ToolExecutionResult.fail("工具执行异常：" + ex.getMessage());
        }
    }

    // ==================== Tier 1: 只读检索工具（7 个） ====================

    private ToolExecutionResult execListUserKbs(AuthenticatedUser user, Map<String, Object> args) {
        String keyword = strOrNull(args.get("keyword"));
        List<KnowledgeBaseDtos.KbResponse> kbs = knowledgeBaseService.listKnowledgeBases(
                user, keyword, null, "active", "updated_desc"
        );
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < Math.min(kbs.size(), 25); i++) {
            KnowledgeBaseDtos.KbResponse kb = kbs.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("kb_id", kb.id());
            row.put("name", kb.name());
            row.put("category", kb.category());
            row.put("file_count", kb.fileCount());
            row.put("node_count", kb.nodeCount());
            row.put("access_role", kb.accessRole());
            row.put("can_edit", kb.canEdit());
            items.add(row);
        }
        Map<String, Object> payload = Map.of("total", kbs.size(), "knowledge_bases", items);
        return ToolExecutionResult.ok(
                "已查询到 " + kbs.size() + " 个可访问知识库",
                toTruncatedJson(payload),
                List.of(),
                null
        );
    }

    private ToolExecutionResult execSearchKbHybrid(AuthenticatedUser user, Long defaultKbId, Map<String, Object> args) {
        Long kbId = resolveKbId(args.get("kb_id"), defaultKbId);
        String query = strOrNull(args.get("query"));
        if (query == null) {
            return ToolExecutionResult.fail("检索关键词 query 不能为空");
        }
        KnowledgeBase kb = knowledgeBaseService.requireReadableKb(user, kbId);
        int topK = clampInt(args.get("top_k"), 6, 1, 10);

        Map<String, Object> embMap = null;
        try {
            AiProviderService.ResolvedProviderRuntime emb =
                    aiProviderService.resolveRuntimeProvider(user, "EMBEDDING", null, "AGENT_RAG_EMBED");
            embMap = new LinkedHashMap<>();
            embMap.put("litellm_model", emb.litellmModel());
            embMap.put("api_base", emb.config().getBaseUrl());
            embMap.put("api_key", emb.decryptedApiKey());
        } catch (Exception ignored) {
            // 无配置 Embedding 时回退 Qdrant 稀疏/轻量混合检索
        }

        JsonNode resp = aiPythonClient.searchKbVectors(kbId, query, topK, embMap);
        JsonNode hitsNode = resp != null && resp.has("hits") ? resp.get("hits") : null;
        List<Map<String, Object>> snippets = new ArrayList<>();
        List<Map<String, Object>> citations = new ArrayList<>();
        if (hitsNode != null && hitsNode.isArray()) {
            int idx = 0;
            for (JsonNode hit : hitsNode) {
                idx++;
                String text = hit.path("text").asText("").replaceAll("\\s+", " ").trim();
                if (text.isEmpty()) continue;
                String trimmedText = text.length() > 360 ? text.substring(0, 360) + "…" : text;
                String filename = hit.path("filename").asText("未知文档");
                Integer pageNo = hit.has("page_no") && !hit.get("page_no").isNull() ? hit.get("page_no").asInt() : null;
                String locationLabel = hit.path("location_label").asText(pageNo != null ? ("第 " + pageNo + " 页") : "");
                String sectionTitle = hit.path("section_title").asText("");
                double score = Math.round(hit.path("score").asDouble(0.0) * 10000.0) / 10000.0;

                Map<String, Object> cit = new LinkedHashMap<>();
                cit.put("index", idx);
                cit.put("kb_id", String.valueOf(kbId));
                cit.put("file_id", hit.path("file_id").asText(""));
                cit.put("filename", filename);
                cit.put("page_no", pageNo);
                cit.put("location_label", locationLabel);
                cit.put("section_title", sectionTitle);
                cit.put("score", score);
                cit.put("snippet", trimmedText.length() > 200 ? trimmedText.substring(0, 200) + "…" : trimmedText);
                citations.add(cit);

                Map<String, Object> snip = new LinkedHashMap<>(cit);
                snip.put("text", trimmedText);
                snippets.add(snip);
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kb_id", String.valueOf(kbId));
        payload.put("kb_name", kb.getName());
        payload.put("query", query);
        payload.put("hit_count", snippets.size());
        payload.put("hits", snippets);
        return ToolExecutionResult.ok(
                "在《" + kb.getName() + "》命中 " + snippets.size() + " 条知识片段",
                toTruncatedJson(payload),
                citations,
                null
        );
    }

    private ToolExecutionResult execGetKbOutline(AuthenticatedUser user, Long defaultKbId, Map<String, Object> args) {
        Long kbId = resolveKbId(args.get("kb_id"), defaultKbId);
        int limit = clampInt(args.get("limit"), 40, 1, 80);
        KnowledgeBaseDtos.KbOutlineResponse outline = knowledgeBaseService.listKnowledgeBaseNodes(user, kbId, null, false);
        List<Map<String, Object>> nodes = new ArrayList<>();
        flattenOutlineNodes(outline.tree(), nodes, limit, 0);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kb_id", String.valueOf(kbId));
        payload.put("total_nodes", outline.totalNodes());
        payload.put("nodes", nodes);
        return ToolExecutionResult.ok(
                "已读取知识库目录大纲（共 " + outline.totalNodes() + " 个节点，返回前 " + nodes.size() + " 项）",
                toTruncatedJson(payload),
                List.of(),
                null
        );
    }

    private void flattenOutlineNodes(
            List<KnowledgeBaseDtos.KbNodeResponse> tree,
            List<Map<String, Object>> out,
            int limit,
            int depth
    ) {
        if (tree == null || out.size() >= limit || depth > 5) return;
        for (KnowledgeBaseDtos.KbNodeResponse n : tree) {
            if (out.size() >= limit) return;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("node_id", n.id());
            row.put("parent_id", n.parentId());
            row.put("depth", depth);
            row.put("title", n.title());
            row.put("asset_origin", n.assetOrigin());
            row.put("doc_format", n.docFormat());
            if (n.summary() != null && !n.summary().isBlank()) {
                row.put("summary", truncate(n.summary(), 120));
            }
            out.add(row);
            if (n.children() != null && !n.children().isEmpty()) {
                flattenOutlineNodes(n.children(), out, limit, depth + 1);
            }
        }
    }

    private ToolExecutionResult execQueryMistakeBook(AuthenticatedUser user, Long defaultKbId, Map<String, Object> args) {
        Long kbId = parseOptionalId(args.get("kb_id"));
        if (kbId == null && Boolean.TRUE.equals(args.get("use_default_kb"))) {
            kbId = defaultKbId;
        }
        String masteryStatus = strOrNull(args.get("mastery_status"));
        int limit = clampInt(args.get("limit"), 10, 1, 20);

        MistakeDtos.MistakeStatsResponse stats = mistakeBookService.getWeakPointStats(user, kbId);
        List<MistakeDtos.MistakeEntryResponse> entries = mistakeBookService.listMistakes(
                user, kbId, null, null, null, masteryStatus != null ? masteryStatus : "UNMASTERED", null
        );
        List<Map<String, Object>> samples = new ArrayList<>();
        for (int i = 0; i < Math.min(entries.size(), limit); i++) {
            MistakeDtos.MistakeEntryResponse e = entries.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("mistake_id", e.id());
            row.put("kb_id", e.kbId());
            row.put("kb_name", e.kbName());
            row.put("question_type", e.questionType());
            row.put("difficulty", e.difficulty());
            row.put("mastery_status", e.masteryStatus());
            row.put("wrong_count", e.wrongCount());
            row.put("stem", truncate(e.stem(), 140));
            row.put("knowledge_nodes", e.knowledgeNodes() != null
                    ? e.knowledgeNodes().stream().map(MistakeDtos.NodeTagDto::title).toList()
                    : List.of());
            samples.add(row);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("total_mistakes", stats.totalMistakes());
        payload.put("unmastered_count", stats.unmasteredCount());
        payload.put("reviewing_count", stats.reviewingCount());
        payload.put("mastered_count", stats.masteredCount());
        payload.put("mastery_percent", stats.masteryPercent());
        payload.put("weak_knowledge_nodes", stats.weakKnowledgeNodes() != null
                ? stats.weakKnowledgeNodes().stream().limit(8).toList()
                : List.of());
        payload.put("sample_mistakes", samples);
        return ToolExecutionResult.ok(
                "共检索到 " + stats.totalMistakes() + " 道错题（未掌握 " + stats.unmasteredCount() + " 道）",
                toTruncatedJson(payload),
                List.of(),
                null
        );
    }

    private ToolExecutionResult execGetLearningDiagnosis(AuthenticatedUser user, Map<String, Object> args) {
        int days = clampInt(args.get("days"), 30, 7, 180);
        DashboardDtos.LearningDiagnosisResponse diag = learningDiagnosisService.getLearningDiagnosis(user, days);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("days", days);
        payload.put("kpi", diag.kpi());
        payload.put("question_type_accuracy", diag.questionTypeAccuracy());
        payload.put("mistake_mastery", diag.mistakeMastery());
        payload.put("weak_nodes", diag.weakNodes() != null ? diag.weakNodes().stream().limit(8).toList() : List.of());
        return ToolExecutionResult.ok(
                "已生成近 " + days + " 天学情诊断（平均正确率 " + diag.kpi().averageAccuracyPercent() + "%，连续学习 "
                        + diag.kpi().studyStreakDays() + " 天）",
                toTruncatedJson(payload),
                List.of(),
                null
        );
    }

    private ToolExecutionResult execGetVocabDueSummary(AuthenticatedUser user, Map<String, Object> args) {
        Long bookId = parseOptionalId(args.get("book_id"));
        int previewLimit = clampInt(args.get("preview_limit"), 12, 1, 20);
        VocabDtos.VocabOverviewResponse overview = vocabService.getOverview(user);
        List<Map<String, Object>> duePreview = new ArrayList<>();
        int dueTotal = overview.stats() != null ? overview.stats().dueReviewCount() : 0;
        try {
            VocabDtos.StudyQueueResponse queue = vocabService.getStudyQueue(user, bookId, "CARD", 0);
            dueTotal = queue.dueTotal();
            if (queue.items() != null) {
                for (int i = 0; i < Math.min(queue.items().size(), previewLimit); i++) {
                    VocabDtos.StudyQueueItemDto item = queue.items().get(i);
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("word", item.word());
                    row.put("phonetic", item.phonetic());
                    row.put("translation", truncate(item.translation(), 80));
                    row.put("queue_kind", item.queueKind());
                    row.put("status", item.status());
                    row.put("lapses", item.lapses());
                    duePreview.add(row);
                }
            }
        } catch (Exception ignored) {
            // 无可用词库时仅返回概览统计
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stats", overview.stats());
        payload.put("active_book", overview.activeBook() != null ? Map.of(
                "id", overview.activeBook().id(),
                "name", overview.activeBook().name(),
                "word_count", overview.activeBook().wordCount(),
                "due_count", overview.activeBook().dueCount()
        ) : null);
        payload.put("due_total", dueTotal);
        payload.put("preview_words", duePreview);
        return ToolExecutionResult.ok(
                "英语词库当前到期复习 " + dueTotal + " 词（预览 " + duePreview.size() + " 词）",
                toTruncatedJson(payload),
                List.of(),
                null
        );
    }

    private ToolExecutionResult execListExamTemplates(AuthenticatedUser user, Map<String, Object> args) {
        String keyword = strOrNull(args.get("keyword"));
        List<ExamTemplateDtos.ExamTemplateResponse> templates =
                examTemplateService.listTemplates(user, "ALL", "ALL", "ALL", keyword);
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < Math.min(templates.size(), 15); i++) {
            ExamTemplateDtos.ExamTemplateResponse t = templates.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("template_id", t.id());
            row.put("name", t.name());
            row.put("scope", t.scope());
            row.put("exam_type", t.examType());
            row.put("subject_tag", t.subjectTag());
            row.put("duration_minutes", t.durationMinutes());
            row.put("total_score", t.totalScore());
            row.put("total_question_count", t.totalQuestionCount());
            items.add(row);
        }
        return ToolExecutionResult.ok(
                "找到 " + templates.size() + " 套可用试卷模板",
                toTruncatedJson(Map.of("total", templates.size(), "templates", items)),
                List.of(),
                null
        );
    }

    // ==================== Tier 2: 受控写工具（5 个，需经 HITL 审批后执行） ====================

    private ToolExecutionResult execCreateKbNote(
            AuthenticatedUser user,
            Long runId,
            Long stepId,
            Long defaultKbId,
            Map<String, Object> args
    ) {
        Long kbId = resolveKbId(args.get("kb_id"), defaultKbId);
        // 严格二次 RBAC 校验：Viewer / 非成员会直接被阻断（403）
        knowledgeBaseService.requireEditableKb(user, kbId);
        String title = strOrNull(args.get("title"));
        String md = strOrNull(args.get("content_markdown"));
        if (title == null || md == null) {
            return ToolExecutionResult.fail("创建笔记需要提供 title 与 content_markdown");
        }
        String summary = strOrNull(args.get("summary"));
        KnowledgeBaseDtos.KbNodeResponse created = knowledgeNodeService.createNode(
                user,
                kbId,
                new KnowledgeNodeDtos.CreateNodeRequest(
                        0L, "NOTE_DOC", title, summary != null ? summary : truncate(md.replaceAll("#+\\s*", ""), 120),
                        md, "RICH_TEXT", null, null
                )
        );
        String route = "/knowledge/" + kbId + "?nodeId=" + created.id();
        AgentDtos.ArtifactResponse artifact = artifactService.registerArtifact(
                user.userId(),
                runId,
                stepId,
                kbId,
                "RICH_TEXT",
                created.title(),
                "KB_NODE",
                Long.parseLong(created.id()),
                route,
                created.summary(),
                "md",
                md.getBytes(StandardCharsets.UTF_8).length
        );
        Map<String, Object> payload = Map.of(
                "node_id", created.id(),
                "kb_id", String.valueOf(kbId),
                "title", created.title(),
                "artifact_id", artifact.id(),
                "target_route", route
        );
        return ToolExecutionResult.ok(
                "已新建复习笔记《" + created.title() + "》并归档至工作成果中心",
                toTruncatedJson(payload),
                List.of(),
                artifact
        );
    }

    private ToolExecutionResult execCreateKbMindmap(
            AuthenticatedUser user,
            Long runId,
            Long stepId,
            Long defaultKbId,
            Map<String, Object> args
    ) {
        Long kbId = resolveKbId(args.get("kb_id"), defaultKbId);
        knowledgeBaseService.requireEditableKb(user, kbId);
        String title = strOrNull(args.get("title"));
        String rootTopic = strOrNull(args.get("root_topic"));
        if (title == null) {
            title = rootTopic != null ? rootTopic : "课程复习思维导图";
        }
        if (rootTopic == null) {
            rootTopic = title;
        }
        Map<String, Object> mindmapDoc = buildMindmapDocument(rootTopic, args.get("branches"));
        String summary = buildMindmapPlainSummary(rootTopic, args.get("branches"));
        KnowledgeBaseDtos.KbNodeResponse created = knowledgeNodeService.createNode(
                user,
                kbId,
                new KnowledgeNodeDtos.CreateNodeRequest(
                        0L, "NOTE_DOC", title, truncate(summary, 240), summary, "MINDMAP", null, mindmapDoc
                )
        );
        String route = "/knowledge/" + kbId + "?nodeId=" + created.id();
        long byteSize = toTruncatedJson(mindmapDoc).getBytes(StandardCharsets.UTF_8).length;
        AgentDtos.ArtifactResponse artifact = artifactService.registerArtifact(
                user.userId(),
                runId,
                stepId,
                kbId,
                "MINDMAP",
                created.title(),
                "KB_NODE",
                Long.parseLong(created.id()),
                route,
                truncate(summary, 240),
                "mindmap",
                byteSize
        );
        Map<String, Object> payload = Map.of(
                "node_id", created.id(),
                "kb_id", String.valueOf(kbId),
                "title", created.title(),
                "artifact_id", artifact.id(),
                "target_route", route
        );
        return ToolExecutionResult.ok(
                "已新建思维导图《" + created.title() + "》并归档至工作成果中心",
                toTruncatedJson(payload),
                List.of(),
                artifact
        );
    }

    private ToolExecutionResult execGenerateTargetedExam(
            AuthenticatedUser user,
            Long runId,
            Long stepId,
            Long defaultKbId,
            Map<String, Object> args
    ) {
        Long primaryKbId = resolveKbId(args.get("kb_id"), defaultKbId);
        List<String> kbIds = toStringList(args.get("kb_ids"));
        if (kbIds.isEmpty()) {
            kbIds = List.of(String.valueOf(primaryKbId));
        } else if (!kbIds.contains(String.valueOf(primaryKbId))) {
            List<String> merged = new ArrayList<>();
            merged.add(String.valueOf(primaryKbId));
            merged.addAll(kbIds);
            kbIds = merged;
        }
        for (String idStr : kbIds) {
            knowledgeBaseService.requireReadableKb(user, Long.parseLong(idStr));
        }

        String title = strOrNull(args.get("title"));
        if (title == null) {
            title = "AI 靶向强化练习卷";
        }
        String focusTopics = strOrNull(args.get("focus_topics"));
        List<String> kbNodeIds = toStringList(args.get("kb_node_ids"));
        Long templateId = parseOptionalId(args.get("template_id"));

        ExamDtos.PaperPreviewDetailResponse result;
        if (templateId != null) {
            String diffPref = mapTemplateDifficultyPref(strOrNull(args.get("difficulty")));
            ExamTemplateDtos.GenerateFromTemplateRequest tplReq = new ExamTemplateDtos.GenerateFromTemplateRequest(
                    kbIds,
                    title,
                    focusTopics != null ? "由智学 Agent 结合薄弱点按模板生成：" + focusTopics : "由智学 Agent 按模板生成",
                    kbNodeIds.isEmpty() ? null : kbNodeIds,
                    diffPref,
                    "AI_ONLY",
                    "STRICT",
                    0,
                    null,
                    null,
                    focusTopics,
                    true,
                    null,
                    null,
                    null
            );
            result = examTemplateService.generatePaperFromTemplate(user, templateId, tplReq);
        } else {
            int totalCount = clampInt(args.get("question_count"), 10, 3, 30);
            String diff = mapQuestionDifficulty(strOrNull(args.get("difficulty")));
            int singleCount = Math.max(2, (int) Math.round(totalCount * 0.5));
            int shortCount = Math.max(1, totalCount - singleCount);
            List<ExamDtos.QuestionTypeSpecRequest> specs = List.of(
                    new ExamDtos.QuestionTypeSpecRequest("SINGLE_CHOICE", diff, singleCount, 5.0, 1, "一、选择题", "考查核心概念理解"),
                    new ExamDtos.QuestionTypeSpecRequest("SHORT_ANSWER", diff, shortCount, 10.0, 2, "二、简答与分析题", "考查薄弱点推导与应用")
            );
            ExamDtos.GenerateExamRequest genReq = new ExamDtos.GenerateExamRequest(
                    String.valueOf(primaryKbId),
                    kbIds,
                    null,
                    title,
                    focusTopics != null ? "由智学 Agent 针对薄弱点生成：" + focusTopics : "由智学 Agent 生成",
                    kbNodeIds.isEmpty() ? null : kbNodeIds,
                    "AI_ONLY",
                    "STRICT",
                    specs,
                    null,
                    0,
                    null,
                    null,
                    focusTopics,
                    null,
                    null,
                    60
            );
            result = examService.generatePaper(user, genReq);
        }

        ExamDtos.PaperSummaryResponse paper = result.paper();
        String route = "/exams/" + paper.id() + "/preview";
        String summary = "共 " + paper.questionCount() + " 题 · 总分 " + paper.totalScore() + " 分 · 草稿状态（可先预览审核）";
        AgentDtos.ArtifactResponse artifact = artifactService.registerArtifact(
                user.userId(),
                runId,
                stepId,
                primaryKbId,
                "EXAM_PAPER",
                paper.title(),
                "EXAM_PAPER",
                Long.parseLong(paper.id()),
                route,
                summary,
                "exam",
                paper.questionCount()
        );
        // 安全红线：仅返回草稿元信息与预览路由，绝不把试题答案和评分细则回灌给对话流
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("paper_id", paper.id());
        payload.put("title", paper.title());
        payload.put("status", paper.status());
        payload.put("question_count", paper.questionCount());
        payload.put("total_score", paper.totalScore());
        payload.put("artifact_id", artifact.id());
        payload.put("target_route", route);
        return ToolExecutionResult.ok(
                "已生成草稿试卷《" + paper.title() + "》（" + paper.questionCount() + " 题 / " + paper.totalScore() + " 分）",
                toTruncatedJson(payload),
                List.of(),
                artifact
        );
    }

    private ToolExecutionResult execAddWordsToVocabBook(
            AuthenticatedUser user,
            Long runId,
            Long stepId,
            Map<String, Object> args
    ) {
        List<String> words = toStringList(args.get("words"));
        if (words.isEmpty()) {
            return ToolExecutionResult.fail("请至少提供 1 个英文单词");
        }
        if (words.size() > 50) {
            words = words.subList(0, 50);
        }
        Long bookId = parseOptionalId(args.get("book_id"));
        String bookName = strOrNull(args.get("book_name"));
        String desc = strOrNull(args.get("description"));
        int addedCount;
        int totalBookWords;
        List<String> unmatched = List.of();
        if (bookId == null) {
            String effectiveName = bookName != null ? bookName : "智学 Agent 生词本";
            VocabDtos.VocabBookDto created = vocabService.createUserBook(
                    user,
                    new VocabDtos.CreateWordBookRequest(effectiveName, desc, "indigo", words)
            );
            bookId = Long.parseLong(created.id());
            bookName = created.name();
            addedCount = created.wordCount();
            totalBookWords = created.wordCount();
        } else {
            VocabDtos.AddWordsResultResponse res = vocabService.addWordsToBook(
                    user, bookId, new VocabDtos.AddWordsToBookRequest(words)
            );
            addedCount = res.addedCount();
            totalBookWords = res.totalBookWords();
            unmatched = res.unmatchedWords() != null ? res.unmatchedWords() : List.of();
            if (bookName == null) {
                bookName = "单词本 #" + bookId;
            }
        }
        String route = "/english?bookId=" + bookId;
        String summary = "新增 " + addedCount + " 词，词本共 " + totalBookWords + " 词";
        AgentDtos.ArtifactResponse artifact = artifactService.registerArtifact(
                user.userId(),
                runId,
                stepId,
                null,
                "VOCAB_BOOK",
                bookName,
                "VOCAB_BOOK",
                bookId,
                route,
                summary,
                "vocab",
                totalBookWords
        );
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("book_id", String.valueOf(bookId));
        payload.put("book_name", bookName);
        payload.put("added_count", addedCount);
        payload.put("total_book_words", totalBookWords);
        payload.put("unmatched_words", unmatched);
        payload.put("artifact_id", artifact.id());
        payload.put("target_route", route);
        return ToolExecutionResult.ok(
                "已向《" + bookName + "》写入 " + addedCount + " 个生词",
                toTruncatedJson(payload),
                List.of(),
                artifact
        );
    }

    private ToolExecutionResult execSaveLearnerMemory(
            AuthenticatedUser user,
            Long runId,
            Map<String, Object> args
    ) {
        String category = strOrNull(args.get("category"));
        String content = strOrNull(args.get("content"));
        if (category == null || content == null) {
            return ToolExecutionResult.fail("保存长期记忆需要提供 category 与 content");
        }
        AgentDtos.MemoryResponse saved = memoryService.upsertMemory(
                user,
                new AgentDtos.UpsertMemoryRequest(
                        category,
                        strOrNull(args.get("subject_tag")),
                        strOrNull(args.get("memory_key")),
                        content,
                        args.get("confidence") instanceof Number n ? n.doubleValue() : 0.88,
                        true
                ),
                runId
        );
        return ToolExecutionResult.ok(
                "已保存学习者长期记忆（" + saved.category() + "）",
                toTruncatedJson(saved),
                List.of(),
                null
        );
    }

    // ==================== 辅助工具方法 ====================

    private Map<String, Object> buildMindmapDocument(String rootTopic, Object rawBranches) {
        List<Map<String, Object>> children = new ArrayList<>();
        if (rawBranches instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> branchNode = convertBranchObject(item, 0);
                if (branchNode != null) {
                    children.add(branchNode);
                }
            }
        }
        if (children.isEmpty()) {
            children.add(mindNode("核心要点", List.of()));
        }
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("layout", "logicalStructure");
        doc.put("theme", "default");
        doc.put("root", mindNode(rootTopic, children));
        return doc;
    }

    private Map<String, Object> convertBranchObject(Object item, int depth) {
        if (item == null || depth > 4) return null;
        if (item instanceof String s) {
            String t = s.trim();
            return t.isEmpty() ? null : mindNode(t, List.of());
        }
        if (item instanceof Map<?, ?> m) {
            String topic = strOrNull(m.get("topic"));
            if (topic == null) topic = strOrNull(m.get("title"));
            if (topic == null) topic = strOrNull(m.get("text"));
            if (topic == null) return null;
            List<Map<String, Object>> kids = new ArrayList<>();
            Object rawKids = m.get("children");
            if (rawKids instanceof List<?> kList) {
                for (Object k : kList) {
                    Map<String, Object> child = convertBranchObject(k, depth + 1);
                    if (child != null) kids.add(child);
                }
            }
            return mindNode(topic, kids);
        }
        return null;
    }

    private static Map<String, Object> mindNode(String text, List<Map<String, Object>> children) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("data", Map.of("text", text));
        node.put("children", children);
        return node;
    }

    private String buildMindmapPlainSummary(String rootTopic, Object rawBranches) {
        StringBuilder sb = new StringBuilder("# ").append(rootTopic).append('\n');
        if (rawBranches instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s && !s.isBlank()) {
                    sb.append("- ").append(s.trim()).append('\n');
                } else if (item instanceof Map<?, ?> m) {
                    String t = strOrNull(m.get("topic"));
                    if (t == null) t = strOrNull(m.get("title"));
                    if (t != null) {
                        sb.append("- ").append(t).append('\n');
                    }
                }
            }
        }
        return sb.toString().trim();
    }

    private Long resolveKbId(Object rawKbId, Long defaultKbId) {
        Long id = parseOptionalId(rawKbId);
        if (id == null) id = defaultKbId;
        if (id == null) {
            throw BusinessException.badRequest(40097, "缺少目标知识库 ID（kb_id），请先调用 list_user_kbs 获取知识库列表");
        }
        return id;
    }

    private static Long parseOptionalId(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number n) {
            long val = n.longValue();
            return val > 0 ? val : null;
        }
        String s = String.valueOf(raw).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return null;
        try {
            long val = Long.parseLong(s);
            return val > 0 ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static List<String> toStringList(Object raw) {
        List<String> list = new ArrayList<>();
        if (raw instanceof List<?> items) {
            for (Object item : items) {
                if (item != null) {
                    String s = String.valueOf(item).trim();
                    if (!s.isEmpty()) list.add(s);
                }
            }
        }
        return list;
    }

    private static int clampInt(Object raw, int defaultVal, int min, int max) {
        int val = defaultVal;
        if (raw instanceof Number n) {
            val = n.intValue();
        } else if (raw != null) {
            try {
                val = Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                // use default
            }
        }
        return Math.max(min, Math.min(max, val));
    }

    private static String mapTemplateDifficultyPref(String raw) {
        if (raw == null) return "STANDARD";
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "FOUNDATION", "EASY" -> "FOUNDATION";
            case "CHALLENGE", "HARD" -> "CHALLENGE";
            case "TEMPLATE_DEFAULT" -> "TEMPLATE_DEFAULT";
            default -> "STANDARD";
        };
    }

    private static String mapQuestionDifficulty(String raw) {
        if (raw == null) return "MEDIUM";
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "EASY", "FOUNDATION" -> "EASY";
            case "HARD", "CHALLENGE" -> "HARD";
            default -> "MEDIUM";
        };
    }

    private static String strOrNull(Object raw) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private String toTruncatedJson(Object obj) {
        try {
            String json = objectMapper.writeValueAsString(obj);
            if (json.length() <= MAX_OBSERVATION_CHARS) {
                return json;
            }
            return json.substring(0, MAX_OBSERVATION_CHARS) + "...(truncated)";
        } catch (Exception ex) {
            return "{}";
        }
    }
}
