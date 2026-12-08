package com.smlos.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ExamAttemptDtos;
import com.smlos.core.entity.ExamAttempt;
import com.smlos.core.entity.ExamAttemptAnswer;
import com.smlos.core.entity.ExamPaper;
import com.smlos.core.entity.ExamPaperQuestion;
import com.smlos.core.mapper.ExamAttemptAnswerMapper;
import com.smlos.core.mapper.ExamAttemptMapper;
import com.smlos.core.mapper.ExamPaperMapper;
import com.smlos.core.mapper.ExamPaperQuestionMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ExamAttemptServiceTest {

    @Mock
    private ExamPaperMapper paperMapper;
    @Mock
    private ExamPaperQuestionMapper questionMapper;
    @Mock
    private ExamAttemptMapper attemptMapper;
    @Mock
    private ExamAttemptAnswerMapper answerMapper;
    @Mock
    private MinioStorageService minioStorageService;

    private ObjectMapper objectMapper;
    private MutableClock clock;
    private ExamAttemptService service;

    private final AuthenticatedUser owner = new AuthenticatedUser(1001L, "alice", "USER", 1L, "jti-1", Instant.now().plusSeconds(3600));
    private final AuthenticatedUser otherUser = new AuthenticatedUser(2002L, "bob", "USER", 2L, "jti-2", Instant.now().plusSeconds(3600));

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        clock = new MutableClock(Instant.parse("2026-12-08T10:00:00Z"), ZoneId.of("Asia/Shanghai"));
        service = new ExamAttemptService(
                paperMapper,
                questionMapper,
                attemptMapper,
                answerMapper,
                minioStorageService,
                objectMapper,
                clock
        );
    }

    @Test
    void startAttempt_mustNeverLeakStandardAnswerAnalysisOrRubricInSerializedJson() throws Exception {
        ExamPaper paper = publishedPaper(500L, owner.userId(), 30);
        ExamPaperQuestion q1 = new ExamPaperQuestion();
        q1.setId(601L);
        q1.setPaperId(500L);
        q1.setOrderNo(1);
        q1.setQuestionType("SINGLE_CHOICE");
        q1.setDifficulty("MEDIUM");
        q1.setScore(BigDecimal.valueOf(5.0));
        q1.setStem("TCP 拥塞控制中慢启动阈值通常记作什么？");
        q1.setOptionsJson("[{\"key\":\"A\",\"text\":\"cwnd\"},{\"key\":\"B\",\"text\":\"ssthresh\"}]");
        q1.setStandardAnswerJson("\"SECRET_STD_ANS_B\"");
        q1.setAnalysis("SECRET_ANALYSIS_MUST_NOT_LEAK");
        q1.setScoringRubricJson("[{\"point\":\"SECRET_RUBRIC_POINT\",\"score\":5.0,\"keywords\":[\"ssthresh\"]}]");
        q1.setSourceAnchorsJson("[{\"fileId\":\"9\",\"filename\":\"SECRET_ANCHOR.pdf\",\"pageNo\":12}]");

        ExamPaperQuestion q2 = new ExamPaperQuestion();
        q2.setId(602L);
        q2.setPaperId(500L);
        q2.setOrderNo(2);
        q2.setQuestionType("FILL_BLANK");
        q2.setDifficulty("EASY");
        q2.setScore(BigDecimal.valueOf(4.0));
        q2.setStem("HTTP 默认端口是 ____，HTTPS 默认端口是 ____。");
        q2.setStandardAnswerJson("[\"SECRET_80\",\"SECRET_443\"]");
        q2.setAnalysis("SECRET_FILL_ANALYSIS");

        List<ExamAttemptAnswer> savedAnswers = new ArrayList<>();
        AtomicLong seq = new AtomicLong(9000L);

        when(paperMapper.selectById(500L)).thenReturn(paper);
        when(attemptMapper.selectList(any())).thenReturn(List.of());
        when(questionMapper.selectList(any())).thenReturn(List.of(q1, q2));
        doAnswer(inv -> {
            ExamAttempt a = inv.getArgument(0);
            a.setId(7001L);
            return 1;
        }).when(attemptMapper).insert(any(ExamAttempt.class));
        doAnswer(inv -> {
            ExamAttemptAnswer ans = inv.getArgument(0);
            ans.setId(seq.incrementAndGet());
            savedAnswers.add(ans);
            return 1;
        }).when(answerMapper).insert(any(ExamAttemptAnswer.class));
        when(answerMapper.selectList(any())).thenReturn(savedAnswers);

        ExamAttemptDtos.TakingAttemptResponse resp = service.startOrResumeAttempt(owner, 500L);

        assertEquals("7001", resp.attemptId());
        assertEquals("IN_PROGRESS", resp.status());
        assertFalse(resp.resumed());
        assertEquals(2, resp.questions().size());
        assertEquals(2, resp.questions().get(1).blankCount());
        assertEquals(1800L, resp.remainingSeconds());

        String rawJson = objectMapper.writeValueAsString(resp);
        assertFalse(rawJson.contains("standardAnswer"), "DTO 不得包含 standardAnswer 字段");
        assertFalse(rawJson.contains("standard_answer"), "DTO 不得包含 standard_answer 字段");
        assertFalse(rawJson.contains("scoringRubric"), "DTO 不得包含 scoringRubric 字段");
        assertFalse(rawJson.contains("scoring_rubric"), "DTO 不得包含 scoring_rubric 字段");
        assertFalse(rawJson.contains("\"analysis\""), "DTO 不得包含 analysis 字段");
        assertFalse(rawJson.contains("sourceAnchors"), "DTO 不得包含 sourceAnchors 字段");
        assertFalse(rawJson.contains("SECRET_STD_ANS_B"), "严禁泄露标准答案内容");
        assertFalse(rawJson.contains("SECRET_ANALYSIS_MUST_NOT_LEAK"), "严禁泄露答案解析");
        assertFalse(rawJson.contains("SECRET_RUBRIC_POINT"), "严禁泄露评分点");
        assertFalse(rawJson.contains("SECRET_80"), "严禁泄露填空标准答案");
        assertFalse(rawJson.contains("SECRET_ANCHOR.pdf"), "考前不得泄露来源锚点");
    }

    @Test
    void timeoutAutoSubmit_andRejectEditsAfterSubmit() {
        ExamAttempt attempt = sampleAttempt(7002L, owner.userId(), LocalDateTime.now(clock).minusMinutes(20), LocalDateTime.now(clock).plusMinutes(10));
        ExamAttemptAnswer a1 = sampleAnswer(8001L, 7002L, 601L, "SINGLE_CHOICE");
        when(attemptMapper.selectById(7002L)).thenReturn(attempt);
        when(answerMapper.selectList(any())).thenReturn(List.of(a1));

        // 1. 正常保存答案与标记疑问
        ExamAttemptDtos.SaveAnswersResponse saveResp = service.saveAnswers(
                owner,
                7002L,
                new ExamAttemptDtos.SaveAnswersRequest(List.of(
                        new ExamAttemptDtos.AnswerSaveItem("601", "b", true)
                ))
        );
        assertEquals("IN_PROGRESS", saveResp.status());
        assertFalse(saveResp.autoSubmitted());
        assertEquals(1, saveResp.answeredCount());
        assertEquals(1, saveResp.flaggedCount());
        assertEquals(1, a1.getIsFlagged());
        assertEquals("\"B\"", a1.getUserAnswerJson());

        // 2. 推进服务端时钟超过 expiresAt，读取答题视图时触发自动交卷
        clock.advanceSeconds(700);
        ExamAttemptDtos.TakingAttemptResponse expiredView = service.getAttemptTakingView(owner, 7002L);
        assertEquals("SUBMITTED", expiredView.status());
        assertTrue(expiredView.autoSubmitted());
        assertEquals(0L, expiredView.remainingSeconds());
        assertEquals("PENDING", expiredView.gradingStatus());

        // 3. 已交卷后再保存必须返回 409 Conflict
        BusinessException ex = assertThrows(BusinessException.class, () -> service.saveAnswers(
                owner,
                7002L,
                new ExamAttemptDtos.SaveAnswersRequest(List.of(
                        new ExamAttemptDtos.AnswerSaveItem("601", "A", false)
                ))
        ));
        assertEquals(40940, ex.getCode());
    }

    @Test
    void draftPaperRejected_andCrossUserForbidden() {
        ExamPaper draft = publishedPaper(501L, owner.userId(), 60);
        draft.setStatus("DRAFT");
        when(paperMapper.selectById(501L)).thenReturn(draft);

        BusinessException draftEx = assertThrows(BusinessException.class, () -> service.startOrResumeAttempt(owner, 501L));
        assertEquals(40040, draftEx.getCode());

        BusinessException crossPaperEx = assertThrows(BusinessException.class, () -> service.startOrResumeAttempt(otherUser, 501L));
        assertEquals(40340, crossPaperEx.getCode());

        ExamAttempt attempt = sampleAttempt(7003L, owner.userId(), LocalDateTime.now(clock), LocalDateTime.now(clock).plusMinutes(30));
        when(attemptMapper.selectById(7003L)).thenReturn(attempt);

        BusinessException crossAttemptEx = assertThrows(BusinessException.class, () -> service.getAttemptTakingView(otherUser, 7003L));
        assertEquals(40341, crossAttemptEx.getCode());
    }

    private ExamPaper publishedPaper(Long id, Long userId, int durationMinutes) {
        ExamPaper p = new ExamPaper();
        p.setId(id);
        p.setUserId(userId);
        p.setKbId(300L);
        p.setTitle("计算机网络第四章自测卷");
        p.setStatus("PUBLISHED");
        p.setGenerationMode("HYBRID");
        p.setMultiChoicePolicy("HALF_ON_PARTIAL");
        p.setDurationMinutes(durationMinutes);
        p.setExamScope("PERSONAL");
        p.setAnswerReleasePolicy("IMMEDIATE_AFTER_SUBMIT");
        return p;
    }

    private ExamAttempt sampleAttempt(Long id, Long userId, LocalDateTime startedAt, LocalDateTime expiresAt) {
        ExamAttempt a = new ExamAttempt();
        a.setId(id);
        a.setPaperId(500L);
        a.setUserId(userId);
        a.setKbId(300L);
        a.setPaperTitle("自测卷");
        a.setMultiChoicePolicy("HALF_ON_PARTIAL");
        a.setStatus("IN_PROGRESS");
        a.setStartedAt(startedAt);
        a.setExpiresAt(expiresAt);
        a.setAutoSubmitted(0);
        a.setDurationMinutes(30);
        a.setQuestionCount(1);
        a.setAnsweredCount(0);
        a.setMaxScore(BigDecimal.valueOf(5.0));
        a.setGradingStatus("NOT_STARTED");
        a.setPaperSnapshotJson("{\"paperId\":\"500\",\"kbId\":\"300\",\"title\":\"自测卷\",\"multiChoicePolicy\":\"HALF_ON_PARTIAL\",\"durationMinutes\":30,\"totalScore\":5.0,\"questionCount\":1,\"questions\":[{\"questionId\":\"601\",\"orderNo\":1,\"questionType\":\"SINGLE_CHOICE\",\"difficulty\":\"MEDIUM\",\"score\":5.0,\"stem\":\"题干\",\"options\":[{\"key\":\"A\",\"text\":\"选项A\"},{\"key\":\"B\",\"text\":\"选项B\"}],\"blankCount\":0,\"standardAnswer\":\"B\",\"analysis\":\"绝密解析\",\"scoringRubric\":[]}]}");
        return a;
    }

    private ExamAttemptAnswer sampleAnswer(Long id, Long attemptId, Long questionId, String type) {
        ExamAttemptAnswer a = new ExamAttemptAnswer();
        a.setId(id);
        a.setAttemptId(attemptId);
        a.setQuestionId(questionId);
        a.setOrderNo(1);
        a.setQuestionType(type);
        a.setMaxScore(BigDecimal.valueOf(5.0));
        a.setIsAnswered(0);
        a.setIsFlagged(0);
        return a;
    }

    private static final class MutableClock extends Clock {
        private Instant current;
        private final ZoneId zone;

        MutableClock(Instant initial, ZoneId zone) {
            this.current = initial;
            this.zone = zone;
        }

        void advanceSeconds(long seconds) {
            this.current = this.current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() { return zone; }

        @Override
        public Clock withZone(ZoneId zone) { return new MutableClock(current, zone); }

        @Override
        public Instant instant() { return current; }
    }
}
