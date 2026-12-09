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
        when(knowledgeBaseMapper.selectById(500L)).thenReturn(kb);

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
}
