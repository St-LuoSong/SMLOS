package com.smlos.core.service.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.AgentDtos;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.entity.AgentApprovalTicket;
import com.smlos.core.entity.AgentArtifact;
import com.smlos.core.entity.AgentRun;
import com.smlos.core.entity.AgentStep;
import com.smlos.core.entity.ChatMessage;
import com.smlos.core.entity.ChatSession;
import com.smlos.core.mapper.AgentApprovalTicketMapper;
import com.smlos.core.mapper.AgentArtifactMapper;
import com.smlos.core.mapper.AgentRunMapper;
import com.smlos.core.mapper.AgentStepMapper;
import com.smlos.core.mapper.ChatMessageMapper;
import com.smlos.core.mapper.ChatSessionMapper;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.service.AiProviderService;
import com.smlos.core.service.AiPythonClient;
import com.smlos.core.service.KnowledgeBaseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * V3 端云协同 AI Agent 控制面核心服务（TASK-028 / REQ-013 / REQ-014 / ADR-021）。
 * 严格遵循 ADR-010 Single Writer：由 Java 托管 AgentRun/Step/Approval/Artifact/Memory 持久化、
 * RBAC 与防考试泄密校验、Step 边界暂停（PAUSED）、3 档审批挂起恢复（WAITING_APPROVAL）、
 * 端侧/MCP 工具挂起回传（WAITING_CLIENT_TOOL）及失败稳定点断点恢复（RETRY_FAILED）。
 */
@Service
public class AgentRunService {

    private static final Logger log = LoggerFactory.getLogger(AgentRunService.class);

    public static final String STATUS_PLANNING = "PLANNING";
    public static final String STATUS_EXECUTING_TOOL = "EXECUTING_TOOL";
    public static final String STATUS_PAUSED = "PAUSED";
    public static final String STATUS_WAITING_APPROVAL = "WAITING_APPROVAL";
    public static final String STATUS_WAITING_CLIENT_TOOL = "WAITING_CLIENT_TOOL";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELLED = "CANCELLED";

    public static final String SCOPE_ONCE = "ONCE";
    public static final String SCOPE_TASK = "TASK_SCOPE";
    public static final String SCOPE_ALWAYS_ASK = "ALWAYS_ASK";

    private static final Set<String> TERMINAL_STATUSES = Set.of(STATUS_COMPLETED, STATUS_CANCELLED);
    private static final int DEFAULT_MAX_STEPS = 8;

    private final AgentRunMapper runMapper;
    private final AgentStepMapper stepMapper;
    private final AgentApprovalTicketMapper ticketMapper;
    private final AgentArtifactMapper artifactMapper;
    private final AgentArtifactService artifactService;
    private final AgentMemoryService memoryService;
    private final AgentToolRegistry toolRegistry;
    private final AgentToolExecutor toolExecutor;
    private final ChatSessionMapper chatSessionMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final KnowledgeBaseService knowledgeBaseService;
    private final AiProviderService aiProviderService;
    private final AiPythonClient aiPythonClient;
    private final ObjectMapper objectMapper;

    private final ConcurrentHashMap<Long, AtomicBoolean> activeCancelFlags = new ConcurrentHashMap<>();

    public AgentRunService(
            AgentRunMapper runMapper,
            AgentStepMapper stepMapper,
            AgentApprovalTicketMapper ticketMapper,
            AgentArtifactMapper artifactMapper,
            AgentArtifactService artifactService,
            AgentMemoryService memoryService,
            AgentToolRegistry toolRegistry,
            AgentToolExecutor toolExecutor,
            ChatSessionMapper chatSessionMapper,
            ChatMessageMapper chatMessageMapper,
            KnowledgeBaseService knowledgeBaseService,
            AiProviderService aiProviderService,
            AiPythonClient aiPythonClient,
            ObjectMapper objectMapper
    ) {
        this.runMapper = runMapper;
        this.stepMapper = stepMapper;
        this.ticketMapper = ticketMapper;
        this.artifactMapper = artifactMapper;
        this.artifactService = artifactService;
        this.memoryService = memoryService;
        this.toolRegistry = toolRegistry;
        this.toolExecutor = toolExecutor;
        this.chatSessionMapper = chatSessionMapper;
        this.chatMessageMapper = chatMessageMapper;
        this.knowledgeBaseService = knowledgeBaseService;
        this.aiProviderService = aiProviderService;
        this.aiPythonClient = aiPythonClient;
        this.objectMapper = objectMapper;
    }

    // ==================== 查询接口 ====================

