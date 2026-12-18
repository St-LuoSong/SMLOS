package com.smlos.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.entity.ExamPaper;
import com.smlos.core.entity.ExamPaperQuestion;
import com.smlos.core.entity.KbQuestionBank;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.ExamPaperMapper;
import com.smlos.core.mapper.ExamPaperQuestionMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbQuestionBankMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.service.AiProviderService;
import com.smlos.core.service.AiPythonClient;
import com.smlos.core.service.ExamService;
import com.smlos.core.service.KnowledgeBaseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExamServiceTest {

    @Mock
    private ExamPaperMapper paperMapper;
    @Mock
    private ExamPaperQuestionMapper paperQuestionMapper;
    @Mock
    private KbQuestionBankMapper questionBankMapper;
    @Mock
    private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock
    private KbNodeMapper kbNodeMapper;
    @Mock
    private KnowledgeBaseService knowledgeBaseService;
    @Mock
    private AiProviderService aiProviderService;
    @Mock
    private AiPythonClient aiPythonClient;

    private ExamService examService;
    private AuthenticatedUser alice;

    @BeforeEach
    void setUp() {
        examService = new ExamService(
                paperMapper,
                paperQuestionMapper,
                questionBankMapper,
                knowledgeBaseMapper,
                kbNodeMapper,
                knowledgeBaseService,
                aiProviderService,
                aiPythonClient,
                new ObjectMapper()
        );
        alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "jti-1", Instant.now().plusSeconds(3600));
    }

    @Test
    void publishPaperArchivesOnlyUnlinkedQuestionsToBank() {
        ExamPaper paper = new ExamPaper();
        paper.setId(800L);
        paper.setUserId(101L);
        paper.setKbId(500L);
        paper.setTitle("计网模拟卷");
        paper.setStatus("DRAFT");
        paper.setGenerationMode("HYBRID");
        paper.setMultiChoicePolicy("HALF_ON_PARTIAL");
        paper.setTotalScore(BigDecimal.valueOf(15.0));
        paper.setQuestionCount(2);
        paper.setDurationMinutes(60);

        ExamPaperQuestion qAi = new ExamPaperQuestion();
        qAi.setId(1L);
        qAi.setPaperId(800L);
        qAi.setBankQuestionId(null);
        qAi.setQuestionType("SINGLE_CHOICE");
        qAi.setDifficulty("MEDIUM");
        qAi.setScore(BigDecimal.valueOf(5.0));
        qAi.setStem("AI 新题");
        qAi.setStandardAnswerJson("\"A\"");
        qAi.setSourceOrigin("AI_GENERATED");

        ExamPaperQuestion qBank = new ExamPaperQuestion();
        qBank.setId(2L);
        qBank.setPaperId(800L);
        qBank.setBankQuestionId(999L);
        qBank.setQuestionType("SHORT_ANSWER");
        qBank.setDifficulty("HARD");
        qBank.setScore(BigDecimal.valueOf(10.0));
        qBank.setStem("题库复用题");
        qBank.setStandardAnswerJson("\"答案\"");
        qBank.setSourceOrigin("QUESTION_BANK");

        when(paperMapper.selectById(800L)).thenReturn(paper);
        when(paperQuestionMapper.selectList(any())).thenReturn(List.of(qAi, qBank));
        doAnswer(inv -> {
            KbQuestionBank b = inv.getArgument(0);
            b.setId(7777L);
            return 1;
        }).when(questionBankMapper).insert(any(KbQuestionBank.class));

        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(500L);
        kb.setName("计算机网络");
        when(knowledgeBaseMapper.selectBatchIds(any())).thenReturn(List.of(kb));

        ExamDtos.PublishPaperResponse resp = examService.publishPaper(alice, 800L);
        assertThat(resp.newlyArchivedToBankCount()).isEqualTo(1);
        assertThat(resp.totalBankLinkedCount()).isEqualTo(2);
        assertThat(paper.getStatus()).isEqualTo("PUBLISHED");
        verify(questionBankMapper, times(1)).insert(any(KbQuestionBank.class));
        assertThat(qAi.getBankQuestionId()).isEqualTo(7777L);
    }

    @Test
    void crossUserPaperPreviewReturns403() {
        ExamPaper bobPaper = new ExamPaper();
        bobPaper.setId(901L);
        bobPaper.setUserId(202L);
        when(paperMapper.selectById(901L)).thenReturn(bobPaper);

        assertThatThrownBy(() -> examService.getPaperPreview(alice, 901L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(be.getCode()).isEqualTo(40340);
                });
    }

    @Test
    void generatePaperRejectsDeadlineBeforeOpenAt() {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(500L);
        kb.setOwnerUserId(101L);
        when(knowledgeBaseService.requireReadableKb(alice, 500L)).thenReturn(kb);

        LocalDateTime now = LocalDateTime.now();
        ExamDtos.GenerateExamRequest badReq = new ExamDtos.GenerateExamRequest(
                "500", "时间非法测试卷", null, List.of(), "AI_ONLY", "HALF_ON_PARTIAL",
                List.of(new ExamDtos.QuestionTypeSpecRequest("SINGLE_CHOICE", "EASY", 1, 5.0)),
                null, null, null, null,
                now.plusHours(2), now.plusHours(1), 60
        );

        assertThatThrownBy(() -> examService.generatePaper(alice, badReq))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(be.getCode()).isEqualTo(40071);
                });
    }

    @Test
    void exportPaperBlocksTeacherVariantForWorkgroupStudentAndStripsAnswersForStudentVariant() {
        com.smlos.core.mapper.AsyncTaskMapper taskMapper = org.mockito.Mockito.mock(com.smlos.core.mapper.AsyncTaskMapper.class);
        com.smlos.core.service.MinioStorageService minio = org.mockito.Mockito.mock(com.smlos.core.service.MinioStorageService.class);
        com.smlos.core.service.TaskSseHub sseHub = org.mockito.Mockito.mock(com.smlos.core.service.TaskSseHub.class);
        com.smlos.core.mapper.WorkgroupMemberMapper memberMapper = org.mockito.Mockito.mock(com.smlos.core.mapper.WorkgroupMemberMapper.class);
        examService.setExportDeps(taskMapper, minio, sseHub, memberMapper);

        AuthenticatedUser student = new AuthenticatedUser(202L, "bob", "USER", 1L, "jti-2", Instant.now().plusSeconds(3600));
        ExamPaper groupPaper = new ExamPaper();
        groupPaper.setId(950L);
        groupPaper.setUserId(101L);
        groupPaper.setKbId(500L);
        groupPaper.setTitle("期末统考卷");
        groupPaper.setStatus("PUBLISHED");
        groupPaper.setExamScope("GROUP");
        groupPaper.setTargetGroupId(700L);
        groupPaper.setDurationMinutes(90);
        groupPaper.setTotalScore(java.math.BigDecimal.valueOf(20.0));
        when(paperMapper.selectById(950L)).thenReturn(groupPaper);

        com.smlos.core.entity.WorkgroupMember viewerMember = new com.smlos.core.entity.WorkgroupMember();
        viewerMember.setGroupId(700L);
        viewerMember.setUserId(202L);
        viewerMember.setRole("VIEWER");
        when(memberMapper.selectOne(any())).thenReturn(viewerMember);

        // 1. 普通成员尝试导出教师答案版 -> 必须返回 403 (40345)
        assertThatThrownBy(() -> examService.exportPaper(
                student, 950L, new ExamDtos.ExportExamPaperRequest("PDF", "TEACHER", true)
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(be.getCode()).isEqualTo(40345);
                });

        // 2. 普通成员导出学生版 -> 成功派发且 payload 物理不含答案/解析/得分点
        ExamPaperQuestion progQ = new ExamPaperQuestion();
        progQ.setId(1001L);
        progQ.setPaperId(950L);
        progQ.setOrderNo(1);
        progQ.setSectionNo(1);
        progQ.setQuestionType("PROGRAMMING");
        progQ.setDifficulty("HARD");
        progQ.setScore(java.math.BigDecimal.valueOf(20.0));
        progQ.setStem("实现快速排序算法并分析复杂度");
        progQ.setStandardAnswerJson("\"SECRET_REF_CODE_QUICKSORT\"");
        progQ.setAnalysis("SECRET_ANALYSIS_TEXT");
        progQ.setScoringRubricJson("[{\"point\":\"SECRET_RUBRIC\",\"score\":20}]");
        when(paperQuestionMapper.selectList(any())).thenReturn(List.of(progQ));
        when(knowledgeBaseMapper.selectBatchIds(any())).thenReturn(List.of());
        when(minio.getRawBucket()).thenReturn("smlos-raw-files");
        when(minio.getExportsBucket()).thenReturn("smlos-exports");
        when(taskMapper.insert(any(com.smlos.core.entity.AsyncTask.class))).thenReturn(1);

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Map<String, Object>> dispatchCap =
                org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
        examService.exportPaper(student, 950L, new ExamDtos.ExportExamPaperRequest("DOCX", "STUDENT", true));
        verify(aiPythonClient).dispatchDocExportTask(dispatchCap.capture());

        String serialized = dispatchCap.getValue().toString();
        assertThat(serialized).contains("实现快速排序算法");
        assertThat(serialized).doesNotContain("SECRET_REF_CODE_QUICKSORT");
        assertThat(serialized).doesNotContain("SECRET_ANALYSIS_TEXT");
        assertThat(serialized).doesNotContain("SECRET_RUBRIC");
    }

    @Test
    void groupExamPublishDoesNotLeakToSharedQuestionBank() {
        ExamPaper groupPaper = new ExamPaper();
        groupPaper.setId(960L);
        groupPaper.setUserId(101L);
        groupPaper.setKbId(500L);
        groupPaper.setTitle("工作组期末统考");
        groupPaper.setStatus("DRAFT");
        groupPaper.setExamScope("GROUP");
        groupPaper.setTargetGroupId(700L);
        groupPaper.setAnswerReleasePolicy("MANUAL");
        groupPaper.setGenerationMode("AI_ONLY");
        groupPaper.setMultiChoicePolicy("HALF_ON_PARTIAL");
        groupPaper.setTotalScore(BigDecimal.valueOf(10.0));
        groupPaper.setQuestionCount(1);
        groupPaper.setDurationMinutes(60);

        ExamPaperQuestion qAi = new ExamPaperQuestion();
        qAi.setId(11L);
        qAi.setPaperId(960L);
        qAi.setBankQuestionId(null);
        qAi.setQuestionType("SINGLE_CHOICE");
        qAi.setDifficulty("MEDIUM");
        qAi.setScore(BigDecimal.valueOf(10.0));
        qAi.setStem("统考保密题目");
        qAi.setStandardAnswerJson("\"SECRET_A\"");
        qAi.setSourceOrigin("AI_GENERATED");

        when(paperMapper.selectById(960L)).thenReturn(groupPaper);
        when(paperQuestionMapper.selectList(any())).thenReturn(List.of(qAi));
        when(knowledgeBaseMapper.selectBatchIds(any())).thenReturn(List.of());

        ExamDtos.PublishPaperResponse resp = examService.publishPaper(alice, 960L);
        assertThat(resp.newlyArchivedToBankCount()).isZero();
        verify(questionBankMapper, times(0)).insert(any(KbQuestionBank.class));
    }

    @Test
    void studentCannotExportBeforeOpenAtAndAdminCanReleaseManualAnswers() {
        com.smlos.core.mapper.AsyncTaskMapper taskMapper = org.mockito.Mockito.mock(com.smlos.core.mapper.AsyncTaskMapper.class);
        com.smlos.core.service.MinioStorageService minio = org.mockito.Mockito.mock(com.smlos.core.service.MinioStorageService.class);
        com.smlos.core.service.TaskSseHub sseHub = org.mockito.Mockito.mock(com.smlos.core.service.TaskSseHub.class);
        com.smlos.core.mapper.WorkgroupMemberMapper memberMapper = org.mockito.Mockito.mock(com.smlos.core.mapper.WorkgroupMemberMapper.class);
        com.smlos.core.mapper.ExamAttemptMapper attemptMapper = org.mockito.Mockito.mock(com.smlos.core.mapper.ExamAttemptMapper.class);
        examService.setExportDeps(taskMapper, minio, sseHub, memberMapper);
        examService.setExamAttemptMapper(attemptMapper);

        AuthenticatedUser student = new AuthenticatedUser(202L, "bob", "USER", 1L, "jti-2", Instant.now().plusSeconds(3600));
        ExamPaper futurePaper = new ExamPaper();
        futurePaper.setId(970L);
        futurePaper.setUserId(101L);
        futurePaper.setKbId(500L);
        futurePaper.setTitle("未来开考统考卷");
        futurePaper.setStatus("PUBLISHED");
        futurePaper.setExamScope("GROUP");
        futurePaper.setTargetGroupId(700L);
        futurePaper.setAnswerReleasePolicy("MANUAL");
        futurePaper.setOpenAt(LocalDateTime.now().plusHours(2));
        when(paperMapper.selectById(970L)).thenReturn(futurePaper);

        com.smlos.core.entity.WorkgroupMember viewer = new com.smlos.core.entity.WorkgroupMember();
        viewer.setGroupId(700L);
        viewer.setUserId(202L);
        viewer.setRole("VIEWER");
        when(memberMapper.selectOne(any())).thenReturn(viewer);

        // 1. 开考前普通成员导出学生版 -> 必须 403 (40347)
        assertThatThrownBy(() -> examService.exportPaper(
                student, 970L, new ExamDtos.ExportExamPaperRequest("PDF", "STUDENT", true)
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(be.getCode()).isEqualTo(40347);
                });

        // 2. 普通成员无权手动公布答案 -> 403 (40345)
        assertThatThrownBy(() -> examService.releasePaperAnswers(student, 970L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(40345));

        // 3. 出卷人手动公布答案 -> 解锁试卷及全部 MANUAL 答卷
        com.smlos.core.entity.ExamAttempt lockedAttempt = new com.smlos.core.entity.ExamAttempt();
        lockedAttempt.setId(3001L);
        lockedAttempt.setPaperId(970L);
        lockedAttempt.setAnswerReleasePolicy("MANUAL");
        when(attemptMapper.selectList(any())).thenReturn(List.of(lockedAttempt));

        java.util.Map<String, Object> released = examService.releasePaperAnswers(alice, 970L);
        assertThat(released.get("answerReleasePolicy")).isEqualTo("IMMEDIATE_AFTER_SUBMIT");
        assertThat(released.get("unlockedAttempts")).isEqualTo(1);
        assertThat(futurePaper.getAnswerReleasePolicy()).isEqualTo("IMMEDIATE_AFTER_SUBMIT");
        assertThat(lockedAttempt.getAnswerReleasePolicy()).isEqualTo("IMMEDIATE_AFTER_SUBMIT");
        verify(attemptMapper).updateById(lockedAttempt);
    }
}
