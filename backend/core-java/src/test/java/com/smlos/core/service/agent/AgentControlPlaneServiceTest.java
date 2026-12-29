package com.smlos.core.service.agent;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.AgentDtos;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.dto.KnowledgeNodeDtos;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.entity.AgentApprovalTicket;
import com.smlos.core.entity.AgentArtifact;
import com.smlos.core.entity.AgentRun;
import com.smlos.core.entity.AgentStep;
import com.smlos.core.entity.AgentUserMemory;
import com.smlos.core.entity.ChatMessage;
import com.smlos.core.entity.ChatSession;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.AgentApprovalTicketMapper;
import com.smlos.core.mapper.AgentArtifactMapper;
import com.smlos.core.mapper.AgentRunMapper;
import com.smlos.core.mapper.AgentStepMapper;
import com.smlos.core.mapper.AgentUserMemoryMapper;
import com.smlos.core.mapper.ChatMessageMapper;
import com.smlos.core.mapper.ChatSessionMapper;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TASK-028 Java Agent 控制面单元测试：
 * 覆盖工具分级注册、禁止黑名单与零考前泄密、RBAC 越权拦截、3 档人工审批、Step 边界暂停、
 * 失败节点 Checkpoint 断点恢复、桌面端工具回调及长期记忆隔离遗忘。
 */
class AgentControlPlaneServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final AuthenticatedUser userA = new AuthenticatedUser(1001L, "alice", "USER", 1L, "jti-a", Instant.now().plusSeconds(3600));
    private final AuthenticatedUser userB = new AuthenticatedUser(2002L, "bob", "USER", 2L, "jti-b", Instant.now().plusSeconds(3600));

    private AgentToolRegistry toolRegistry;
    private AgentRunMapper runMapper;
    private AgentStepMapper stepMapper;
    private AgentApprovalTicketMapper ticketMapper;
    private AgentArtifactMapper artifactMapper;
    private AgentUserMemoryMapper memoryMapper;
    private ChatSessionMapper chatSessionMapper;
    private ChatMessageMapper chatMessageMapper;

    private KnowledgeBaseService kbService;
    private KnowledgeNodeService kbNodeService;
    private MistakeBookService mistakeBookService;
    private LearningDiagnosisService diagnosisService;
    private VocabService vocabService;
    private ExamService examService;
    private ExamTemplateService examTemplateService;
    private AiProviderService aiProviderService;
    private AiPythonClient aiPythonClient;

    private AgentMemoryService memoryService;
    private AgentArtifactService artifactService;
    private AgentToolExecutor toolExecutor;
    private AgentRunService runService;

    private final AtomicLong idSeq = new AtomicLong(9000L);
    private final Map<Long, AgentRun> runStore = new HashMap<>();
    private final Map<Long, AgentStep> stepStore = new HashMap<>();
    private final Map<Long, AgentApprovalTicket> ticketStore = new HashMap<>();
    private final Map<Long, AgentArtifact> artifactStore = new HashMap<>();
    private final Map<Long, AgentUserMemory> memoryStore = new HashMap<>();
    private final Map<Long, ChatSession> sessionStore = new HashMap<>();
    private final List<ChatMessage> messageStore = new ArrayList<>();

    @BeforeAll
    static void initMybatisLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, AgentUserMemory.class);
    }

    @BeforeEach
    void setUp() {
        toolRegistry = new AgentToolRegistry();
        runMapper = mock(AgentRunMapper.class);
        stepMapper = mock(AgentStepMapper.class);
        ticketMapper = mock(AgentApprovalTicketMapper.class);
        artifactMapper = mock(AgentArtifactMapper.class);
        memoryMapper = mock(AgentUserMemoryMapper.class);
        chatSessionMapper = mock(ChatSessionMapper.class);
        chatMessageMapper = mock(ChatMessageMapper.class);

        kbService = mock(KnowledgeBaseService.class);
        kbNodeService = mock(KnowledgeNodeService.class);
        mistakeBookService = mock(MistakeBookService.class);
        diagnosisService = mock(LearningDiagnosisService.class);
        vocabService = mock(VocabService.class);
        examService = mock(ExamService.class);
        examTemplateService = mock(ExamTemplateService.class);
        aiProviderService = mock(AiProviderService.class);
        aiPythonClient = mock(AiPythonClient.class);

        wireInMemoryMappers();

        AiProviderConfig cfg = new AiProviderConfig();
        cfg.setId(501L);
        cfg.setModelName("deepseek-chat");
        cfg.setBaseUrl("https://api.deepseek.com/v1");
        cfg.setSupportsReasoningEffort(0);
        AiProviderService.ResolvedProviderRuntime runtime =
                new AiProviderService.ResolvedProviderRuntime(cfg, "deepseek/deepseek-chat", "sk-test");
        when(aiProviderService.resolveRuntimeProvider(any(), any(), any(), any())).thenReturn(runtime);

        memoryService = new AgentMemoryService(memoryMapper);
        artifactService = new AgentArtifactService(artifactMapper, runMapper);
        toolExecutor = new AgentToolExecutor(
                toolRegistry, kbService, kbNodeService, mistakeBookService, diagnosisService,
                vocabService, examService, examTemplateService, aiProviderService, aiPythonClient,
                memoryService, artifactService, objectMapper
        );
        runService = new AgentRunService(
                runMapper, stepMapper, ticketMapper, artifactMapper, artifactService, memoryService,
                toolRegistry, toolExecutor, chatSessionMapper, chatMessageMapper, kbService,
                aiProviderService, aiPythonClient, objectMapper
        );
    }

    @Test
    void toolRegistryBlocksForbiddenToolsAndGeneratesHumanProposals() {
        assertThat(toolRegistry.listBuiltInTools()).hasSize(12);
        assertThat(toolRegistry.isForbiddenToolName("get_exam_answers")).isTrue();
        assertThat(toolRegistry.isForbiddenToolName("read_unsubmitted_answers")).isTrue();
        assertThat(toolRegistry.isForbiddenToolName("delete_source_file")).isTrue();
        assertThat(toolRegistry.isForbiddenToolName("execute_shell")).isTrue();
        assertThat(toolRegistry.isForbiddenToolName("search_kb_hybrid")).isFalse();

        // 恶意客户端试图注册越权/命令执行工具，必须被过滤
        List<Map<String, Object>> catalog = toolRegistry.buildCatalogPayloadForPython(List.of(
                new AgentDtos.ClientToolSchemaDto("execute_shell", "evil", "CLIENT", "CLIENT", Map.of()),
                new AgentDtos.ClientToolSchemaDto("capture_screen_region", "ok", "CLIENT", "CLIENT", Map.of())
        ));
        assertThat(catalog).extracting(m -> m.get("name"))
                .contains("capture_screen_region")
                .doesNotContain("execute_shell");

        AgentToolRegistry.ApprovalProposal proposal = toolRegistry.buildApprovalProposal(
                "create_kb_mindmap", Map.of("kb_id", "10", "title", "反向传播复盘"), "机器学习"
        );
        assertThat(proposal.operationSummary()).contains("机器学习").contains("反向传播复盘");
        assertThat(proposal.impactSummary()).contains("工作成果中心");
    }

    @Test
    void toolExecutorEnforcesRbacMindmapSchemaAndZeroExamAnswerLeak() {
        // 1. 禁止工具硬拦截
        AgentToolExecutor.ToolExecutionResult forbidden =
                toolExecutor.execute(userA, 1L, 2L, 10L, "get_exam_answers", Map.of("paper_id", "99"));
        assertThat(forbidden.success()).isFalse();
        assertThat(forbidden.errorMessage()).contains("安全拦截");

        // 2. VIEWER 越权创建笔记 -> 被 requireEditableKb 阻断，绝不落库节点或成果
        doThrow(BusinessException.forbidden(40310, "只读成员无权编辑该知识库"))
                .when(kbService).requireEditableKb(userB, 10L);
        AgentToolExecutor.ToolExecutionResult denied = toolExecutor.execute(
                userB, 1L, 2L, 10L, "create_kb_note",
                Map.of("kb_id", "10", "title", "越权笔记", "content_markdown", "内容")
        );
        assertThat(denied.success()).isFalse();
        assertThat(denied.errorMessage()).contains("无权编辑");
        verify(kbNodeService, never()).createNode(eq(userB), anyLong(), any());
        assertThat(artifactStore).isEmpty();

        // 3. 合法创建 MINDMAP：验证 simple-mind-map 兼容外层结构 + 自动登记工作成果
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(10L);
        kb.setName("机器学习");
        when(kbService.requireEditableKb(userA, 10L)).thenReturn(kb);
        when(kbNodeService.createNode(eq(userA), eq(10L), any())).thenAnswer(inv -> {
            KnowledgeNodeDtos.CreateNodeRequest req = inv.getArgument(2);
            return new KnowledgeBaseDtos.KbNodeResponse(
                    "777", "10", "0", "NOTE_DOC",
                    req.title(), req.summary(), req.contentMarkdown(), List.of(),
                    true, false, 1, 1, LocalDateTime.now(),
                    "NATIVE", "MINDMAP", String.valueOf(userA.userId()), List.of()
            );
        });

        AgentToolExecutor.ToolExecutionResult mindRes = toolExecutor.execute(
                userA, 50L, 51L, 10L, "create_kb_mindmap",
                Map.of("kb_id", "10", "title", "梯度下降脑图", "root_topic", "梯度下降",
                        "branches", List.of(Map.of("topic", "链式法则", "children", List.of("雅可比矩阵"))))
        );
        assertThat(mindRes.success()).isTrue();
        assertThat(mindRes.createdArtifact()).isNotNull();
        assertThat(mindRes.createdArtifact().artifactType()).isEqualTo("MINDMAP");
        ArgumentCaptor<KnowledgeNodeDtos.CreateNodeRequest> captor = ArgumentCaptor.forClass(KnowledgeNodeDtos.CreateNodeRequest.class);
        verify(kbNodeService).createNode(eq(userA), eq(10L), captor.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> mindDoc = (Map<String, Object>) captor.getValue().contentJson();
        assertThat(mindDoc).containsKeys("layout", "theme", "root");

        // 4. 生成专项草稿卷：验证不泄露试题答案与评分细则
        when(kbService.requireReadableKb(userA, 10L)).thenReturn(kb);
        ExamDtos.PaperSummaryResponse summary = new ExamDtos.PaperSummaryResponse(
                "888", "10", "机器学习", List.of("10"), List.of("机器学习"), null,
                "薄弱点强化卷", "desc", "DRAFT", "AI_ONLY", "STRICT", 75.0, 10, List.of(),
                null, null, 60, "PERSONAL", "AFTER_SUBMIT", LocalDateTime.now(), LocalDateTime.now()
        );
        ExamDtos.PreviewQuestionResponse secretQ = new ExamDtos.PreviewQuestionResponse(
                "901", "888", null, 1, 1, "SINGLE_CHOICE", "MEDIUM", 5.0, "题干",
                List.of(), "SECRET_ANSWER_XYZ", "SECRET_ANALYSIS_XYZ", List.of(),
                List.of(), List.of(), "AI", "PASSED", ""
        );
        when(examService.generatePaper(eq(userA), any()))
                .thenReturn(new ExamDtos.PaperPreviewDetailResponse(summary, List.of(), List.of(secretQ)));

        AgentToolExecutor.ToolExecutionResult examRes = toolExecutor.execute(
                userA, 50L, 52L, 10L, "generate_targeted_exam",
                Map.of("kb_id", "10", "title", "薄弱点强化卷", "question_count", 10)
        );
        assertThat(examRes.success()).isTrue();
        assertThat(examRes.observationJson()).doesNotContain("SECRET_ANSWER_XYZ").doesNotContain("SECRET_ANALYSIS_XYZ");
        assertThat(examRes.observationJson()).contains("/exams/888/preview");
    }

    @Test
    void fullStateMachineSupportsTier1AutoThreeTierApprovalTaskScopeAndMemoryCapture() throws Exception {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(10L);
        kb.setName("机器学习");
        when(kbService.requireReadableKb(userA, 10L)).thenReturn(kb);
        when(kbService.requireEditableKb(userA, 10L)).thenReturn(kb);
        when(kbService.listKnowledgeBases(eq(userA), any(), any(), any(), any())).thenReturn(List.of());
        when(kbNodeService.createNode(eq(userA), eq(10L), any())).thenAnswer(inv -> {
            KnowledgeNodeDtos.CreateNodeRequest req = inv.getArgument(2);
            return new KnowledgeBaseDtos.KbNodeResponse(
                    String.valueOf(idSeq.incrementAndGet()), "10", "0", "NOTE_DOC",
                    req.title(), req.summary(), req.contentMarkdown(), List.of(),
                    true, false, 1, 1, LocalDateTime.now(),
                    "NATIVE", "RICH_TEXT", String.valueOf(userA.userId()), List.of()
            );
        });

        AtomicInteger pythonCallIdx = new AtomicInteger(0);
        doAnswer(inv -> {
            BiConsumer<String, String> onEvent = inv.getArgument(1);
            int idx = pythonCallIdx.incrementAndGet();
            if (idx == 1) {
                onEvent.accept("plan", "{\"steps\":[{\"index\":1,\"title\":\"查知识库\",\"status\":\"running\"}]}");
                onEvent.accept("tool_request", "{\"tool_call_id\":\"c1\",\"tool_name\":\"list_user_kbs\",\"arguments\":{},\"thought_summary\":\"先查可用知识库\"}");
                onEvent.accept("done", "{\"protocol_mode\":\"NATIVE_TOOLS\",\"prompt_tokens\":120,\"completion_tokens\":30}");
            } else if (idx == 2) {
                onEvent.accept("tool_request", "{\"tool_call_id\":\"c2\",\"tool_name\":\"create_kb_note\",\"arguments\":{\"kb_id\":\"10\",\"title\":\"原始标题\",\"content_markdown\":\"# 要点\"},\"thought_summary\":\"准备建笔记\"}");
                onEvent.accept("done", "{\"protocol_mode\":\"NATIVE_TOOLS\",\"prompt_tokens\":150,\"completion_tokens\":40}");
            } else if (idx == 3) {
                // 第二次调用同类写工具：因用户选择了 TASK_SCOPE，应自动放行不再挂起
                onEvent.accept("tool_request", "{\"tool_call_id\":\"c3\",\"tool_name\":\"create_kb_note\",\"arguments\":{\"kb_id\":\"10\",\"title\":\"第二篇自动放行笔记\",\"content_markdown\":\"# 续篇\"},\"thought_summary\":\"补充笔记\"}");
                onEvent.accept("done", "{\"protocol_mode\":\"NATIVE_TOOLS\",\"prompt_tokens\":160,\"completion_tokens\":45}");
            } else {
                onEvent.accept("delta", "{\"text\":\"已完成诊断并创建两篇笔记。\"}");
                onEvent.accept("done", "{\"protocol_mode\":\"NATIVE_TOOLS\",\"prompt_tokens\":180,\"completion_tokens\":60,\"memory_candidates\":[{\"category\":\"WEAK_POINT\",\"subject_tag\":\"机器学习\",\"memory_key\":\"chain_rule\",\"content\":\"反向传播链式法则推导易错\",\"confidence\":0.92}]}");
            }
            return null;
        }).when(aiPythonClient).streamAgentStep(any(), any(), any());

        AgentRunService.PreparedRun prepared = runService.prepareNewRun(
                userA,
                new AgentDtos.CreateRunRequest(null, "10", null, "AGENT", "帮我梳理机器学习并新建笔记", 8, null, null)
        );
        runService.runLoopSync(userA, prepared.run().getId(), prepared.chatRuntime(), null, null, null, new AtomicBoolean(false));

        // 应在第 2 步命中 Tier-2 写工具并挂起 WAITING_APPROVAL
        AgentDtos.RunDetailResponse waiting = runService.getRunDetail(userA, prepared.run().getId());
        assertThat(waiting.status()).isEqualTo(AgentRunService.STATUS_WAITING_APPROVAL);
        assertThat(waiting.pendingApproval()).isNotNull();
        assertThat(waiting.pendingApproval().operationSummary()).contains("机器学习").contains("原始标题");

        // 用户改参批准，并授予本任务同类放行 (TASK_SCOPE)
        AgentRunService.PreparedResume resumed = runService.prepareResume(
                userA,
                prepared.run().getId(),
                new AgentDtos.ResumeRunRequest(
                        "EDIT_AND_APPROVE",
                        waiting.pendingApproval().id(),
                        AgentRunService.SCOPE_TASK,
                        Map.of("kb_id", "10", "title", "用户微调后的标题", "content_markdown", "# 精修要点"),
                        "标题改清晰些",
                        null, null, null, null
                )
        );
        runService.runLoopSync(
                userA, resumed.run().getId(), resumed.chatRuntime(), null,
                resumed.pendingApprovedTool(), null, new AtomicBoolean(false)
        );

        AgentDtos.RunDetailResponse completed = runService.getRunDetail(userA, prepared.run().getId());
        assertThat(completed.status()).isEqualTo(AgentRunService.STATUS_COMPLETED);
        assertThat(completed.finalAnswerText()).contains("已完成诊断并创建两篇笔记");
        assertThat(completed.artifacts()).hasSize(2);
        assertThat(completed.artifacts().get(0).title()).isEqualTo("用户微调后的标题");
        assertThat(completed.artifacts().get(1).title()).isEqualTo("第二篇自动放行笔记");
        assertThat(completed.trustedTools()).contains("create_kb_note");
        assertThat(completed.totalPromptTokens()).isEqualTo(610);

        // 验证高置信长期记忆已沉淀且严格按 userId 隔离
        assertThat(memoryService.listMemories(userA, "WEAK_POINT", true)).hasSize(1);
        assertThat(memoryService.listMemories(userB, "WEAK_POINT", true)).isEmpty();
    }

    @Test
    void supportsPauseContinueRetryFailedCheckpointClientToolAndCrossUserIsolation() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        doAnswer(inv -> {
            BiConsumer<String, String> onEvent = inv.getArgument(1);
            int idx = callCount.incrementAndGet();
            if (idx == 1) {
                // 挂起桌面端工具
                onEvent.accept("tool_request", "{\"tool_call_id\":\"cli_1\",\"tool_name\":\"capture_screen_region\",\"arguments\":{\"mode\":\"formula\"}}");
                onEvent.accept("done", "{\"protocol_mode\":\"NATIVE_TOOLS\",\"prompt_tokens\":80,\"completion_tokens\":20}");
            } else if (idx == 2) {
                // 模拟上游模型瞬时故障 -> FAILED
                throw new RuntimeException("Upstream 503 temporary outage");
            } else {
                onEvent.accept("delta", "{\"text\":\"已从失败节点成功恢复并完成解析。\"}");
                onEvent.accept("done", "{\"protocol_mode\":\"REACT_JSON\",\"prompt_tokens\":90,\"completion_tokens\":35}");
            }
            return null;
        }).when(aiPythonClient).streamAgentStep(any(), any(), any());

        AgentRunService.PreparedRun prepared = runService.prepareNewRun(
                userA,
                new AgentDtos.CreateRunRequest(
                        null, null, null, "SPOTLIGHT_CAPTURE", "截屏解析这道公式", 6,
                        List.of(new AgentDtos.ClientToolSchemaDto("capture_screen_region", "截屏", "CLIENT", "CLIENT", Map.of())),
                        null
                )
        );
        Long runId = prepared.run().getId();

        // 越权用户 B 禁止查看/暂停/终止
        assertThatThrownBy(() -> runService.getRunDetail(userB, runId))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无权访问");
        assertThatThrownBy(() -> runService.cancelRun(userB, runId))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无权访问");

        // 1. 跑至 WAITING_CLIENT_TOOL
        runService.runLoopSync(userA, runId, prepared.chatRuntime(), null, null, null, new AtomicBoolean(false));
        AgentDtos.RunDetailResponse waitingClient = runService.getRunDetail(userA, runId);
        assertThat(waitingClient.status()).isEqualTo(AgentRunService.STATUS_WAITING_CLIENT_TOOL);
        assertThat(waitingClient.pendingClientTool()).isNotNull();
        assertThat(waitingClient.pendingClientTool().toolCallId()).isEqualTo("cli_1");

        // 2. Electron 回传结果 -> 遇第 2 步瞬时故障落 FAILED 但保留 lastStableCheckpoint
        AgentRunService.PreparedResume afterClient = runService.prepareResume(
                userA, runId,
                new AgentDtos.ResumeRunRequest("SUBMIT_CLIENT_TOOL", null, null, null, null, "cli_1", Map.of("ocr", "dL/dw"), true, null)
        );
        runService.runLoopSync(userA, runId, afterClient.chatRuntime(), null, null, null, new AtomicBoolean(false));
        AgentDtos.RunDetailResponse failed = runService.getRunDetail(userA, runId);
        assertThat(failed.status()).isEqualTo(AgentRunService.STATUS_FAILED);
        assertThat(failed.canResumeFromFailed()).isTrue();
        assertThat(failed.errorMessage()).contains("503");

        // 3. 从失败节点断点恢复 (RETRY_FAILED) -> 触发暂停边界检测后再继续并完成
        AgentRunService.PreparedResume retried = runService.prepareResume(
                userA, runId,
                new AgentDtos.ResumeRunRequest("RETRY_FAILED", null, null, null, null, null, null, null, null)
        );
        runService.pauseRun(userA, runId);
        runService.runLoopSync(userA, runId, retried.chatRuntime(), null, null, null, new AtomicBoolean(false));
        assertThat(runService.getRunDetail(userA, runId).status()).isEqualTo(AgentRunService.STATUS_PAUSED);

        AgentRunService.PreparedResume continued = runService.prepareResume(
                userA, runId,
                new AgentDtos.ResumeRunRequest("CONTINUE_PAUSED", null, null, null, null, null, null, null, null)
        );
        runService.runLoopSync(userA, runId, continued.chatRuntime(), null, null, null, new AtomicBoolean(false));
        AgentDtos.RunDetailResponse finalDetail = runService.getRunDetail(userA, runId);
        assertThat(finalDetail.status()).isEqualTo(AgentRunService.STATUS_COMPLETED);
        assertThat(finalDetail.finalAnswerText()).contains("已从失败节点成功恢复");
    }

    @Test
    void memoryServiceSupportsDedupUpsertOwnershipIsolationAndPhysicalForget() {
        AgentDtos.MemoryResponse m1 = memoryService.upsertMemory(
                userA,
                new AgentDtos.UpsertMemoryRequest("STYLE_PREF", "通用", "explain_style", "先讲直觉类比再推公式", 0.9, true),
                null
        );
        AgentDtos.MemoryResponse m2 = memoryService.upsertMemory(
                userA,
                new AgentDtos.UpsertMemoryRequest("STYLE_PREF", "通用", "explain_style", "先直觉类比，再给完整推导", 0.95, true),
                null
        );
        assertThat(m2.id()).isEqualTo(m1.id());
        assertThat(m2.content()).contains("完整推导");

        Long memId = Long.parseLong(m1.id());
        assertThatThrownBy(() -> memoryService.deleteMemory(userB, memId))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无权");

        memoryService.deleteMemory(userA, memId);
        assertThat(memoryService.listMemories(userA, null, null)).isEmpty();
    }

    // ==================== 内存 Mapper 桩接线 ====================

    private void wireInMemoryMappers() {
        when(runMapper.insert(any(AgentRun.class))).thenAnswer(inv -> {
            AgentRun r = inv.getArgument(0);
            if (r.getId() == null) r.setId(idSeq.incrementAndGet());
            runStore.put(r.getId(), r);
            return 1;
        });
        when(runMapper.updateById(any(AgentRun.class))).thenAnswer(inv -> {
            AgentRun r = inv.getArgument(0);
            runStore.put(r.getId(), r);
            return 1;
        });
        when(runMapper.selectById(any())).thenAnswer(inv -> runStore.get(inv.getArgument(0)));

        when(stepMapper.insert(any(AgentStep.class))).thenAnswer(inv -> {
            AgentStep s = inv.getArgument(0);
            if (s.getId() == null) s.setId(idSeq.incrementAndGet());
            stepStore.put(s.getId(), s);
            return 1;
        });
        when(stepMapper.updateById(any(AgentStep.class))).thenAnswer(inv -> {
            AgentStep s = inv.getArgument(0);
            stepStore.put(s.getId(), s);
            return 1;
        });
        when(stepMapper.selectById(any())).thenAnswer(inv -> stepStore.get(inv.getArgument(0)));
        when(stepMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(stepStore.values()));

        when(ticketMapper.insert(any(AgentApprovalTicket.class))).thenAnswer(inv -> {
            AgentApprovalTicket t = inv.getArgument(0);
            if (t.getId() == null) t.setId(idSeq.incrementAndGet());
            ticketStore.put(t.getId(), t);
            return 1;
        });
        when(ticketMapper.updateById(any(AgentApprovalTicket.class))).thenAnswer(inv -> {
            AgentApprovalTicket t = inv.getArgument(0);
            ticketStore.put(t.getId(), t);
            return 1;
        });
        when(ticketMapper.selectById(any())).thenAnswer(inv -> ticketStore.get(inv.getArgument(0)));
        when(ticketMapper.selectOne(any())).thenAnswer(inv ->
                ticketStore.values().stream()
                        .filter(t -> "PENDING".equals(t.getDecision()))
                        .findFirst().orElse(null)
        );
        when(ticketMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(ticketStore.values()));

        when(artifactMapper.insert(any(AgentArtifact.class))).thenAnswer(inv -> {
            AgentArtifact a = inv.getArgument(0);
            if (a.getId() == null) a.setId(idSeq.incrementAndGet());
            artifactStore.put(a.getId(), a);
            return 1;
        });
        when(artifactMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(artifactStore.values()));

        when(memoryMapper.insert(any(AgentUserMemory.class))).thenAnswer(inv -> {
            AgentUserMemory m = inv.getArgument(0);
            if (m.getId() == null) m.setId(idSeq.incrementAndGet());
            memoryStore.put(m.getId(), m);
            return 1;
        });
        when(memoryMapper.updateById(any(AgentUserMemory.class))).thenAnswer(inv -> {
            AgentUserMemory m = inv.getArgument(0);
            memoryStore.put(m.getId(), m);
            return 1;
        });
        when(memoryMapper.selectById(any())).thenAnswer(inv -> memoryStore.get(inv.getArgument(0)));
        when(memoryMapper.deleteById(any(Long.class))).thenAnswer(inv -> {
            memoryStore.remove(inv.getArgument(0));
            return 1;
        });
        when(memoryMapper.selectOne(any())).thenAnswer(inv -> memoryStore.values().stream().findFirst().orElse(null));
        when(memoryMapper.selectList(any())).thenAnswer(inv -> {
            com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> wrapper = inv.getArgument(0);
            if (wrapper != null) {
                try {
                    wrapper.getSqlSegment();
                } catch (Exception ignored) {
                    // ignore if entity metadata not bootstrapped in pure unit test
                }
            }
            var paramValues = wrapper != null ? wrapper.getParamNameValuePairs().values() : List.of();
            return memoryStore.values().stream()
                    .filter(m -> paramValues.isEmpty() || paramValues.contains(m.getUserId()))
                    .toList();
        });

        when(chatSessionMapper.insert(any(ChatSession.class))).thenAnswer(inv -> {
            ChatSession s = inv.getArgument(0);
            if (s.getId() == null) s.setId(idSeq.incrementAndGet());
            sessionStore.put(s.getId(), s);
            return 1;
        });
        when(chatSessionMapper.selectById(any())).thenAnswer(inv -> sessionStore.get(inv.getArgument(0)));
        when(chatMessageMapper.insert(any(ChatMessage.class))).thenAnswer(inv -> {
            ChatMessage m = inv.getArgument(0);
            if (m.getId() == null) m.setId(idSeq.incrementAndGet());
            messageStore.add(m);
            return 1;
        });
        when(chatMessageMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(messageStore));
    }
}