    public List<AgentDtos.RunSummaryResponse> listRuns(
            AuthenticatedUser currentUser,
            Long sessionId,
            String statusFilter,
            int limit
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 50));
        LambdaQueryWrapper<AgentRun> query = new LambdaQueryWrapper<AgentRun>()
                .eq(AgentRun::getUserId, currentUser.userId())
                .orderByDesc(AgentRun::getUpdatedAt)
                .orderByDesc(AgentRun::getId)
                .last("LIMIT " + safeLimit);
        if (sessionId != null) {
            query.eq(AgentRun::getSessionId, sessionId);
        }
        if (statusFilter != null && !statusFilter.isBlank() && !"ALL".equalsIgnoreCase(statusFilter.trim())) {
            query.eq(AgentRun::getStatus, statusFilter.trim().toUpperCase(Locale.ROOT));
        }
        List<AgentRun> runs = runMapper.selectList(query);
        if (runs.isEmpty()) {
            return List.of();
        }
        List<Long> runIds = runs.stream().map(AgentRun::getId).toList();
        Map<Long, Integer> artifactCounts = new HashMap<>();
        for (AgentArtifact a : artifactMapper.selectList(
                new LambdaQueryWrapper<AgentArtifact>().in(AgentArtifact::getRunId, runIds))) {
            artifactCounts.merge(a.getRunId(), 1, Integer::sum);
        }
        Set<Long> pendingApprovalRunIds = new LinkedHashSet<>();
        for (AgentApprovalTicket t : ticketMapper.selectList(
                new LambdaQueryWrapper<AgentApprovalTicket>()
                        .in(AgentApprovalTicket::getRunId, runIds)
                        .eq(AgentApprovalTicket::getDecision, "PENDING"))) {
            pendingApprovalRunIds.add(t.getRunId());
        }
        return runs.stream().map(r -> new AgentDtos.RunSummaryResponse(
                String.valueOf(r.getId()),
                r.getSessionId() != null ? String.valueOf(r.getSessionId()) : null,
                r.getKbId() != null ? String.valueOf(r.getKbId()) : null,
                r.getMode(),
                r.getTitle(),
                r.getGoalText(),
                r.getStatus(),
                Integer.valueOf(1).equals(r.getPauseRequested()),
                r.getModelName(),
                r.getProtocolMode(),
                intOrZero(r.getStepCount()),
                intOrDefault(r.getMaxSteps(), DEFAULT_MAX_STEPS),
                intOrZero(r.getTotalPromptTokens()),
                intOrZero(r.getTotalCompletionTokens()),
                intOrZero(r.getTokensSavedByCompaction()),
                r.getEstimatedCostUsd() != null ? r.getEstimatedCostUsd().doubleValue() : 0.0,
                r.getTotalLatencyMs() != null ? r.getTotalLatencyMs() : 0L,
                artifactCounts.getOrDefault(r.getId(), 0),
                pendingApprovalRunIds.contains(r.getId()),
                r.getCreatedAt(),
                r.getUpdatedAt()
        )).toList();
    }

    public AgentDtos.RunDetailResponse getRunDetail(AuthenticatedUser currentUser, Long runId) {
        AgentRun run = requireOwnedRun(currentUser, runId);
        return buildRunDetail(run);
    }

    // ==================== 创建并流式运行 ====================

    public SseEmitter createAndStreamRun(AuthenticatedUser currentUser, AgentDtos.CreateRunRequest req) {
        PreparedRun prepared = prepareNewRun(currentUser, req);
        return startStreamLoop(currentUser, prepared.run(), prepared.chatRuntime(), req.screenshotBase64(), null);
    }

    public SseEmitter rerunAndStream(AuthenticatedUser currentUser, Long sourceRunId) {
        AgentRun source = requireOwnedRun(currentUser, sourceRunId);
        List<AgentDtos.ClientToolSchemaDto> clientTools = parseClientTools(source.getClientToolsJson());
        AgentDtos.CreateRunRequest cloneReq = new AgentDtos.CreateRunRequest(
                source.getSessionId() != null ? String.valueOf(source.getSessionId()) : null,
                source.getKbId() != null ? String.valueOf(source.getKbId()) : null,
                source.getProviderId() != null ? String.valueOf(source.getProviderId()) : null,
                source.getMode(),
                source.getGoalText(),
                source.getMaxSteps(),
                clientTools,
                null
        );
        return createAndStreamRun(currentUser, cloneReq);
    }

    record PreparedRun(AgentRun run, AiProviderService.ResolvedProviderRuntime chatRuntime) {}

    @Transactional
    protected PreparedRun prepareNewRun(AuthenticatedUser currentUser, AgentDtos.CreateRunRequest req) {
        Long kbId = parseOptionalId(req.kbId());
        if (kbId != null) {
            knowledgeBaseService.requireReadableKb(currentUser, kbId);
        }

        String mode = normalizeMode(req.mode());
        String goalText = req.goalText().trim();
        Long providerId = parseOptionalId(req.providerId());
        AiProviderService.ResolvedProviderRuntime chatRuntime = resolveChatProvider(currentUser, providerId);

        Long sessionId = parseOptionalId(req.sessionId());
        ChatSession session = null;
        if (sessionId != null) {
            session = requireOwnedSession(currentUser, sessionId);
            if (kbId == null && session.getKbId() != null) {
                kbId = session.getKbId();
                knowledgeBaseService.requireReadableKb(currentUser, kbId);
            }
        } else if ("AGENT".equals(mode)) {
            session = new ChatSession();
            session.setUserId(currentUser.userId());
            session.setKbId(kbId);
            session.setContextType(kbId != null ? "KB" : "GENERAL");
            session.setTitle(truncate(goalText.replaceAll("\\s+", " "), 32));
            session.setProviderId(chatRuntime.config().getId());
            session.setModelName(chatRuntime.config().getModelName());
            session.setStrictKbMode(0);
            session.setIsArchived(0);
            session.setDeleted(0);
            LocalDateTime now = LocalDateTime.now();
            session.setCreatedAt(now);
            session.setUpdatedAt(now);
            chatSessionMapper.insert(session);
            sessionId = session.getId();
        }

        if (session != null) {
            ChatMessage userMsg = new ChatMessage();
            userMsg.setSessionId(session.getId());
            userMsg.setRole("user");
            userMsg.setContent(goalText);
            userMsg.setFallbackGeneralUsed(0);
            chatMessageMapper.insert(userMsg);
            session.setUpdatedAt(LocalDateTime.now());
            sessionMapperUpdateQuietly(session);
        }

        // 构建初始 Checkpoint（附带近期会话历史，支持多轮 Agent 上下文衔接）
        List<Map<String, Object>> initMessages = new ArrayList<>();
        if (sessionId != null) {
            List<ChatMessage> prev = chatMessageMapper.selectList(
                    new LambdaQueryWrapper<ChatMessage>()
                            .eq(ChatMessage::getSessionId, sessionId)
                            .orderByDesc(ChatMessage::getCreatedAt)
                            .orderByDesc(ChatMessage::getId)
                            .last("LIMIT 8")
            );
            List<ChatMessage> chrono = new ArrayList<>(prev);
            Collections.reverse(chrono);
            for (int i = 0; i < Math.max(0, chrono.size() - 1); i++) {
                ChatMessage m = chrono.get(i);
                if ("user".equals(m.getRole()) || "assistant".equals(m.getRole())) {
                    Map<String, Object> msgMap = new LinkedHashMap<>();
                    msgMap.put("role", m.getRole());
                    msgMap.put("content", truncate(m.getContent(), 1200));
                    initMessages.add(msgMap);
                }
            }
        }
        Map<String, Object> goalMsg = new LinkedHashMap<>();
        goalMsg.put("role", "user");
        goalMsg.put("content", goalText);
        initMessages.add(goalMsg);

        Map<String, Object> initCheckpoint = new LinkedHashMap<>();
        initCheckpoint.put("messages", initMessages);
        initCheckpoint.put("citations", List.of());
        initCheckpoint.put("tool_call_hashes", List.of());
        Map<String, Object> sanitizedSkill = sanitizeActiveSkill(req.activeSkill());
        if (sanitizedSkill != null) {
            initCheckpoint.put("active_skill", sanitizedSkill);
        }
        String checkpointJson = writeJson(initCheckpoint);

        LocalDateTime now = LocalDateTime.now();
        AgentRun run = new AgentRun();
        run.setSessionId(sessionId);
        run.setUserId(currentUser.userId());
        run.setKbId(kbId);
        run.setProviderId(chatRuntime.config().getId());
        run.setModelName(chatRuntime.config().getModelName());
        run.setMode(mode);
        run.setTitle(truncate(goalText.replaceAll("\\s+", " "), 40));
        run.setGoalText(goalText);
        run.setStatus(STATUS_PLANNING);
        run.setPauseRequested(0);
        run.setCheckpointJson(checkpointJson);
        run.setLastStableCheckpointJson(checkpointJson);
        run.setLastStableStepNo(0);
        run.setTrustedToolsJson("[]");
        run.setAlwaysAskToolsJson("[]");
        run.setClientToolsJson(writeJson(req.clientTools() != null ? req.clientTools() : List.of()));
        run.setStepCount(0);
        run.setMaxSteps(req.maxSteps() != null ? Math.max(1, Math.min(req.maxSteps(), 12)) : DEFAULT_MAX_STEPS);
        run.setCompactionCount(0);
        run.setTokensSavedByCompaction(0);
        run.setTotalPromptTokens(0);
        run.setTotalCompletionTokens(0);
        run.setEstimatedCostUsd(BigDecimal.ZERO.setScale(6, RoundingMode.HALF_UP));
        run.setTotalLatencyMs(0L);
        run.setVersion(1);
        run.setDeleted(0);
        run.setCreatedAt(now);
        run.setUpdatedAt(now);
        runMapper.insert(run);
        return new PreparedRun(run, chatRuntime);
    }

    // ==================== 暂停 / 终止 / 恢复状态机 ====================

    @Transactional
    public AgentDtos.RunDetailResponse pauseRun(AuthenticatedUser currentUser, Long runId) {
        AgentRun run = requireOwnedRun(currentUser, runId);
        if (TERMINAL_STATUSES.contains(run.getStatus()) || STATUS_FAILED.equals(run.getStatus())) {
            throw BusinessException.badRequest(40098, "当前任务状态为 " + run.getStatus() + "，不支持暂停");
        }
        if (STATUS_PAUSED.equals(run.getStatus())
                || STATUS_WAITING_APPROVAL.equals(run.getStatus())
                || STATUS_WAITING_CLIENT_TOOL.equals(run.getStatus())) {
            return buildRunDetail(run);
        }
        run.setPauseRequested(1);
        run.setUpdatedAt(LocalDateTime.now());
        runMapper.updateById(run);
        return buildRunDetail(run);
    }

    @Transactional
    public AgentDtos.RunDetailResponse cancelRun(AuthenticatedUser currentUser, Long runId) {
        AgentRun run = requireOwnedRun(currentUser, runId);
        if (STATUS_COMPLETED.equals(run.getStatus())) {
            throw BusinessException.badRequest(40098, "任务已完成，无法终止");
        }
        AtomicBoolean flag = activeCancelFlags.get(runId);
        if (flag != null) {
            flag.set(true);
        }
        expirePendingTickets(runId);
        run.setStatus(STATUS_CANCELLED);
        run.setPauseRequested(0);
        run.setPendingClientToolJson(null);
        run.setUpdatedAt(LocalDateTime.now());
        runMapper.updateById(run);
        return buildRunDetail(run);
    }

    /**
     * 统一恢复入口：支持 3 档人工审批（APPROVE / EDIT_AND_APPROVE / REJECT）、
     * 暂停继续（CONTINUE_PAUSED）、失败节点断点恢复（RETRY_FAILED）与端侧/MCP 工具回传（SUBMIT_CLIENT_TOOL）。
     */
    public SseEmitter resumeAndStreamRun(
            AuthenticatedUser currentUser,
            Long runId,
            AgentDtos.ResumeRunRequest req
    ) {
        PreparedResume prepared = prepareResume(currentUser, runId, req);
        return startStreamLoop(currentUser, prepared.run(), prepared.chatRuntime(), null, prepared.pendingApprovedTool());
    }

    record PendingApprovedExecution(
            AgentApprovalTicket ticket,
            AgentStep step,
            Map<String, Object> effectiveArgs
    ) {}

    record PreparedResume(
            AgentRun run,
            AiProviderService.ResolvedProviderRuntime chatRuntime,
            PendingApprovedExecution pendingApprovedTool
    ) {}

    @Transactional
    protected PreparedResume prepareResume(
            AuthenticatedUser currentUser,
            Long runId,
            AgentDtos.ResumeRunRequest req
    ) {
        AgentRun run = requireOwnedRun(currentUser, runId);
        String action = req.action().trim().toUpperCase(Locale.ROOT);
        AiProviderService.ResolvedProviderRuntime chatRuntime = resolveChatProvider(currentUser, run.getProviderId());
        LocalDateTime now = LocalDateTime.now();

        return switch (action) {
            case "APPROVE", "EDIT_AND_APPROVE" -> {
                if (!STATUS_WAITING_APPROVAL.equals(run.getStatus())) {
                    throw BusinessException.badRequest(40098, "当前任务未处于等待审批状态（当前：" + run.getStatus() + "）");
                }
                AgentApprovalTicket ticket = resolvePendingTicket(currentUser, runId, req.ticketId());
                String scope = normalizePermissionScope(req.permissionScope());
                Map<String, Object> effectiveArgs = "EDIT_AND_APPROVE".equals(action) && req.editedArgs() != null
                        ? req.editedArgs()
                        : parseJsonMap(ticket.getProposedArgsJson());

                ticket.setPermissionScope(scope);
                ticket.setDecision("EDIT_AND_APPROVE".equals(action) ? "EDITED_APPROVED" : "APPROVED");
                if ("EDIT_AND_APPROVE".equals(action) && req.editedArgs() != null) {
                    ticket.setEditedArgsJson(writeJson(req.editedArgs()));
                }
                ticket.setDecisionComment(req.comment());
                ticket.setDecidedAt(now);
                ticket.setUpdatedAt(now);
                ticketMapper.updateById(ticket);

                applyPermissionScopeToRun(run, ticket.getToolName(), scope);
                run.setStatus(STATUS_EXECUTING_TOOL);
                run.setPauseRequested(0);
                run.setUpdatedAt(now);
                runMapper.updateById(run);

                AgentStep step = stepMapper.selectById(ticket.getStepId());
                yield new PreparedResume(run, chatRuntime, new PendingApprovedExecution(ticket, step, effectiveArgs));
            }
            case "REJECT" -> {
                if (!STATUS_WAITING_APPROVAL.equals(run.getStatus())) {
                    throw BusinessException.badRequest(40098, "当前任务未处于等待审批状态");
                }
                AgentApprovalTicket ticket = resolvePendingTicket(currentUser, runId, req.ticketId());
                String scope = normalizePermissionScope(req.permissionScope());
                ticket.setPermissionScope(scope);
                ticket.setDecision("REJECTED");
                ticket.setDecisionComment(req.comment());
                ticket.setDecidedAt(now);
                ticket.setUpdatedAt(now);
                ticketMapper.updateById(ticket);

                if (SCOPE_ALWAYS_ASK.equals(scope)) {
                    applyPermissionScopeToRun(run, ticket.getToolName(), SCOPE_ALWAYS_ASK);
                }

                AgentStep step = stepMapper.selectById(ticket.getStepId());
                if (step != null) {
                    step.setStatus("REJECTED");
                    step.setOutputSummary("用户已跳过/拒绝执行该写操作"
                            + (req.comment() != null && !req.comment().isBlank() ? "：" + req.comment().trim() : ""));
                    step.setUpdatedAt(now);
                    stepMapper.updateById(step);
                }

                String rejectObservation = "{\"status\":\"REJECTED_BY_USER\",\"tool\":\"" + ticket.getToolName()
                        + "\",\"note\":\"用户已拒绝或跳过执行该写入操作，请尊重用户决定，不要重复提交同一请求，基于现有检索结果调整方案或直接总结回复。\"}";
                String updatedCheckpoint = appendToolMessageToCheckpoint(
                        run.getCheckpointJson(), ticket.getToolCallId(), ticket.getToolName(), rejectObservation, List.of()
                );
                run.setCheckpointJson(updatedCheckpoint);
                run.setLastStableCheckpointJson(updatedCheckpoint);
                run.setLastStableStepNo(intOrZero(run.getStepCount()));
                run.setStatus(STATUS_EXECUTING_TOOL);
                run.setPauseRequested(0);
                run.setUpdatedAt(now);
                runMapper.updateById(run);
                yield new PreparedResume(run, chatRuntime, null);
            }
            case "CONTINUE_PAUSED" -> {
                if (!STATUS_PAUSED.equals(run.getStatus())) {
                    throw BusinessException.badRequest(40098, "当前任务未处于暂停状态");
                }
                run.setStatus(STATUS_EXECUTING_TOOL);
                run.setPauseRequested(0);
                run.setUpdatedAt(now);
                runMapper.updateById(run);
                yield new PreparedResume(run, chatRuntime, null);
            }
            case "RETRY_FAILED" -> {
                if (!STATUS_FAILED.equals(run.getStatus())) {
                    throw BusinessException.badRequest(40098, "仅失败状态的任务支持从失败节点恢复");
                }
                String stable = run.getLastStableCheckpointJson();
                if (stable == null || stable.isBlank()) {
                    throw BusinessException.badRequest(40098, "该任务缺少可恢复的稳定 Checkpoint，请使用重新执行");
                }
                run.setCheckpointJson(stable);
                run.setStepCount(intOrZero(run.getLastStableStepNo()));
                run.setErrorMessage(null);
                run.setStatus(STATUS_EXECUTING_TOOL);
                run.setPauseRequested(0);
                run.setUpdatedAt(now);
                runMapper.updateById(run);
                yield new PreparedResume(run, chatRuntime, null);
            }
            case "SUBMIT_CLIENT_TOOL" -> {
                if (!STATUS_WAITING_CLIENT_TOOL.equals(run.getStatus())) {
                    throw BusinessException.badRequest(40098, "当前任务未处于等待桌面端工具返回状态");
                }
                Map<String, Object> pending = parseJsonMap(run.getPendingClientToolJson());
                String expectedCallId = strOrNull(pending.get("toolCallId"));
                String toolName = strOrNull(pending.get("toolName"));
                Long pendingStepId = parseOptionalId(pending.get("stepId"));
                if (expectedCallId != null && req.clientToolCallId() != null
                        && !expectedCallId.equals(req.clientToolCallId().trim())) {
                    throw BusinessException.badRequest(40098, "端侧工具回调 toolCallId 不匹配");
                }
                boolean ok = !Boolean.FALSE.equals(req.clientToolSuccess());
                String obsJson = ok
                        ? truncate(writeJson(req.clientToolOutput() != null ? req.clientToolOutput() : Map.of("ok", true)), 2400)
                        : writeJson(Map.of("error", req.clientToolError() != null ? req.clientToolError() : "端侧工具执行失败"));

                if (pendingStepId != null) {
                    AgentStep step = stepMapper.selectById(pendingStepId);
                    if (step != null) {
                        step.setStatus(ok ? "SUCCEEDED" : "FAILED");
                        step.setOutputSummary(ok ? "桌面端工具已返回结果" : req.clientToolError());
                        step.setErrorMessage(ok ? null : req.clientToolError());
                        step.setUpdatedAt(now);
                        stepMapper.updateById(step);
                    }
                }
                String updatedCheckpoint = appendToolMessageToCheckpoint(
                        run.getCheckpointJson(), expectedCallId, toolName != null ? toolName : "client_tool", obsJson, List.of()
                );
                run.setCheckpointJson(updatedCheckpoint);
                run.setLastStableCheckpointJson(updatedCheckpoint);
                run.setLastStableStepNo(intOrZero(run.getStepCount()));
                run.setPendingClientToolJson(null);
                run.setStatus(STATUS_EXECUTING_TOOL);
                run.setPauseRequested(0);
                run.setUpdatedAt(now);
                runMapper.updateById(run);
                yield new PreparedResume(run, chatRuntime, null);
            }
            default -> throw BusinessException.badRequest(40098, "不支持的恢复动作：" + req.action());
        };
    }

    // ==================== 核心异步状态机循环 ====================

    private SseEmitter startStreamLoop(
            AuthenticatedUser currentUser,
            AgentRun initialRun,
            AiProviderService.ResolvedProviderRuntime chatRuntime,
            String screenshotBase64,
            PendingApprovedExecution pendingApproved
    ) {
        SseEmitter emitter = new SseEmitter(300_000L);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        activeCancelFlags.put(initialRun.getId(), cancelled);
        emitter.onTimeout(() -> {
            cancelled.set(true);
            emitter.complete();
        });
        emitter.onCompletion(() -> {
            cancelled.set(true);
            activeCancelFlags.remove(initialRun.getId());
        });
        emitter.onError(ex -> {
            cancelled.set(true);
            activeCancelFlags.remove(initialRun.getId());
        });

        Thread.ofVirtual().name("smlos-agent-run-" + initialRun.getId()).start(() -> {
            try {
                runLoopSync(currentUser, initialRun.getId(), chatRuntime, screenshotBase64, pendingApproved, emitter, cancelled);
            } finally {
                activeCancelFlags.remove(initialRun.getId());
            }
        });
        return emitter;
    }

    /**
     * 核心状态机主循环（包级可见，便于单元测试无 HTTP 直接验证全部状态流转与断点恢复）。
     */
    void runLoopSync(
            AuthenticatedUser currentUser,
            Long runId,
            AiProviderService.ResolvedProviderRuntime chatRuntime,
            String screenshotBase64,
            PendingApprovedExecution pendingApproved,
            SseEmitter emitter,
            AtomicBoolean cancelled
    ) {
        long loopStartNanos = System.nanoTime();
        try {
            AgentRun run = runMapper.selectById(runId);
            if (run == null) {
                completeQuietly(emitter);
                return;
            }
            emitSse(emitter, "run_meta", Map.of(
                    "run_id", String.valueOf(run.getId()),
                    "session_id", run.getSessionId() != null ? String.valueOf(run.getSessionId()) : "",
                    "status", run.getStatus(),
                    "model_name", run.getModelName() != null ? run.getModelName() : ""
            ));

            if (pendingApproved != null) {
                executeApprovedToolAndRecord(currentUser, run, pendingApproved, emitter);
                run = runMapper.selectById(runId);
            }

            List<AgentDtos.ClientToolSchemaDto> clientTools = parseClientTools(run.getClientToolsJson());
            List<Map<String, Object>> baseToolCatalog = toolRegistry.buildCatalogPayloadForPython(clientTools);
            Map<String, Object> activeSkill = extractActiveSkill(run.getCheckpointJson());
            List<Map<String, Object>> toolCatalog = filterToolCatalogBySkill(baseToolCatalog, activeSkill);
            List<Map<String, Object>> activeMemories = memoryService.loadActiveMemoriesForPrompt(currentUser.userId(), 12);
            String pendingScreenshot = screenshotBase64;

            int maxSteps = intOrDefault(run.getMaxSteps(), DEFAULT_MAX_STEPS);
            while (!cancelled.get()) {
                run = runMapper.selectById(runId);
                if (run == null || STATUS_CANCELLED.equals(run.getStatus())) {
                    emitSse(emitter, "cancelled", Map.of("run_id", String.valueOf(runId)));
                    completeQuietly(emitter);
                    return;
                }
                if (Integer.valueOf(1).equals(run.getPauseRequested())) {
                    run.setStatus(STATUS_PAUSED);
                    run.setPauseRequested(0);
                    run.setTotalLatencyMs(longOrZero(run.getTotalLatencyMs()) + elapsedMs(loopStartNanos));
                    run.setUpdatedAt(LocalDateTime.now());
                    runMapper.updateById(run);
                    emitSse(emitter, "paused", Map.of(
                            "run_id", String.valueOf(runId),
                            "step_count", intOrZero(run.getStepCount()),
                            "status", STATUS_PAUSED
                    ));
                    completeQuietly(emitter);
                    return;
                }

                int nextStepNo = intOrZero(run.getStepCount()) + 1;
                boolean forceFinalize = nextStepNo > maxSteps;
                Map<String, Object> stepPayload = buildPythonStepPayload(
                        run, nextStepNo, maxSteps, forceFinalize, activeMemories, toolCatalog, chatRuntime, pendingScreenshot
                );
                pendingScreenshot = null;

                StepStreamOutcome outcome = invokePythonReasoningStep(run, stepPayload, emitter, cancelled);
                if (cancelled.get()) {
                    completeQuietly(emitter);
                    return;
                }

                run = runMapper.selectById(runId);
                if (run == null || STATUS_CANCELLED.equals(run.getStatus())) {
                    completeQuietly(emitter);
                    return;
                }
                if (outcome.protocolMode != null && !outcome.protocolMode.isBlank()) {
                    run.setProtocolMode(outcome.protocolMode);
                }
                if (outcome.planJson != null) {
                    run.setPlanJson(outcome.planJson);
                }
                run.setTotalPromptTokens(intOrZero(run.getTotalPromptTokens()) + outcome.promptTokens);
                run.setTotalCompletionTokens(intOrZero(run.getTotalCompletionTokens()) + outcome.completionTokens);
                if (outcome.estimatedCostUsd > 0) {
                    BigDecimal nextCost = (run.getEstimatedCostUsd() != null ? run.getEstimatedCostUsd() : BigDecimal.ZERO)
                            .add(BigDecimal.valueOf(outcome.estimatedCostUsd))
                            .setScale(6, RoundingMode.HALF_UP);
                    run.setEstimatedCostUsd(nextCost);
                }
                if (outcome.compactionSavedTokens > 0) {
                    run.setCompactionCount(intOrZero(run.getCompactionCount()) + 1);
                    run.setTokensSavedByCompaction(intOrZero(run.getTokensSavedByCompaction()) + outcome.compactionSavedTokens);
                    recordCompactionStep(runId, nextStepNo, outcome.compactionSavedTokens, outcome.compactionSummary, emitter);
                }
                if (outcome.updatedCheckpointJson != null) {
                    run.setCheckpointJson(outcome.updatedCheckpointJson);
                }

                if (outcome.toolCall != null && !forceFinalize) {
                    ToolCallRequest tc = outcome.toolCall;
                    run.setStepCount(nextStepNo);
                    run.setStatus(STATUS_EXECUTING_TOOL);
                    run.setUpdatedAt(LocalDateTime.now());
                    runMapper.updateById(run);

                    boolean shouldSuspend = handleToolCallDecision(
                            currentUser, run, nextStepNo, tc, clientTools, emitter, loopStartNanos
                    );
                    if (shouldSuspend) {
                        completeQuietly(emitter);
                        return;
                    }
                    continue;
                }

                String finalAnswer = outcome.finalAnswer.toString().trim();
                if (finalAnswer.isEmpty()) {
                    finalAnswer = "已完成本次任务分析与工具调用。";
                }
                finalizeRunCompleted(currentUser, run, nextStepNo, finalAnswer, outcome, loopStartNanos, emitter);
                completeQuietly(emitter);
                return;
            }
            completeQuietly(emitter);
        } catch (Exception ex) {
            log.warn("AgentRun {} failed: {}", runId, ex.getMessage(), ex);
            markRunFailedQuietly(runId, ex.getMessage(), elapsedMs(loopStartNanos));
            emitSse(emitter, "error", Map.of(
                    "run_id", String.valueOf(runId),
                    "message", ex.getMessage() != null ? ex.getMessage() : "Agent 执行异常",
                    "can_resume_from_failed", true
            ));
            completeQuietly(emitter);
        }
    }

    private void executeApprovedToolAndRecord(
            AuthenticatedUser currentUser,
            AgentRun run,
            PendingApprovedExecution pending,
            SseEmitter emitter
    ) {
        long startNanos = System.nanoTime();
        AgentApprovalTicket ticket = pending.ticket();
        AgentStep step = pending.step();
        if (step != null) {
            step.setStatus("RUNNING");
            step.setInputJson(writeJson(pending.effectiveArgs()));
            step.setUpdatedAt(LocalDateTime.now());
            stepMapper.updateById(step);
            emitSse(emitter, "step_update", toStepResponse(step));
        }

        AgentToolExecutor.ToolExecutionResult res = toolExecutor.execute(
                currentUser,
                run.getId(),
                step != null ? step.getId() : null,
                run.getKbId(),
                ticket.getToolName(),
                pending.effectiveArgs()
        );
        long latency = elapsedMs(startNanos);

        if (step != null) {
            step.setStatus(res.success() ? "SUCCEEDED" : "FAILED");
            step.setOutputSummary(res.summary());
            step.setErrorMessage(res.errorMessage());
            step.setLatencyMs(latency);
            if (res.createdArtifact() != null) {
                step.setArtifactRefJson(writeJson(res.createdArtifact()));
            }
            step.setUpdatedAt(LocalDateTime.now());
            stepMapper.updateById(step);
            emitSse(emitter, "step_update", toStepResponse(step));
        }
        if (res.createdArtifact() != null) {
            emitSse(emitter, "artifact_created", res.createdArtifact());
        }

        String updatedCheckpoint = appendToolMessageToCheckpoint(
                run.getCheckpointJson(), ticket.getToolCallId(), ticket.getToolName(), res.observationJson(), res.citations()
        );
        run.setCheckpointJson(updatedCheckpoint);
        run.setLastStableCheckpointJson(updatedCheckpoint);
        run.setLastStableStepNo(intOrZero(run.getStepCount()));
        run.setUpdatedAt(LocalDateTime.now());
        runMapper.updateById(run);
    }

    private boolean handleToolCallDecision(
            AuthenticatedUser currentUser,
            AgentRun run,
            int stepNo,
            ToolCallRequest tc,
            List<AgentDtos.ClientToolSchemaDto> clientTools,
            SseEmitter emitter,
            long loopStartNanos
    ) {
        String toolName = tc.toolName;
        LocalDateTime now = LocalDateTime.now();

        // 1. Tier-3 代码级硬禁止拦截
        if (toolRegistry.isForbiddenToolName(toolName)) {
            AgentStep blockedStep = createStep(
                    run.getId(), stepNo, "TOOL_CALL", toolName, AgentToolRegistry.TIER3_FORBIDDEN,
                    AgentToolRegistry.TARGET_SERVER, tc.toolCallId, "安全拦截：" + toolName,
                    tc.thoughtSummary, tc.arguments, "REJECTED"
            );
            blockedStep.setOutputSummary("安全拦截：禁止调用涉及考前答案、删原件或系统敏感操作的方法");
            blockedStep.setErrorMessage("FORBIDDEN_TOOL");
            stepMapper.updateById(blockedStep);
            emitSse(emitter, "step_update", toStepResponse(blockedStep));

            String refusalObs = "{\"error\":\"FORBIDDEN_BY_SECURITY_POLICY\",\"message\":\"安全拦截：该工具涉及未交卷考试答案、原件删除或系统命令，已被硬性禁止。\"}";
            String nextCp = appendToolMessageToCheckpoint(run.getCheckpointJson(), tc.toolCallId, toolName, refusalObs, List.of());
            run.setCheckpointJson(nextCp);
            run.setLastStableCheckpointJson(nextCp);
            run.setLastStableStepNo(stepNo);
            run.setUpdatedAt(LocalDateTime.now());
            runMapper.updateById(run);
            return false;
        }

        // 2. 判断是后端内置工具还是桌面端/MCP 工具
        Optional<AgentDtos.ToolDescriptorDto> builtInOpt = toolRegistry.findBuiltIn(toolName);
        if (builtInOpt.isEmpty()) {
            Optional<AgentDtos.ClientToolSchemaDto> clientToolOpt = clientTools.stream()
                    .filter(ct -> ct != null && toolName.equals(ct.name()))
                    .findFirst();
            if (clientToolOpt.isPresent()) {
                AgentDtos.ClientToolSchemaDto ct = clientToolOpt.get();
                String target = AgentToolRegistry.TARGET_MCP.equalsIgnoreCase(ct.target())
                        ? AgentToolRegistry.TARGET_MCP : AgentToolRegistry.TARGET_CLIENT;
                AgentStep step = createStep(
                        run.getId(), stepNo, "TOOL_CALL", toolName, AgentToolRegistry.TIER_CLIENT,
                        target, tc.toolCallId, "等待桌面端执行：" + toolName,
                        tc.thoughtSummary, tc.arguments, STATUS_WAITING_CLIENT_TOOL
                );
                AgentDtos.PendingClientToolDto pendingDto = new AgentDtos.PendingClientToolDto(
                        tc.toolCallId, toolName, target, tc.arguments, String.valueOf(step.getId())
                );
                run.setStatus(STATUS_WAITING_CLIENT_TOOL);
                run.setPendingClientToolJson(writeJson(pendingDto));
                run.setTotalLatencyMs(longOrZero(run.getTotalLatencyMs()) + elapsedMs(loopStartNanos));
                run.setUpdatedAt(now);
                runMapper.updateById(run);

                emitSse(emitter, "step_update", toStepResponse(step));
                emitSse(emitter, "client_tool_required", Map.of(
                        "run_id", String.valueOf(run.getId()),
                        "pending_client_tool", pendingDto
                ));
                return true;
            }
            AgentStep unknownStep = createStep(
                    run.getId(), stepNo, "TOOL_CALL", toolName, AgentToolRegistry.TIER1_READ,
                    AgentToolRegistry.TARGET_SERVER, tc.toolCallId, "未知工具：" + toolName,
                    tc.thoughtSummary, tc.arguments, "FAILED"
            );
            unknownStep.setErrorMessage("未注册的工具：" + toolName);
            stepMapper.updateById(unknownStep);
            emitSse(emitter, "step_update", toStepResponse(unknownStep));
            String nextCp = appendToolMessageToCheckpoint(
                    run.getCheckpointJson(), tc.toolCallId, toolName,
                    "{\"error\":\"UNKNOWN_TOOL\",\"message\":\"工具 " + toolName + " 未注册，请仅使用提供的工具目录。\"}",
                    List.of()
            );
            run.setCheckpointJson(nextCp);
            run.setUpdatedAt(LocalDateTime.now());
            runMapper.updateById(run);
            return false;
        }

        AgentDtos.ToolDescriptorDto descriptor = builtInOpt.get();

        // 3. Tier-2 写/高消耗工具：检查是否已授予 TASK_SCOPE 且未被 ALWAYS_ASK 覆盖
        if (descriptor.requiresApproval()) {
            Set<String> trusted = parseStringSet(run.getTrustedToolsJson());
            Set<String> alwaysAsk = parseStringSet(run.getAlwaysAskToolsJson());
            boolean autoTrusted = trusted.contains(toolName) && !alwaysAsk.contains(toolName);
            if (!autoTrusted) {
                Long targetKbId = parseOptionalId(tc.arguments != null ? tc.arguments.get("kb_id") : null);
                if (targetKbId == null) targetKbId = run.getKbId();
                String kbName = toolExecutor.resolveKbNameQuietly(currentUser, targetKbId);
                AgentToolRegistry.ApprovalProposal proposal = toolRegistry.buildApprovalProposal(toolName, tc.arguments, kbName);

                AgentStep waitingStep = createStep(
                        run.getId(), stepNo, "APPROVAL", toolName, AgentToolRegistry.TIER2_WRITE,
                        AgentToolRegistry.TARGET_SERVER, tc.toolCallId, "等待确认：" + descriptor.displayName(),
                        tc.thoughtSummary, tc.arguments, STATUS_WAITING_APPROVAL
                );

                AgentApprovalTicket ticket = new AgentApprovalTicket();
                ticket.setRunId(run.getId());
                ticket.setStepId(waitingStep.getId());
                ticket.setUserId(currentUser.userId());
                ticket.setToolCallId(tc.toolCallId);
                ticket.setToolName(toolName);
                ticket.setOperationSummary(proposal.operationSummary());
                ticket.setTargetResource(proposal.targetResource());
                ticket.setImpactSummary(proposal.impactSummary());
                ticket.setProposedArgsJson(writeJson(tc.arguments != null ? tc.arguments : Map.of()));
                ticket.setPermissionScope(SCOPE_ONCE);
                ticket.setDecision("PENDING");
                ticket.setCreatedAt(now);
                ticket.setUpdatedAt(now);
                ticketMapper.insert(ticket);

                run.setStatus(STATUS_WAITING_APPROVAL);
                run.setTotalLatencyMs(longOrZero(run.getTotalLatencyMs()) + elapsedMs(loopStartNanos));
                run.setUpdatedAt(now);
                runMapper.updateById(run);

                emitSse(emitter, "step_update", toStepResponse(waitingStep));
                emitSse(emitter, "approval_required", Map.of(
                        "run_id", String.valueOf(run.getId()),
                        "ticket", toTicketResponse(ticket)
                ));
                return true;
            }
        }

        // 4. Tier-1 只读工具（或已授权 TASK_SCOPE 的 Tier-2 工具）：立即在 Java 域内执行并更新稳定 Checkpoint
        long toolStart = System.nanoTime();
        AgentStep execStep = createStep(
                run.getId(), stepNo, "TOOL_CALL", toolName, descriptor.tier(),
                AgentToolRegistry.TARGET_SERVER, tc.toolCallId, descriptor.displayName(),
                tc.thoughtSummary, tc.arguments, "RUNNING"
        );
        emitSse(emitter, "step_update", toStepResponse(execStep));

        AgentToolExecutor.ToolExecutionResult res = toolExecutor.execute(
                currentUser, run.getId(), execStep.getId(), run.getKbId(), toolName, tc.arguments
        );
        execStep.setStatus(res.success() ? "SUCCEEDED" : "FAILED");
        execStep.setOutputSummary(res.summary());
        execStep.setErrorMessage(res.errorMessage());
        execStep.setLatencyMs(elapsedMs(toolStart));
        if (res.createdArtifact() != null) {
            execStep.setArtifactRefJson(writeJson(res.createdArtifact()));
        }
        execStep.setUpdatedAt(LocalDateTime.now());
        stepMapper.updateById(execStep);
        emitSse(emitter, "step_update", toStepResponse(execStep));
        if (res.createdArtifact() != null) {
            emitSse(emitter, "artifact_created", res.createdArtifact());
        }

        String nextCp = appendToolMessageToCheckpoint(
                run.getCheckpointJson(), tc.toolCallId, toolName, res.observationJson(), res.citations()
        );
        run.setCheckpointJson(nextCp);
        run.setLastStableCheckpointJson(nextCp);
        run.setLastStableStepNo(stepNo);
        run.setUpdatedAt(LocalDateTime.now());
        runMapper.updateById(run);
        return false;
    }

    private void finalizeRunCompleted(
            AuthenticatedUser currentUser,
            AgentRun run,
            int stepNo,
            String finalAnswer,
            StepStreamOutcome outcome,
            long loopStartNanos,
            SseEmitter emitter
    ) {
        LocalDateTime now = LocalDateTime.now();
        List<Map<String, Object>> citations = extractCheckpointCitations(run.getCheckpointJson());
        String citationsJson = citations.isEmpty() ? null : writeJson(citations);

        AgentStep finalStep = createStep(
                run.getId(), stepNo, "FINAL", null, null, "LLM", null,
                "整理结论与交付成果", outcome.thoughtSummary, null, "SUCCEEDED"
        );
        finalStep.setOutputSummary(truncate(finalAnswer, 260));
        finalStep.setPromptTokens(outcome.promptTokens);
        finalStep.setCompletionTokens(outcome.completionTokens);
        finalStep.setLatencyMs(outcome.latencyMs);
        finalStep.setUpdatedAt(now);
        stepMapper.updateById(finalStep);

        Long assistantMsgId = null;
        if (run.getSessionId() != null) {
            ChatMessage assistantMsg = new ChatMessage();
            assistantMsg.setSessionId(run.getSessionId());
            assistantMsg.setRole("assistant");
            assistantMsg.setContent(finalAnswer);
            assistantMsg.setCitationsJson(citationsJson);
            assistantMsg.setFallbackGeneralUsed(0);
            chatMessageMapper.insert(assistantMsg);
            assistantMsgId = assistantMsg.getId();
            ChatSession sess = chatSessionMapper.selectById(run.getSessionId());
            if (sess != null) {
                sess.setUpdatedAt(now);
                sessionMapperUpdateQuietly(sess);
            }
        }

        for (Map<String, Object> mem : outcome.memoryCandidates) {
            try {
                String cat = strOrNull(mem.get("category"));
                String content = strOrNull(mem.get("content"));
                double conf = mem.get("confidence") instanceof Number n ? n.doubleValue() : 0.0;
                if (cat != null && content != null && conf >= 0.85) {
                    memoryService.upsertMemory(
                            currentUser,
                            new AgentDtos.UpsertMemoryRequest(
                                    cat, strOrNull(mem.get("subject_tag")), strOrNull(mem.get("memory_key")),
                                    content, conf, true
                            ),
                            run.getId()
                    );
                }
            } catch (Exception ignored) {
                // 不阻塞主任务完成
            }
        }

        run.setStatus(STATUS_COMPLETED);
        run.setStepCount(stepNo);
        run.setLastStableStepNo(stepNo);
        run.setFinalAnswerMessageId(assistantMsgId);
        run.setFinalAnswerText(finalAnswer);
        run.setCitationsJson(citationsJson);
        run.setTotalLatencyMs(longOrZero(run.getTotalLatencyMs()) + elapsedMs(loopStartNanos));
        run.setUpdatedAt(now);
        runMapper.updateById(run);

        List<AgentDtos.ArtifactResponse> artifacts = artifactService.listByRun(currentUser.userId(), run.getId());
        Map<String, Object> donePayload = new LinkedHashMap<>();
        donePayload.put("run_id", String.valueOf(run.getId()));
        donePayload.put("status", STATUS_COMPLETED);
        donePayload.put("message_id", assistantMsgId != null ? String.valueOf(assistantMsgId) : null);
        donePayload.put("final_answer", finalAnswer);
        donePayload.put("citations", citations);
        donePayload.put("artifacts", artifacts);
        donePayload.put("step_count", run.getStepCount());
        donePayload.put("total_prompt_tokens", run.getTotalPromptTokens());
        donePayload.put("total_completion_tokens", run.getTotalCompletionTokens());
        donePayload.put("tokens_saved_by_compaction", run.getTokensSavedByCompaction());
        donePayload.put("total_latency_ms", run.getTotalLatencyMs());
        emitSse(emitter, "done", donePayload);
    }

    // ==================== Python 单步推理 SSE 适配 ====================

    private record ToolCallRequest(
            String toolCallId,
            String toolName,
            Map<String, Object> arguments,
            String thoughtSummary
    ) {}

    private static final class StepStreamOutcome {
        String protocolMode;
        String planJson;
        String thoughtSummary;
        String updatedCheckpointJson;
        int promptTokens;
        int completionTokens;
        double estimatedCostUsd;
        long latencyMs;
        int compactionSavedTokens;
        String compactionSummary;
        ToolCallRequest toolCall;
        final StringBuilder finalAnswer = new StringBuilder();
        final List<Map<String, Object>> memoryCandidates = new ArrayList<>();
    }

    private StepStreamOutcome invokePythonReasoningStep(
            AgentRun run,
            Map<String, Object> payload,
            SseEmitter emitter,
            AtomicBoolean cancelled
    ) throws IOException, InterruptedException {
        StepStreamOutcome out = new StepStreamOutcome();
        long startNanos = System.nanoTime();
        aiPythonClient.streamAgentStep(payload, (eventName, dataStr) -> {
            if (cancelled.get()) return;
            try {
                JsonNode node = objectMapper.readTree(dataStr);
                switch (eventName) {
                    case "plan" -> {
                        if (node.has("steps")) {
                            out.planJson = objectMapper.writeValueAsString(node.get("steps"));
                            emitSse(emitter, "plan", node);
                        }
                    }
                    case "compact" -> {
                        out.compactionSavedTokens += node.path("tokens_saved").asInt(0);
                        out.compactionSummary = node.path("summary").asText("已压缩历史工具上下文");
                        if (node.has("messages")) {
                            out.updatedCheckpointJson = replaceCheckpointMessages(run.getCheckpointJson(), node.get("messages"));
                        }
                        emitSse(emitter, "compact", node);
                    }
                    case "tool_request" -> {
                        String callId = node.path("tool_call_id").asText("call_" + System.nanoTime());
                        String name = node.path("tool_name").asText("");
                        String thought = node.path("thought_summary").asText("");
                        Map<String, Object> args = node.has("arguments") && node.get("arguments").isObject()
                                ? objectMapper.convertValue(node.get("arguments"), new TypeReference<Map<String, Object>>() {})
                                : Map.of();
                        out.toolCall = new ToolCallRequest(callId, name, args, thought);
                        if (node.has("assistant_message") && node.get("assistant_message").isObject()) {
                            String baseCp = out.updatedCheckpointJson != null ? out.updatedCheckpointJson : run.getCheckpointJson();
                            out.updatedCheckpointJson = appendRawMessageToCheckpoint(baseCp, node.get("assistant_message"));
                        }
                    }
                    case "delta" -> {
                        String text = node.path("text").asText("");
                        if (!text.isEmpty()) {
                            out.finalAnswer.append(text);
                            emitSse(emitter, "delta", Map.of("text", text));
                        }
                    }
                    case "done" -> {
                        out.protocolMode = node.path("protocol_mode").asText(null);
                        out.thoughtSummary = node.path("thought_summary").asText(null);
                        out.promptTokens += node.path("prompt_tokens").asInt(0);
                        out.completionTokens += node.path("completion_tokens").asInt(0);
                        out.estimatedCostUsd += node.path("estimated_cost_usd").asDouble(0.0);
                        if (node.has("memory_candidates") && node.get("memory_candidates").isArray()) {
                            for (JsonNode mc : node.get("memory_candidates")) {
                                out.memoryCandidates.add(
                                        objectMapper.convertValue(mc, new TypeReference<Map<String, Object>>() {})
                                );
                            }
                        }
                        if (node.has("messages") && node.get("messages").isArray() && out.toolCall == null) {
                            String baseCp = out.updatedCheckpointJson != null ? out.updatedCheckpointJson : run.getCheckpointJson();
                            out.updatedCheckpointJson = replaceCheckpointMessages(baseCp, node.get("messages"));
                        }
                    }
                    case "error" -> throw BusinessException.internalError(
                            node.path("message").asText("Agent 推理步骤失败"));
                    default -> {
                        // ignore unknown event
                    }
                }
            } catch (BusinessException ex) {
                throw ex;
            } catch (Exception ex) {
                log.warn("Failed parsing agent SSE event {}: {}", eventName, ex.getMessage());
            }
        }, cancelled::get);
        out.latencyMs = elapsedMs(startNanos);
        return out;
    }

    private Map<String, Object> buildPythonStepPayload(
            AgentRun run,
            int stepNo,
            int maxSteps,
            boolean forceFinalize,
            List<Map<String, Object>> activeMemories,
            List<Map<String, Object>> toolCatalog,
            AiProviderService.ResolvedProviderRuntime chatRuntime,
            String screenshotBase64
    ) {
        AiProviderConfig cfg = chatRuntime.config();
        Map<String, Object> providerMap = new LinkedHashMap<>();
        providerMap.put("litellm_model", chatRuntime.litellmModel());
        providerMap.put("api_base", cfg.getBaseUrl());
        providerMap.put("api_key", chatRuntime.decryptedApiKey());
        providerMap.put("supports_reasoning_effort", Integer.valueOf(1).equals(cfg.getSupportsReasoningEffort()));

        Map<String, Object> cp = parseJsonMap(run.getCheckpointJson());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("run_id", String.valueOf(run.getId()));
        payload.put("goal", run.getGoalText());
        payload.put("mode", run.getMode());
        if (run.getKbId() != null) {
            payload.put("default_kb_id", String.valueOf(run.getKbId()));
        }
        payload.put("step_no", stepNo);
        payload.put("max_steps", maxSteps);
        payload.put("force_finalize", forceFinalize);
        payload.put("messages", cp.getOrDefault("messages", List.of()));
        payload.put("citations", cp.getOrDefault("citations", List.of()));
        payload.put("memories", activeMemories);
        payload.put("tools", toolCatalog);
        if (cp.get("active_skill") instanceof Map<?, ?> skillMap && !skillMap.isEmpty()) {
            payload.put("active_skill", skillMap);
        }
        payload.put("chat_provider", providerMap);
        if (screenshotBase64 != null && !screenshotBase64.isBlank()) {
            payload.put("screenshot_base64", screenshotBase64);
        }
        return payload;
    }

    /**
     * 净化并校验 SKILL.md 注入载荷：截断超长指令、过滤 Tier-3 禁止工具，确保 SKILL 永不绕过安全红线（ADR-026）。
     */
    private Map<String, Object> sanitizeActiveSkill(AgentDtos.ActiveSkillDto skill) {
        if (skill == null || skill.name() == null || skill.name().isBlank()) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", truncate(skill.id() != null ? skill.id().trim() : skill.name().trim(), 80));
        map.put("name", truncate(skill.name().trim(), 120));
        if (skill.description() != null && !skill.description().isBlank()) {
            map.put("description", truncate(skill.description().trim(), 400));
        }
        if (skill.instructions() != null && !skill.instructions().isBlank()) {
            map.put("instructions", truncate(skill.instructions().trim(), 6000));
        }
        List<String> safeAllowed = new ArrayList<>();
        if (skill.allowedTools() != null) {
            for (String rawTool : skill.allowedTools()) {
                if (rawTool == null || rawTool.isBlank()) continue;
                String clean = rawTool.trim();
                if (!toolRegistry.isForbiddenToolName(clean)) {
                    safeAllowed.add(clean);
                }
            }
        }
        map.put("allowed_tools", safeAllowed);
        map.put("source", skill.source() != null && !skill.source().isBlank() ? truncate(skill.source().trim(), 32) : "builtin");
        return map;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> extractActiveSkill(String checkpointJson) {
        Map<String, Object> cp = parseJsonMap(checkpointJson);
        Object raw = cp.get("active_skill");
        if (raw instanceof Map<?, ?> rawMap && !rawMap.isEmpty()) {
            return (Map<String, Object>) rawMap;
        }
        return null;
    }

    private List<Map<String, Object>> filterToolCatalogBySkill(
            List<Map<String, Object>> baseCatalog,
            Map<String, Object> activeSkill
    ) {
        if (activeSkill == null) {
            return baseCatalog;
        }
        Object rawAllowed = activeSkill.get("allowed_tools");
        if (!(rawAllowed instanceof List<?> list) || list.isEmpty()) {
            return baseCatalog;
        }
        Set<String> allowedSet = new LinkedHashSet<>();
        for (Object item : list) {
            if (item != null && !String.valueOf(item).isBlank()) {
                allowedSet.add(String.valueOf(item).trim());
            }
        }
        if (allowedSet.isEmpty()) {
            return baseCatalog;
        }
        List<Map<String, Object>> filtered = baseCatalog.stream()
                .filter(t -> allowedSet.contains(String.valueOf(t.getOrDefault("name", ""))))
                .toList();
        return filtered.isEmpty() ? baseCatalog : filtered;
    }

    // ==================== 内部持久化与映射辅助 ====================

    private AgentStep createStep(
            Long runId,
            int stepNo,
            String stepType,
            String toolName,
            String toolTier,
            String toolTarget,
            String toolCallId,
            String title,
            String thoughtSummary,
            Object inputObj,
            String status
    ) {
        LocalDateTime now = LocalDateTime.now();
        AgentStep step = new AgentStep();
        step.setRunId(runId);
        step.setStepNo(stepNo);
        step.setStepType(stepType);
        step.setToolName(toolName);
        step.setToolTier(toolTier);
        step.setToolTarget(toolTarget);
        step.setToolCallId(toolCallId);
        step.setTitle(title);
        step.setThoughtSummary(thoughtSummary);
        step.setInputJson(inputObj != null ? writeJson(inputObj) : null);
        step.setStatus(status);
        step.setLatencyMs(0L);
        step.setPromptTokens(0);
        step.setCompletionTokens(0);
        step.setCreatedAt(now);
        step.setUpdatedAt(now);
        stepMapper.insert(step);
        return step;
    }

    private void recordCompactionStep(Long runId, int stepNo, int savedTokens, String summary, SseEmitter emitter) {
        AgentStep step = createStep(
                runId, stepNo, "COMPACT", null, null, "LLM", null,
                "上下文自动压缩（节省约 " + savedTokens + " Tokens）", null, null, "SUCCEEDED"
        );
        step.setOutputSummary(summary);
        stepMapper.updateById(step);
        emitSse(emitter, "step_update", toStepResponse(step));
    }

    private void markRunFailedQuietly(Long runId, String errorMsg, long deltaLatencyMs) {
        try {
            AgentRun run = runMapper.selectById(runId);
            if (run != null && !TERMINAL_STATUSES.contains(run.getStatus())) {
                run.setStatus(STATUS_FAILED);
                run.setErrorMessage(truncate(errorMsg != null ? errorMsg : "执行异常", 1000));
                run.setTotalLatencyMs(longOrZero(run.getTotalLatencyMs()) + deltaLatencyMs);
                run.setUpdatedAt(LocalDateTime.now());
                runMapper.updateById(run);
            }
        } catch (Exception ignored) {
            // ignore
        }
    }

    private void expirePendingTickets(Long runId) {
        List<AgentApprovalTicket> pending = ticketMapper.selectList(
                new LambdaQueryWrapper<AgentApprovalTicket>()
                        .eq(AgentApprovalTicket::getRunId, runId)
                        .eq(AgentApprovalTicket::getDecision, "PENDING")
        );
        LocalDateTime now = LocalDateTime.now();
        for (AgentApprovalTicket t : pending) {
            t.setDecision("EXPIRED");
            t.setDecidedAt(now);
            t.setUpdatedAt(now);
            ticketMapper.updateById(t);
        }
    }

    private void applyPermissionScopeToRun(AgentRun run, String toolName, String scope) {
        Set<String> trusted = new LinkedHashSet<>(parseStringSet(run.getTrustedToolsJson()));
        Set<String> alwaysAsk = new LinkedHashSet<>(parseStringSet(run.getAlwaysAskToolsJson()));
        if (SCOPE_TASK.equals(scope)) {
            trusted.add(toolName);
            alwaysAsk.remove(toolName);
        } else if (SCOPE_ALWAYS_ASK.equals(scope)) {
            alwaysAsk.add(toolName);
            trusted.remove(toolName);
        }
        run.setTrustedToolsJson(writeJson(trusted));
        run.setAlwaysAskToolsJson(writeJson(alwaysAsk));
    }

    private AgentApprovalTicket resolvePendingTicket(AuthenticatedUser user, Long runId, String rawTicketId) {
        Long ticketId = parseOptionalId(rawTicketId);
        AgentApprovalTicket ticket;
        if (ticketId != null) {
            ticket = ticketMapper.selectById(ticketId);
        } else {
            ticket = ticketMapper.selectOne(
                    new LambdaQueryWrapper<AgentApprovalTicket>()
                            .eq(AgentApprovalTicket::getRunId, runId)
                            .eq(AgentApprovalTicket::getDecision, "PENDING")
                            .orderByDesc(AgentApprovalTicket::getId)
                            .last("LIMIT 1")
            );
        }
        if (ticket == null || !Objects.equals(ticket.getRunId(), runId) || !Objects.equals(ticket.getUserId(), user.userId())) {
            throw BusinessException.notFound(40493, "待审批操作单不存在或无权操作");
        }
        if (!"PENDING".equals(ticket.getDecision())) {
            throw BusinessException.badRequest(40098, "该审批单已处理：" + ticket.getDecision());
        }
        return ticket;
    }

    private AgentRun requireOwnedRun(AuthenticatedUser currentUser, Long runId) {
        AgentRun run = runMapper.selectById(runId);
        if (run == null) {
            throw BusinessException.notFound(40490, "Agent 任务不存在");
        }
        if (!currentUser.userId().equals(run.getUserId())) {
            throw BusinessException.forbidden(40390, "无权访问他人的 Agent 任务");
        }
        return run;
    }

    private ChatSession requireOwnedSession(AuthenticatedUser currentUser, Long sessionId) {
        ChatSession session = chatSessionMapper.selectById(sessionId);
        if (session == null) {
            throw BusinessException.notFound(40430, "会话不存在");
        }
        if (!currentUser.userId().equals(session.getUserId())) {
            throw BusinessException.forbidden(40330, "无权访问该会话");
        }
        return session;
    }

    private AiProviderService.ResolvedProviderRuntime resolveChatProvider(AuthenticatedUser user, Long providerId) {
        try {
            return aiProviderService.resolveRuntimeProvider(user, "CHAT", providerId, "AGENT_RUN");
        } catch (BusinessException ex) {
            if (ex.getCode() == 40410) {
                return aiProviderService.resolveRuntimeProvider(user, "REASONING", null, "AGENT_RUN");
            }
            throw ex;
        }
    }

    private AgentDtos.RunDetailResponse buildRunDetail(AgentRun run) {
        List<AgentStep> steps = stepMapper.selectList(
                new LambdaQueryWrapper<AgentStep>()
                        .eq(AgentStep::getRunId, run.getId())
                        .orderByAsc(AgentStep::getStepNo)
                        .orderByAsc(AgentStep::getId)
        );
        AgentApprovalTicket pendingTicket = ticketMapper.selectOne(
                new LambdaQueryWrapper<AgentApprovalTicket>()
                        .eq(AgentApprovalTicket::getRunId, run.getId())
                        .eq(AgentApprovalTicket::getDecision, "PENDING")
                        .orderByDesc(AgentApprovalTicket::getId)
                        .last("LIMIT 1")
        );
        List<AgentDtos.ArtifactResponse> artifacts = artifactService.listByRun(run.getUserId(), run.getId());
        AgentDtos.PendingClientToolDto pendingClient = null;
        if (run.getPendingClientToolJson() != null && !run.getPendingClientToolJson().isBlank()) {
            try {
                pendingClient = objectMapper.readValue(run.getPendingClientToolJson(), AgentDtos.PendingClientToolDto.class);
            } catch (Exception ignored) {
                // ignore
            }
        }
        boolean canResumeFromFailed = STATUS_FAILED.equals(run.getStatus())
                && run.getLastStableCheckpointJson() != null
                && !run.getLastStableCheckpointJson().isBlank();
        return new AgentDtos.RunDetailResponse(
                String.valueOf(run.getId()),
                run.getSessionId() != null ? String.valueOf(run.getSessionId()) : null,
                run.getKbId() != null ? String.valueOf(run.getKbId()) : null,
                run.getMode(),
                run.getTitle(),
                run.getGoalText(),
                run.getStatus(),
                Integer.valueOf(1).equals(run.getPauseRequested()),
                run.getModelName(),
                run.getProtocolMode(),
                parsePlanItems(run.getPlanJson()),
                intOrZero(run.getStepCount()),
                intOrDefault(run.getMaxSteps(), DEFAULT_MAX_STEPS),
                intOrZero(run.getLastStableStepNo()),
                intOrZero(run.getCompactionCount()),
                intOrZero(run.getTokensSavedByCompaction()),
                intOrZero(run.getTotalPromptTokens()),
                intOrZero(run.getTotalCompletionTokens()),
                run.getEstimatedCostUsd() != null ? run.getEstimatedCostUsd().doubleValue() : 0.0,
                longOrZero(run.getTotalLatencyMs()),
                run.getFinalAnswerMessageId() != null ? String.valueOf(run.getFinalAnswerMessageId()) : null,
                run.getFinalAnswerText(),
                parseJsonAny(run.getCitationsJson()),
                run.getErrorMessage(),
                new ArrayList<>(parseStringSet(run.getTrustedToolsJson())),
                new ArrayList<>(parseStringSet(run.getAlwaysAskToolsJson())),
                pendingTicket != null ? toTicketResponse(pendingTicket) : null,
                pendingClient,
                steps.stream().map(this::toStepResponse).toList(),
                artifacts,
                canResumeFromFailed,
                run.getCreatedAt(),
                run.getUpdatedAt()
        );
    }

    private AgentDtos.StepResponse toStepResponse(AgentStep s) {
        return new AgentDtos.StepResponse(
                String.valueOf(s.getId()),
                String.valueOf(s.getRunId()),
                intOrZero(s.getStepNo()),
                s.getStepType(),
                s.getToolName(),
                s.getToolTier(),
                s.getToolTarget(),
                s.getToolCallId(),
                s.getTitle(),
                s.getThoughtSummary(),
                parseJsonAny(s.getInputJson()),
                s.getOutputSummary(),
                parseJsonAny(s.getArtifactRefJson()),
                s.getStatus(),
                s.getErrorMessage(),
                longOrZero(s.getLatencyMs()),
                intOrZero(s.getPromptTokens()),
                intOrZero(s.getCompletionTokens()),
                s.getCreatedAt()
        );
    }

    private AgentDtos.ApprovalTicketResponse toTicketResponse(AgentApprovalTicket t) {
        return new AgentDtos.ApprovalTicketResponse(
                String.valueOf(t.getId()),
                String.valueOf(t.getRunId()),
                String.valueOf(t.getStepId()),
                t.getToolCallId(),
                t.getToolName(),
                t.getOperationSummary(),
                t.getTargetResource(),
                t.getImpactSummary(),
                parseJsonAny(t.getProposedArgsJson()),
                parseJsonAny(t.getEditedArgsJson()),
                t.getPermissionScope(),
                t.getDecision(),
                t.getDecisionComment(),
                t.getDecidedAt(),
                t.getCreatedAt()
        );
    }

    // ==================== Checkpoint & JSON 辅助 ====================

    @SuppressWarnings("unchecked")
    private String appendToolMessageToCheckpoint(
            String checkpointJson,
            String toolCallId,
            String toolName,
            String observationJson,
            List<Map<String, Object>> newCitations
    ) {
        Map<String, Object> cp = new LinkedHashMap<>(parseJsonMap(checkpointJson));
        List<Object> messages = new ArrayList<>();
        if (cp.get("messages") instanceof List<?> list) {
            messages.addAll(list);
        }
        Map<String, Object> toolMsg = new LinkedHashMap<>();
        toolMsg.put("role", "tool");
        if (toolCallId != null) {
            toolMsg.put("tool_call_id", toolCallId);
        }
        toolMsg.put("name", toolName);
        toolMsg.put("content", observationJson != null ? observationJson : "{}");
        messages.add(toolMsg);
        cp.put("messages", messages);

        if (newCitations != null && !newCitations.isEmpty()) {
            List<Map<String, Object>> mergedCits = new ArrayList<>();
            if (cp.get("citations") instanceof List<?> existing) {
                for (Object item : existing) {
                    if (item instanceof Map<?, ?> m) {
                        mergedCits.add((Map<String, Object>) m);
                    }
                }
            }
            int nextIndex = mergedCits.size() + 1;
            for (Map<String, Object> c : newCitations) {
                Map<String, Object> copy = new LinkedHashMap<>(c);
                copy.put("index", nextIndex++);
                mergedCits.add(copy);
            }
            cp.put("citations", mergedCits);
        }
        return writeJson(cp);
    }

    private String appendRawMessageToCheckpoint(String checkpointJson, JsonNode messageNode) {
        Map<String, Object> cp = new LinkedHashMap<>(parseJsonMap(checkpointJson));
        List<Object> messages = new ArrayList<>();
        if (cp.get("messages") instanceof List<?> list) {
            messages.addAll(list);
        }
        messages.add(objectMapper.convertValue(messageNode, Map.class));
        cp.put("messages", messages);
        return writeJson(cp);
    }

    private String replaceCheckpointMessages(String checkpointJson, JsonNode messagesArray) {
        Map<String, Object> cp = new LinkedHashMap<>(parseJsonMap(checkpointJson));
        cp.put("messages", objectMapper.convertValue(messagesArray, List.class));
        return writeJson(cp);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractCheckpointCitations(String checkpointJson) {
        Map<String, Object> cp = parseJsonMap(checkpointJson);
        List<Map<String, Object>> out = new ArrayList<>();
        if (cp.get("citations") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
        }
        return out;
    }

    private void emitSse(SseEmitter emitter, String eventName, Object data) {
        if (emitter == null) return;
        try {
            String json = data instanceof String s ? s : objectMapper.writeValueAsString(data);
            emitter.send(SseEmitter.event().name(eventName).data(json));
        } catch (Exception ignored) {
            // client disconnected
        }
    }

    private static void completeQuietly(SseEmitter emitter) {
        if (emitter == null) return;
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // ignore
        }
    }

    private void sessionMapperUpdateQuietly(ChatSession sess) {
        try {
            chatSessionMapper.updateById(sess);
        } catch (Exception ignored) {
            // ignore
        }
    }

    private static String normalizeMode(String raw) {
        if (raw == null || raw.isBlank()) return "AGENT";
        String m = raw.trim().toUpperCase(Locale.ROOT);
        return "SPOTLIGHT_CAPTURE".equals(m) ? "SPOTLIGHT_CAPTURE" : "AGENT";
    }

    private static String normalizePermissionScope(String raw) {
        if (raw == null || raw.isBlank()) return SCOPE_ONCE;
        String s = raw.trim().toUpperCase(Locale.ROOT);
        if (SCOPE_TASK.equals(s) || SCOPE_ALWAYS_ASK.equals(s)) {
            return s;
        }
        return SCOPE_ONCE;
    }

    private List<AgentDtos.PlanItemDto> parsePlanItems(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<AgentDtos.PlanItemDto>>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private List<AgentDtos.ClientToolSchemaDto> parseClientTools(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<AgentDtos.ClientToolSchemaDto>>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private Set<String> parseStringSet(String json) {
        if (json == null || json.isBlank()) return Set.of();
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashSet<String>>() {});
        } catch (Exception ex) {
            return Set.of();
        }
    }

    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private Object parseJsonAny(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception ex) {
            return json;
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private static Long parseOptionalId(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number n) return n.longValue() > 0 ? n.longValue() : null;
        String s = String.valueOf(raw).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return null;
        try {
            long val = Long.parseLong(s);
            return val > 0 ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String strOrNull(Object raw) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    private static int intOrZero(Integer v) {
        return v != null ? v : 0;
    }

    private static int intOrDefault(Integer v, int def) {
        return v != null && v > 0 ? v : def;
    }

    private static long longOrZero(Long v) {
        return v != null ? v : 0L;
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) return s == null ? "" : s;
        return s.substring(0, max) + "…";
    }
}
