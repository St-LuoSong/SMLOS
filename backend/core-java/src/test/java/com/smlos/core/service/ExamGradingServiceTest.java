package com.smlos.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ExamAttemptDtos;
import com.smlos.core.dto.ExamGradingDtos;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.entity.ExamAttempt;
import com.smlos.core.entity.ExamAttemptAnswer;
import com.smlos.core.entity.ExamPaper;
import com.smlos.core.mapper.ExamAttemptAnswerMapper;
import com.smlos.core.mapper.ExamAttemptMapper;
import com.smlos.core.mapper.ExamPaperMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ExamGradingServiceTest {

    @Mock
    private ExamAttemptMapper attemptMapper;
    @Mock
    private ExamAttemptAnswerMapper answerMapper;
    @Mock
    private ExamPaperMapper paperMapper;
    @Mock
    private AiProviderService aiProviderService;
    @Mock
    private AiPythonClient aiPythonClient;
    @Mock
    private MinioStorageService minioStorageService;
    @Mock
    private MistakeBookService mistakeBookService;

    private ObjectMapper objectMapper;
    private ExamGradingService service;

    private final AuthenticatedUser student = new AuthenticatedUser(101L, "student1", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
    private final AuthenticatedUser teacher = new AuthenticatedUser(202L, "teacher1", "USER", 2L, "j2", Instant.now().plusSeconds(3600));

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        service = new ExamGradingService(
                attemptMapper,
                answerMapper,
                paperMapper,
                aiProviderService,
                aiPythonClient,
                minioStorageService,
                mistakeBookService,
                objectMapper
        );
    }

    @Test
    void objectiveAutoGrading_supportsMultiChoicePoliciesAndFillBlankSynonyms() {
        ExamAttemptDtos.SnapshotQuestion multiQ = new ExamAttemptDtos.SnapshotQuestion(
                "1", null, 1, "MULTI_CHOICE", "MEDIUM", 8.0, "多选题", List.of(), 0,
                List.of("A", "B", "C"), "解析", List.of(), List.of(), List.of()
        );
        // 漏选得一半
        ExamGradingService.ObjectiveGradeResult partialHalf = service.gradeObjectiveQuestion(multiQ, List.of("A", "B"), "HALF_ON_PARTIAL");
        assertEquals(4.0, partialHalf.score());
        assertEquals(2, partialHalf.isCorrect());
        // 错选 0 分
        ExamGradingService.ObjectiveGradeResult wrongPick = service.gradeObjectiveQuestion(multiQ, List.of("A", "D"), "HALF_ON_PARTIAL");
        assertEquals(0.0, wrongPick.score());
        assertEquals(0, wrongPick.isCorrect());
        // 仅全对得分策略下漏选 0 分
        ExamGradingService.ObjectiveGradeResult strictZero = service.gradeObjectiveQuestion(multiQ, List.of("A", "B"), "STRICT_ALL_ONLY");
        assertEquals(0.0, strictZero.score());
        assertEquals(0, strictZero.isCorrect());

        // 填空题：忽略大小写、全半角与空格 + 同义词表（| 分隔）
        ExamAttemptDtos.SnapshotQuestion fillQ = new ExamAttemptDtos.SnapshotQuestion(
                "2", null, 2, "FILL_BLANK", "EASY", 6.0, "填空题", List.of(), 2,
                List.of("TCP|传输控制协议", "80"), "解析", List.of(), List.of(), List.of()
        );
        ExamGradingService.ObjectiveGradeResult fillExact = service.gradeObjectiveQuestion(fillQ, List.of("  传输控制协议 ", "８０"), "HALF_ON_PARTIAL");
        assertEquals(6.0, fillExact.score());
        assertEquals(1, fillExact.isCorrect());
    }

    @Test
    void getAttemptReport_blocksInProgressAttemptWith403() {
        ExamAttempt inProgress = baseAttempt(9001L, student.userId(), "PERSONAL", "IN_PROGRESS");
        when(attemptMapper.selectById(9001L)).thenReturn(inProgress);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.getAttemptReport(student, 9001L));
        assertEquals(40343, ex.getCode());
    }

    @Test
    void gradeAttempt_runsObjectiveAndAiSubjective_andPersonalAdjustWorks() throws Exception {
        ExamAttempt submitted = baseAttempt(9002L, student.userId(), "PERSONAL", "SUBMITTED");
        ExamAttemptAnswer a1 = makeAnswer(1L, 9002L, 601L, 1, "SINGLE_CHOICE", 5.0, "\"B\"", 1);
        ExamAttemptAnswer a2 = makeAnswer(2L, 9002L, 602L, 2, "SHORT_ANSWER", 10.0, "\"确认双方的收发能力\"", 1);

        when(attemptMapper.selectById(9002L)).thenReturn(submitted);
        when(answerMapper.selectList(any())).thenReturn(List.of(a1, a2));

        AiProviderConfig cfg = new AiProviderConfig();
        cfg.setId(55L);
        cfg.setModelName("gpt-4o-mini");
        cfg.setSupportsReasoningEffort(0);
        AiProviderService.ResolvedProviderRuntime rt = new AiProviderService.ResolvedProviderRuntime(
                cfg, "openai/gpt-4o-mini", "sk-test"
        );
        when(aiProviderService.resolveRuntimeProvider(eq(student), eq("CHAT"), isNull(), eq("EXAM_GRADE"))).thenReturn(rt);

        JsonNode pyResp = objectMapper.readTree("""
                {
                  "results": [
                    {
                      "question_id": "602",
                      "question_type": "SHORT_ANSWER",
                      "suggested_score": 6.0,
                      "max_score": 10.0,
                      "is_correct": 2,
                      "confidence": 0.68,
                      "needs_manual_review": true,
                      "grader_mode": "AI_RUBRIC",
                      "rubric_results": [
                        {"point": "确认双向收发能力", "max_score": 6.0, "earned_score": 6.0, "status": "HIT", "comment": "答对"},
                        {"point": "同步序列号", "max_score": 4.0, "earned_score": 0.0, "status": "MISS", "comment": "未提及"}
                      ],
                      "hit_points": ["确认双向收发能力"],
                      "missing_points": ["同步序列号"],
                      "deduction_reason": "未提及同步初始序列号扣 4 分",
                      "overall_feedback": "核心作用回答清晰，补充 ISN 同步更完整。"
                    }
                  ],
                  "usage": {"prompt_tokens": 100, "completion_tokens": 60, "total_tokens": 160},
                  "latency_ms": 420
                }
                """);
        when(aiPythonClient.postInternalJson(eq("/internal/v1/exam/grade-subjective"), any(), any())).thenReturn(pyResp);

        ExamGradingDtos.AttemptGradingReportResponse report = service.gradeAttempt(
                student, 9002L, new ExamGradingDtos.GradeAttemptRequest(null, null, true)
        );
        assertEquals("GRADED", report.status());
        assertEquals("NEEDS_REVIEW", report.gradingStatus());
        assertEquals(5.0, report.objectiveScore());
        assertEquals(6.0, report.subjectiveScore());
        assertEquals(11.0, report.totalScore());
        assertEquals(1, report.needsReviewCount());
        assertTrue(report.canManualAdjust());
        verify(aiProviderService, times(1)).recordCallLog(
                eq(student.userId()), eq(cfg), eq("EXAM_GRADE"), eq(100), eq(60), eq(160), eq(420), eq("SUCCESS"), isNull()
        );

        // 个人自测允许本人手动复核调分并记录日志
        ExamGradingDtos.AttemptGradingReportResponse adjusted = service.adjustQuestionScore(
                student, 9002L, 602L, new ExamGradingDtos.AdjustScoreRequest(8.0, "补充口头理解无误，上调至 8 分", true)
        );
        assertEquals(13.0, adjusted.totalScore());
        assertEquals(0, adjusted.needsReviewCount());
        assertEquals("COMPLETED", adjusted.gradingStatus());
        assertEquals(1, adjusted.questions().get(1).manualAdjustLogs().size());
        assertEquals(6.0, adjusted.questions().get(1).manualAdjustLogs().get(0).beforeScore());
        assertEquals(8.0, adjusted.questions().get(1).manualAdjustLogs().get(0).afterScore());
    }

    @Test
    void groupExamManualAdjust_forbidsExamineeAndAllowsPaperCreator() {
        ExamAttempt groupAttempt = baseAttempt(9003L, student.userId(), "GROUP", "GRADED");
        ExamPaper groupPaper = new ExamPaper();
        groupPaper.setId(500L);
        groupPaper.setUserId(teacher.userId());

        ExamAttemptAnswer a2 = makeAnswer(2L, 9003L, 602L, 2, "SHORT_ANSWER", 10.0, "\"answer\"", 1);
        a2.setFinalScore(BigDecimal.valueOf(6.0));

        when(attemptMapper.selectById(9003L)).thenReturn(groupAttempt);
        when(paperMapper.selectById(500L)).thenReturn(groupPaper);
        when(answerMapper.selectList(any())).thenReturn(List.of(a2));

        // 统考作答者禁止自己调分
        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.adjustQuestionScore(student, 9003L, 602L, new ExamGradingDtos.AdjustScoreRequest(10.0, "自己改满分", true))
        );
        assertEquals(40342, ex.getCode());

        // 出卷人允许复核调分
        ExamGradingDtos.AttemptGradingReportResponse ok = service.adjustQuestionScore(
                teacher, 9003L, 602L, new ExamGradingDtos.AdjustScoreRequest(9.0, "教师人工复核确认", true)
        );
        assertEquals(9.0, ok.subjectiveScore());
    }

    @Test
    void groupExam_blocksExamineeRegradeAndUnreleasedAnswerLeak() {
        // P0-1: AFTER_DEADLINE 截止前禁止考生调用 gradeAttempt 偷看答案
        ExamAttempt lockedAttempt = baseAttempt(9004L, student.userId(), "GROUP", "SUBMITTED");
        lockedAttempt.setAnswerReleasePolicy("AFTER_DEADLINE");
        ExamPaper futurePaper = new ExamPaper();
        futurePaper.setId(500L);
        futurePaper.setUserId(teacher.userId());
        futurePaper.setDeadlineAt(LocalDateTime.now().plusHours(2));

        when(attemptMapper.selectById(9004L)).thenReturn(lockedAttempt);
        when(paperMapper.selectById(500L)).thenReturn(futurePaper);

        BusinessException leakEx = assertThrows(
                BusinessException.class,
                () -> service.gradeAttempt(student, 9004L, new ExamGradingDtos.GradeAttemptRequest(null, null, true))
        );
        assertEquals(40344, leakEx.getCode());

        // P0-1: MANUAL 策略下禁止考生提前查看报告
        ExamAttempt manualAttempt = baseAttempt(9005L, student.userId(), "GROUP", "GRADED");
        manualAttempt.setAnswerReleasePolicy("MANUAL");
        when(attemptMapper.selectById(9005L)).thenReturn(manualAttempt);

        BusinessException manualEx = assertThrows(
                BusinessException.class,
                () -> service.getAttemptReport(student, 9005L)
        );
        assertEquals(40344, manualEx.getCode());

        // P0-2: 工作组统考批改完成后禁止考生重复调用 gradeAttempt 覆盖人工调分
        ExamAttempt gradedGroup = baseAttempt(9006L, student.userId(), "GROUP", "GRADED");
        gradedGroup.setAnswerReleasePolicy("IMMEDIATE_AFTER_SUBMIT");
        when(attemptMapper.selectById(9006L)).thenReturn(gradedGroup);

        BusinessException regradeEx = assertThrows(
                BusinessException.class,
                () -> service.gradeAttempt(student, 9006L, new ExamGradingDtos.GradeAttemptRequest(null, null, true))
        );
        assertEquals(40342, regradeEx.getCode());
    }

    private ExamAttempt baseAttempt(Long id, Long userId, String scope, String status) {
        ExamAttempt a = new ExamAttempt();
        a.setId(id);
        a.setPaperId(500L);
        a.setUserId(userId);
        a.setKbId(300L);
        a.setPaperTitle("计算机网络自测卷");
        a.setExamScope(scope);
        a.setAnswerReleasePolicy("IMMEDIATE_AFTER_SUBMIT");
        a.setMultiChoicePolicy("HALF_ON_PARTIAL");
        a.setStatus(status);
        a.setGradingStatus("PENDING");
        a.setStartedAt(LocalDateTime.now().minusMinutes(20));
        a.setSubmittedAt(LocalDateTime.now().minusMinutes(1));
        a.setAutoSubmitted(0);
        a.setDurationMinutes(30);
        a.setQuestionCount(2);
        a.setAnsweredCount(2);
        a.setMaxScore(BigDecimal.valueOf(15.0));
        a.setPaperSnapshotJson("""
                {
                  "paperId":"500","kbId":"300","title":"计算机网络自测卷",
                  "multiChoicePolicy":"HALF_ON_PARTIAL","durationMinutes":30,"totalScore":15.0,"questionCount":2,
                  "questions":[
                    {"questionId":"601","orderNo":1,"questionType":"SINGLE_CHOICE","difficulty":"EASY","score":5.0,"stem":"Q1","options":[{"key":"A","text":"a"},{"key":"B","text":"b"}],"blankCount":0,"standardAnswer":"B","analysis":"选B","scoringRubric":[],"sourceAnchors":[]},
                    {"questionId":"602","orderNo":2,"questionType":"SHORT_ANSWER","difficulty":"MEDIUM","score":10.0,"stem":"Q2","options":[],"blankCount":0,"standardAnswer":"确认双向收发并同步序列号","analysis":"解析","scoringRubric":[{"point":"确认双向收发能力","score":6.0,"keywords":["收发"]},{"point":"同步序列号","score":4.0,"keywords":["序列号"]}],"sourceAnchors":[]}
                  ]
                }
                """);
        return a;
    }

    private ExamAttemptAnswer makeAnswer(Long id, Long attemptId, Long qid, int order, String type, double maxScore, String ansJson, int answered) {
        ExamAttemptAnswer a = new ExamAttemptAnswer();
        a.setId(id);
        a.setAttemptId(attemptId);
        a.setQuestionId(qid);
        a.setOrderNo(order);
        a.setQuestionType(type);
        a.setMaxScore(BigDecimal.valueOf(maxScore));
        a.setUserAnswerJson(ansJson);
        a.setIsAnswered(answered);
        a.setIsFlagged(0);
        a.setNeedsManualReview(0);
        return a;
    }
}
