package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ChatDtos;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.entity.ChatMessage;
import com.smlos.core.entity.ChatSession;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.ChatMessageMapper;
import com.smlos.core.mapper.ChatSessionMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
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
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);
    private static final Set<String> VALID_EFFORTS = Set.of("low", "medium", "high");
    private static final String DEFAULT_SESSION_TITLE = "新对话";

    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbNodeMapper kbNodeMapper;
    private final KnowledgeBaseService knowledgeBaseService;
    private final AiProviderService aiProviderService;
    private final AiPythonClient aiPythonClient;
    private final ObjectMapper objectMapper;

    public ChatService(
            ChatSessionMapper sessionMapper,
            ChatMessageMapper messageMapper,
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbNodeMapper kbNodeMapper,
            KnowledgeBaseService knowledgeBaseService,
            AiProviderService aiProviderService,
            AiPythonClient aiPythonClient,
            ObjectMapper objectMapper
    ) {
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.knowledgeBaseService = knowledgeBaseService;
        this.aiProviderService = aiProviderService;
        this.aiPythonClient = aiPythonClient;
        this.objectMapper = objectMapper;
    }

    public List<ChatDtos.SessionResponse> listSessions(
            AuthenticatedUser currentUser,
            String keyword,
            String archivedFilter,
            Long kbId
    ) {
        LambdaQueryWrapper<ChatSession> query = new LambdaQueryWrapper<ChatSession>()
                .eq(ChatSession::getUserId, currentUser.userId())
                .orderByDesc(ChatSession::getUpdatedAt)
                .orderByDesc(ChatSession::getId);

        if ("archived".equalsIgnoreCase(archivedFilter)) {
            query.eq(ChatSession::getIsArchived, 1);
        } else if (!"all".equalsIgnoreCase(archivedFilter)) {
            query.eq(ChatSession::getIsArchived, 0);
        }
        if (kbId != null) {
            query.eq(ChatSession::getKbId, kbId);
        }

        List<ChatSession> sessions = sessionMapper.selectList(query);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().toLowerCase(Locale.ROOT);
            sessions = sessions.stream()
                    .filter(s -> (s.getTitle() != null && s.getTitle().toLowerCase(Locale.ROOT).contains(kw))
                            || (s.getModelName() != null && s.getModelName().toLowerCase(Locale.ROOT).contains(kw)))
                    .toList();
        }
        return toSessionResponses(sessions);
    }

    @Transactional
    public ChatDtos.SessionResponse createSession(
            AuthenticatedUser currentUser,
            ChatDtos.CreateSessionRequest req
    ) {
        Long kbId = parseOptionalId(req.kbId());
        Long kbNodeId = parseOptionalId(req.kbNodeId());
        Long providerId = parseOptionalId(req.providerId());

        KnowledgeBase kb = null;
        KbNode node = null;
        if (kbId != null) {
            kb = knowledgeBaseService.requireReadableKb(currentUser, kbId);
        }
        if (kbNodeId != null) {
            node = requireOwnedNode(currentUser, kbId, kbNodeId);
            if (kbId == null) {
                kbId = node.getKbId();
                kb = knowledgeBaseService.requireReadableKb(currentUser, kbId);
            }
        }

        String modelName = null;
        if (providerId != null) {
            AiProviderService.ResolvedProviderRuntime resolved =
                    aiProviderService.resolveRuntimeProvider(currentUser, "CHAT", providerId, "SESSION_CREATE");
            modelName = resolved.config().getModelName();
        }

        String title = req.title() != null && !req.title().isBlank()
                ? req.title().trim()
                : (node != null ? "章节问答 · " + truncate(node.getTitle(), 24)
                : (kb != null ? "知识库问答 · " + truncate(kb.getName(), 24) : DEFAULT_SESSION_TITLE));

        String contextType = resolveContextType(req.contextType(), kbId, kbNodeId);
        ChatSession session = new ChatSession();
        session.setUserId(currentUser.userId());
        session.setTitle(truncate(title, 200));
        session.setContextType(contextType);
        session.setKbId(kbId);
        session.setKbNodeId(kbNodeId);
        session.setProviderId(providerId);
        session.setModelName(modelName);
        session.setReasoningEffort(normalizeEffort(req.reasoningEffort()));
        session.setStrictKbMode(Boolean.TRUE.equals(req.strictKbMode()) ? 1 : 0);
        session.setIsArchived(0);
        sessionMapper.insert(session);

        ChatSession saved = sessionMapper.selectById(session.getId());
        return toSessionResponses(List.of(saved)).get(0);
    }

    @Transactional
    public ChatDtos.SessionResponse updateSession(
            AuthenticatedUser currentUser,
            Long sessionId,
            ChatDtos.UpdateSessionRequest req
    ) {
        ChatSession session = requireOwnedSession(currentUser, sessionId);
        if (req.title() != null && !req.title().isBlank()) {
            session.setTitle(truncate(req.title().trim(), 200));
        }
        if (req.archived() != null) {
            session.setIsArchived(req.archived() ? 1 : 0);
        }
        if (Boolean.TRUE.equals(req.clearKb())) {
            session.setKbId(null);
            session.setKbNodeId(null);
            session.setContextType("GENERAL");
        } else if (req.kbId() != null) {
            Long newKbId = parseOptionalId(req.kbId());
            if (newKbId != null) {
                knowledgeBaseService.requireReadableKb(currentUser, newKbId);
                session.setKbId(newKbId);
                if (session.getKbNodeId() != null) {
                    KbNode existingNode = kbNodeMapper.selectById(session.getKbNodeId());
                    if (existingNode == null || !newKbId.equals(existingNode.getKbId())) {
                        session.setKbNodeId(null);
                    }
                }
                session.setContextType(session.getKbNodeId() != null ? "KB_NODE" : "KNOWLEDGE_BASE");
            }
        }
        if (Boolean.TRUE.equals(req.clearKbNode())) {
            session.setKbNodeId(null);
            session.setContextType(session.getKbId() != null ? "KNOWLEDGE_BASE" : "GENERAL");
        } else if (req.kbNodeId() != null) {
            Long newNodeId = parseOptionalId(req.kbNodeId());
            if (newNodeId != null) {
                KbNode node = requireOwnedNode(currentUser, session.getKbId(), newNodeId);
                session.setKbId(node.getKbId());
                session.setKbNodeId(node.getId());
                session.setContextType("KB_NODE");
            }
        }
        if (Boolean.TRUE.equals(req.clearProvider())) {
            session.setProviderId(null);
            session.setModelName(null);
        } else if (req.providerId() != null) {
            Long newProviderId = parseOptionalId(req.providerId());
            if (newProviderId != null) {
                AiProviderService.ResolvedProviderRuntime resolved =
                        aiProviderService.resolveRuntimeProvider(currentUser, "CHAT", newProviderId, "SESSION_UPDATE");
                session.setProviderId(newProviderId);
                session.setModelName(resolved.config().getModelName());
            }
        }
        if (req.reasoningEffort() != null) {
            session.setReasoningEffort(normalizeEffort(req.reasoningEffort()));
        }
        if (req.strictKbMode() != null) {
            session.setStrictKbMode(req.strictKbMode() ? 1 : 0);
        }
        sessionMapper.updateById(session);
        ChatSession refreshed = sessionMapper.selectById(session.getId());
        return toSessionResponses(List.of(refreshed)).get(0);
    }

    @Transactional
    public void deleteSession(AuthenticatedUser currentUser, Long sessionId) {
        ChatSession session = requireOwnedSession(currentUser, sessionId);
        sessionMapper.deleteById(session.getId());
    }

    public List<ChatDtos.MessageResponse> listMessages(AuthenticatedUser currentUser, Long sessionId) {
        requireOwnedSession(currentUser, sessionId);
        List<ChatMessage> rows = messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessage>()
                        .eq(ChatMessage::getSessionId, sessionId)
                        .orderByAsc(ChatMessage::getCreatedAt)
                        .orderByAsc(ChatMessage::getId)
        );
        return rows.stream().map(this::toMessageResponse).toList();
    }

    /**
     * 校验权限与 AI 配额、落库用户消息后，返回零缓冲 SSE 流并代理 ai-python RAG 问答。
     */
    public SseEmitter streamMessage(
            AuthenticatedUser currentUser,
            Long sessionId,
            ChatDtos.SendMessageRequest req
    ) {
        ChatSession session = requireOwnedSession(currentUser, sessionId);

        // 1. 强校验关联知识库与节点归属权（防止跨用户越权）
        KbNode focusedNode = null;
        if (session.getKbId() != null) {
            knowledgeBaseService.requireReadableKb(currentUser, session.getKbId());
        }
        if (session.getKbNodeId() != null) {
            focusedNode = requireOwnedNode(currentUser, session.getKbId(), session.getKbNodeId());
        }

        // 2. 同步解析对话模型并强制执行平台共享 Provider Token 软限额（超限直接返回 HTTP 429/42901）
        Long effectiveProviderId = parseOptionalId(req.providerId());
        if (effectiveProviderId == null) {
            effectiveProviderId = session.getProviderId();
        }
        AiProviderService.ResolvedProviderRuntime chatRuntime = resolveChatProvider(currentUser, effectiveProviderId);
        AiProviderService.ResolvedProviderRuntime embeddingRuntime = tryResolveEmbeddingProvider(currentUser);
        AiProviderService.ResolvedProviderRuntime rerankRuntime = tryResolveRerankProvider(currentUser);

        boolean effectiveStrictMode = req.strictKbMode() != null
                ? req.strictKbMode()
                : Integer.valueOf(1).equals(session.getStrictKbMode());
        String effectiveEffort = req.reasoningEffort() != null
                ? normalizeEffort(req.reasoningEffort())
                : session.getReasoningEffort();
        int topK = req.topK() != null ? Math.max(1, Math.min(req.topK(), 12)) : 6;

        // 3. 拉取近期历史消息（在写入本轮用户消息前读取，避免重复注入）
        List<ChatMessage> recentMessages = messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessage>()
                        .eq(ChatMessage::getSessionId, sessionId)
                        .orderByDesc(ChatMessage::getCreatedAt)
                        .orderByDesc(ChatMessage::getId)
                        .last("LIMIT 10")
        );
        List<Map<String, String>> historyPayload = new ArrayList<>();
        List<ChatMessage> chrono = new ArrayList<>(recentMessages);
        Collections.reverse(chrono);
        for (ChatMessage msg : chrono) {
            if ("user".equals(msg.getRole()) || "assistant".equals(msg.getRole())) {
                historyPayload.add(Map.of("role", msg.getRole(), "content", msg.getContent()));
            }
        }

        // 4. 持久化本轮用户提问，并在首轮对话时自动润色会话标题
        String trimmedQuery = req.content().trim();
        ChatMessage userMsg = new ChatMessage();
        userMsg.setSessionId(sessionId);
        userMsg.setRole("user");
        userMsg.setContent(trimmedQuery);
        userMsg.setFallbackGeneralUsed(0);
        messageMapper.insert(userMsg);

        String updatedTitle = session.getTitle();
        if (recentMessages.isEmpty() && isAutoTitle(session.getTitle())) {
            updatedTitle = truncate(trimmedQuery.replaceAll("\\s+", " "), 32);
            session.setTitle(updatedTitle);
        }
        session.setProviderId(chatRuntime.config().getId());
        session.setModelName(chatRuntime.config().getModelName());
        session.setStrictKbMode(effectiveStrictMode ? 1 : 0);
        session.setReasoningEffort(effectiveEffort);
        session.setUpdatedAt(LocalDateTime.now());
        sessionMapper.updateById(session);

        // 5. 组装发送给 ai-python /internal/v1/rag/chat/stream 的无状态瘦负载
        Map<String, Object> pyPayload = buildPythonRagPayload(
                trimmedQuery,
                historyPayload,
                session.getKbId(),
                focusedNode,
                effectiveStrictMode,
                effectiveEffort,
                topK,
                chatRuntime,
                embeddingRuntime,
                rerankRuntime
        );

        SseEmitter emitter = new SseEmitter(300_000L);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        emitter.onTimeout(() -> {
            cancelled.set(true);
            emitter.complete();
        });
        emitter.onCompletion(() -> cancelled.set(true));
        emitter.onError(ex -> cancelled.set(true));

        final String finalTitle = updatedTitle;
        final Long userMsgId = userMsg.getId();
        final long startNanos = System.nanoTime();

        Thread.ofVirtual().name("smlos-rag-sse-" + sessionId).start(() -> {
            StringBuilder contentAcc = new StringBuilder();
            String citationsJsonRef[] = new String[]{null};
            boolean[] fallbackRef = new boolean[]{false};
            boolean[] completedNormally = new boolean[]{false};

            try {
                aiPythonClient.streamRagChat(pyPayload, (eventName, dataStr) -> {
                    if (cancelled.get()) {
                        return;
                    }
                    try {
                        JsonNode node = objectMapper.readTree(dataStr);
                        switch (eventName) {
                            case "meta" -> {
                                if (node.has("citations")) {
                                    citationsJsonRef[0] = objectMapper.writeValueAsString(node.get("citations"));
                                }
                                fallbackRef[0] = node.path("fallback_general_used").asBoolean(false);
                                Map<String, Object> out = new LinkedHashMap<>();
                                out.put("sessionId", String.valueOf(sessionId));
                                out.put("sessionTitle", finalTitle);
                                out.put("userMessageId", String.valueOf(userMsgId));
                                out.put("kbHit", node.path("kb_hit").asBoolean(false));
                                out.put("fallbackGeneralUsed", fallbackRef[0]);
                                out.put("strictRefused", node.path("strict_refused").asBoolean(false));
                                out.put("citations", parseCitations(citationsJsonRef[0]));
                                emitter.send(SseEmitter.event().name("meta").data(out));
                            }
                            case "delta" -> {
                                String deltaText = node.path("content").asText("");
                                String reasoningText = node.path("reasoning_content").asText("");
                                if (!deltaText.isEmpty()) {
                                    contentAcc.append(deltaText);
                                }
                                Map<String, Object> out = new LinkedHashMap<>();
                                out.put("content", deltaText);
                                out.put("reasoningContent", reasoningText);
                                emitter.send(SseEmitter.event().name("delta").data(out));
                            }
                            case "done" -> {
                                String finalContent = node.path("content").asText(contentAcc.toString());
                                if (node.has("citations")) {
                                    citationsJsonRef[0] = objectMapper.writeValueAsString(node.get("citations"));
                                }
                                fallbackRef[0] = node.path("fallback_general_used").asBoolean(fallbackRef[0]);
                                boolean strictRefused = node.path("strict_refused").asBoolean(false);
                                JsonNode usageNode = node.path("usage");
                                int promptTokens = usageNode.path("prompt_tokens").asInt(0);
                                int completionTokens = usageNode.path("completion_tokens").asInt(0);
                                int totalTokens = usageNode.path("total_tokens").asInt(promptTokens + completionTokens);
                                int latencyMs = node.path("latency_ms").asInt(
                                        (int) ((System.nanoTime() - startNanos) / 1_000_000L)
                                );

                                ChatDtos.TokenUsageDto usageDto = new ChatDtos.TokenUsageDto(
                                        promptTokens, completionTokens, totalTokens
                                );
                                ChatMessage assistantMsg = persistAssistantMessage(
                                        sessionId,
                                        finalContent,
                                        citationsJsonRef[0],
                                        fallbackRef[0],
                                        usageDto
                                );

                                if (!strictRefused) {
                                    aiProviderService.recordCallLog(
                                            currentUser.userId(),
                                            chatRuntime.config(),
                                            "RAG_CHAT",
                                            promptTokens,
                                            completionTokens,
                                            totalTokens,
                                            latencyMs,
                                            "SUCCESS",
                                            null
                                    );
                                }

                                Map<String, Object> out = new LinkedHashMap<>();
                                out.put("sessionId", String.valueOf(sessionId));
                                out.put("sessionTitle", finalTitle);
                                out.put("assistantMessageId", String.valueOf(assistantMsg.getId()));
                                out.put("content", finalContent);
                                out.put("kbHit", node.path("kb_hit").asBoolean(false));
                                out.put("fallbackGeneralUsed", fallbackRef[0]);
                                out.put("strictRefused", strictRefused);
                                out.put("citations", parseCitations(citationsJsonRef[0]));
                                out.put("tokenUsage", usageDto);
                                out.put("latencyMs", latencyMs);
                                emitter.send(SseEmitter.event().name("done").data(out));
                                completedNormally[0] = true;
                            }
                            case "error" -> {
                                String errMsg = node.path("message").asText("AI 问答流式生成失败");
                                int latencyMs = (int) ((System.nanoTime() - startNanos) / 1_000_000L);
                                aiProviderService.recordCallLog(
                                        currentUser.userId(),
                                        chatRuntime.config(),
                                        "RAG_CHAT",
                                        0, 0, 0,
                                        latencyMs,
                                        "FAILED",
                                        errMsg
                                );
                                emitter.send(SseEmitter.event().name("error").data(Map.of("message", errMsg)));
                                completedNormally[0] = true;
                            }
                            default -> {
                                // ignore unknown events
                            }
                        }
                    } catch (IOException ioEx) {
                        cancelled.set(true);
                    } catch (Exception parseEx) {
                        log.warn("Failed handling RAG SSE event {}: {}", eventName, parseEx.getMessage());
                    }
                }, cancelled::get);

                // 如果用户中途点“停止生成”且已有部分输出，也保留已生成内容落库
                if (!completedNormally[0] && !contentAcc.isEmpty()) {
                    persistAssistantMessage(
                            sessionId,
                            contentAcc + "\n\n*(已由用户停止生成)*",
                            citationsJsonRef[0],
                            fallbackRef[0],
                            null
                    );
                }
                emitter.complete();
            } catch (Exception ex) {
                log.warn("RAG SSE stream interrupted for sessionId={}: {}", sessionId, ex.getMessage());
                int latencyMs = (int) ((System.nanoTime() - startNanos) / 1_000_000L);
                aiProviderService.recordCallLog(
                        currentUser.userId(),
                        chatRuntime.config(),
                        "RAG_CHAT",
                        0, 0, 0,
                        latencyMs,
                        "FAILED",
                        ex.getMessage()
                );
                if (!cancelled.get()) {
                    try {
                        emitter.send(SseEmitter.event().name("error").data(
                                Map.of("message", "AI 问答服务调用失败：" + ex.getMessage())
                        ));
                    } catch (Exception ignored) {
                        // client already disconnected
                    }
                    emitter.complete();
                }
            }
        });

        return emitter;
    }

    private AiProviderService.ResolvedProviderRuntime resolveChatProvider(
            AuthenticatedUser currentUser,
            Long preferredProviderId
    ) {
        if (preferredProviderId != null) {
            return aiProviderService.resolveRuntimeProvider(currentUser, "CHAT", preferredProviderId, "RAG_CHAT");
        }
        try {
            return aiProviderService.resolveRuntimeProvider(currentUser, "CHAT", null, "RAG_CHAT");
        } catch (BusinessException ex) {
            if (ex.getCode() == 40410) {
                return aiProviderService.resolveRuntimeProvider(currentUser, "REASONING", null, "RAG_CHAT");
            }
            throw ex;
        }
    }

    private AiProviderService.ResolvedProviderRuntime tryResolveEmbeddingProvider(AuthenticatedUser currentUser) {
        try {
            return aiProviderService.resolveRuntimeProvider(currentUser, "EMBEDDING", null, "RAG_EMBED");
        } catch (Exception ignored) {
            return null;
        }
    }

    private AiProviderService.ResolvedProviderRuntime tryResolveRerankProvider(AuthenticatedUser currentUser) {
        try {
            return aiProviderService.resolveRuntimeProvider(currentUser, "RERANKER", null, "RAG_RERANK");
        } catch (Exception ignored) {
            return null;
        }
    }

    private Map<String, Object> buildPythonRagPayload(
            String query,
            List<Map<String, String>> history,
            Long kbId,
            KbNode focusedNode,
            boolean strictKbMode,
            String reasoningEffort,
            int topK,
            AiProviderService.ResolvedProviderRuntime chatRuntime,
            AiProviderService.ResolvedProviderRuntime embeddingRuntime,
            AiProviderService.ResolvedProviderRuntime rerankRuntime
    ) {
        AiProviderConfig chatCfg = chatRuntime.config();
        Map<String, Object> chatProviderMap = new LinkedHashMap<>();
        chatProviderMap.put("litellm_model", chatRuntime.litellmModel());
        chatProviderMap.put("api_base", chatCfg.getBaseUrl());
        chatProviderMap.put("api_key", chatRuntime.decryptedApiKey());
        chatProviderMap.put("supports_reasoning_effort", Integer.valueOf(1).equals(chatCfg.getSupportsReasoningEffort()));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("query", query);
        payload.put("history", history);
        if (kbId != null) {
            payload.put("kb_id", String.valueOf(kbId));
        }
        if (focusedNode != null) {
            Map<String, Object> nodeCtx = new LinkedHashMap<>();
            nodeCtx.put("node_id", String.valueOf(focusedNode.getId()));
            nodeCtx.put("title", focusedNode.getTitle() != null ? focusedNode.getTitle() : "");
            nodeCtx.put("summary", focusedNode.getSummary() != null ? focusedNode.getSummary() : "");
            nodeCtx.put("content_markdown", focusedNode.getContentMarkdown() != null ? focusedNode.getContentMarkdown() : "");
            List<Map<String, Object>> anchors = new ArrayList<>();
            for (KnowledgeBaseDtos.SourceAnchorDto a : knowledgeBaseService.parseSourceAnchors(focusedNode.getSourceAnchorsJson())) {
                Map<String, Object> am = new LinkedHashMap<>();
                am.put("file_id", a.fileId());
                am.put("filename", a.filename());
                am.put("page_no", a.pageNo());
                am.put("location_label", a.locationLabel());
                anchors.add(am);
            }
            nodeCtx.put("source_anchors", anchors);
            payload.put("kb_node_context", nodeCtx);
        }
        payload.put("strict_kb_mode", strictKbMode);
        if (reasoningEffort != null && !reasoningEffort.isBlank()) {
            payload.put("reasoning_effort", reasoningEffort);
        }
        payload.put("top_k", topK);
        payload.put("chat_provider", chatProviderMap);

        if (embeddingRuntime != null) {
            Map<String, Object> embMap = new LinkedHashMap<>();
            embMap.put("litellm_model", embeddingRuntime.litellmModel());
            embMap.put("api_base", embeddingRuntime.config().getBaseUrl());
            embMap.put("api_key", embeddingRuntime.decryptedApiKey());
            payload.put("embedding_provider", embMap);
        }
        if (rerankRuntime != null) {
            Map<String, Object> rerankMap = new LinkedHashMap<>();
            rerankMap.put("litellm_model", rerankRuntime.litellmModel());
            rerankMap.put("api_base", rerankRuntime.config().getBaseUrl());
            rerankMap.put("api_key", rerankRuntime.decryptedApiKey());
            payload.put("rerank_provider", rerankMap);
        }
        return payload;
    }

    private ChatMessage persistAssistantMessage(
            Long sessionId,
            String content,
            String citationsJson,
            boolean fallbackGeneralUsed,
            ChatDtos.TokenUsageDto usageDto
    ) {
        ChatMessage assistantMsg = new ChatMessage();
        assistantMsg.setSessionId(sessionId);
        assistantMsg.setRole("assistant");
        assistantMsg.setContent(content != null ? content : "");
        assistantMsg.setCitationsJson(citationsJson);
        assistantMsg.setFallbackGeneralUsed(fallbackGeneralUsed ? 1 : 0);
        if (usageDto != null) {
            try {
                assistantMsg.setTokenUsageJson(objectMapper.writeValueAsString(usageDto));
            } catch (Exception ignored) {
                // ignore
            }
        }
        messageMapper.insert(assistantMsg);

        ChatSession sess = sessionMapper.selectById(sessionId);
        if (sess != null) {
            sess.setUpdatedAt(LocalDateTime.now());
            sessionMapper.updateById(sess);
        }
        return assistantMsg;
    }

    private ChatSession requireOwnedSession(AuthenticatedUser currentUser, Long sessionId) {
        ChatSession session = sessionMapper.selectById(sessionId);
        if (session == null) {
            throw BusinessException.notFound(40430, "对话会话不存在");
        }
        if (!currentUser.userId().equals(session.getUserId())) {
            throw BusinessException.forbidden(40330, "无权访问或操作他人的对话会话");
        }
        return session;
    }

    private KbNode requireOwnedNode(AuthenticatedUser currentUser, Long expectedKbId, Long nodeId) {
        KbNode node = kbNodeMapper.selectById(nodeId);
        if (node == null) {
            throw BusinessException.notFound(40422, "关联的知识节点不存在");
        }
        if (expectedKbId != null && !expectedKbId.equals(node.getKbId())) {
            throw BusinessException.badRequest(40060, "所选知识节点不属于当前知识库");
        }
        knowledgeBaseService.requireReadableKb(currentUser, node.getKbId());
        return node;
    }

    private List<ChatDtos.SessionResponse> toSessionResponses(List<ChatSession> sessions) {
        if (sessions.isEmpty()) {
            return List.of();
        }
        Set<Long> kbIds = new HashSet<>();
        Set<Long> nodeIds = new HashSet<>();
        for (ChatSession s : sessions) {
            if (s.getKbId() != null) kbIds.add(s.getKbId());
            if (s.getKbNodeId() != null) nodeIds.add(s.getKbNodeId());
        }

        Map<Long, String> kbNames = new HashMap<>();
        if (!kbIds.isEmpty()) {
            for (KnowledgeBase kb : knowledgeBaseMapper.selectBatchIds(kbIds)) {
                kbNames.put(kb.getId(), kb.getName());
            }
        }
        Map<Long, String> nodeTitles = new HashMap<>();
        if (!nodeIds.isEmpty()) {
            for (KbNode node : kbNodeMapper.selectBatchIds(nodeIds)) {
                nodeTitles.put(node.getId(), node.getTitle());
            }
        }

        List<ChatDtos.SessionResponse> result = new ArrayList<>(sessions.size());
        for (ChatSession s : sessions) {
            Long count = messageMapper.selectCount(
                    new LambdaQueryWrapper<ChatMessage>().eq(ChatMessage::getSessionId, s.getId())
            );
            result.add(new ChatDtos.SessionResponse(
                    String.valueOf(s.getId()),
                    String.valueOf(s.getUserId()),
                    s.getTitle(),
                    s.getContextType(),
                    s.getKbId() != null ? String.valueOf(s.getKbId()) : null,
                    s.getKbId() != null ? kbNames.get(s.getKbId()) : null,
                    s.getKbNodeId() != null ? String.valueOf(s.getKbNodeId()) : null,
                    s.getKbNodeId() != null ? nodeTitles.get(s.getKbNodeId()) : null,
                    s.getProviderId() != null ? String.valueOf(s.getProviderId()) : null,
                    s.getModelName(),
                    s.getReasoningEffort(),
                    Integer.valueOf(1).equals(s.getStrictKbMode()),
                    Integer.valueOf(1).equals(s.getIsArchived()),
                    count != null ? count : 0L,
                    s.getCreatedAt(),
                    s.getUpdatedAt()
            ));
        }
        return result;
    }

    private ChatDtos.MessageResponse toMessageResponse(ChatMessage msg) {
        return new ChatDtos.MessageResponse(
                String.valueOf(msg.getId()),
                String.valueOf(msg.getSessionId()),
                msg.getRole(),
                msg.getContent(),
                parseCitations(msg.getCitationsJson()),
                Integer.valueOf(1).equals(msg.getFallbackGeneralUsed()),
                parseTokenUsage(msg.getTokenUsageJson()),
                msg.getCreatedAt()
        );
    }

    private List<ChatDtos.CitationDto> parseCitations(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode arr = objectMapper.readTree(json);
            if (!arr.isArray()) {
                return List.of();
            }
            List<ChatDtos.CitationDto> list = new ArrayList<>();
            int idx = 1;
            for (JsonNode n : arr) {
                list.add(new ChatDtos.CitationDto(
                        n.path("index").asInt(idx),
                        n.path("file_id").asText(n.path("fileId").asText("")),
                        n.path("filename").asText("未知文档"),
                        n.has("page_no") && !n.get("page_no").isNull()
                                ? n.get("page_no").asInt()
                                : (n.has("pageNo") && !n.get("pageNo").isNull() ? n.get("pageNo").asInt() : null),
                        n.path("location_label").asText(n.path("locationLabel").asText("")),
                        n.path("section_title").asText(n.path("sectionTitle").asText("")),
                        n.path("score").asDouble(0.0),
                        n.path("snippet").asText("")
                ));
                idx++;
            }
            return list;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private ChatDtos.TokenUsageDto parseTokenUsage(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ignored) {
            return null;
        }
    }

    private Long parseOptionalId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            throw BusinessException.badRequest(40061, "无效的 ID 参数：" + raw);
        }
    }

    private String normalizeEffort(String effort) {
        if (effort == null || effort.isBlank()) {
            return null;
        }
        String lower = effort.trim().toLowerCase(Locale.ROOT);
        if (!VALID_EFFORTS.contains(lower)) {
            throw BusinessException.badRequest(40062, "不支持的思考级别，仅允许 low / medium / high");
        }
        return lower;
    }

    private String resolveContextType(String requested, Long kbId, Long kbNodeId) {
        if (kbNodeId != null) {
            return "KB_NODE";
        }
        if (kbId != null) {
            return "KNOWLEDGE_BASE";
        }
        if (requested != null && !requested.isBlank()) {
            return requested.trim().toUpperCase(Locale.ROOT);
        }
        return "GENERAL";
    }

    private boolean isAutoTitle(String title) {
        if (title == null || title.isBlank()) {
            return true;
        }
        return DEFAULT_SESSION_TITLE.equals(title)
                || title.startsWith("知识库问答 · ")
                || title.startsWith("章节问答 · ");
    }

    private String truncate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }
}
