package com.smlos.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.MistakeDtos;
import com.smlos.core.entity.ChatSession;
import com.smlos.core.entity.ExamAttempt;
import com.smlos.core.entity.MistakeBookEntry;
import com.smlos.core.mapper.ChatSessionMapper;
import com.smlos.core.mapper.ExamAttemptAnswerMapper;
import com.smlos.core.mapper.ExamAttemptMapper;
import com.smlos.core.mapper.ExamPaperMapper;
import com.smlos.core.mapper.ExamPaperQuestionMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.MistakeBookMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MistakeBookServiceTest {

    @Mock private MistakeBookMapper mistakeBookMapper;
    @Mock private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock private KbNodeMapper kbNodeMapper;
    @Mock private ExamPaperMapper paperMapper;
    @Mock private ExamPaperQuestionMapper paperQuestionMapper;
    @Mock private ExamAttemptMapper attemptMapper;
    @Mock private ExamAttemptAnswerMapper attemptAnswerMapper;
    @Mock private ExamAttemptService examAttemptService;
    @Mock private ChatSessionMapper chatSessionMapper;

    private MistakeBookService service;
    private final AuthenticatedUser owner = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
    private final AuthenticatedUser intruder = new AuthenticatedUser(202L, "bob", "USER", 2L, "j2", Instant.now().plusSeconds(3600));

    @BeforeEach
    void setUp() {
        ObjectMapper om = new ObjectMapper().registerModule(new JavaTimeModule());
        service = new MistakeBookService(
                mistakeBookMapper,
                knowledgeBaseMapper,
                kbNodeMapper,
                paperMapper,
                paperQuestionMapper,
                attemptMapper,
                attemptAnswerMapper,
                examAttemptService,
                chatSessionMapper,
                om
        );
    }

    @Test
    void practiceMistake_objectiveCorrectPromotesMastery_andCrossUserForbidden() {
        MistakeBookEntry entry = sampleEntry(5001L, owner.userId(), "UNMASTERED");
        when(mistakeBookMapper.selectById(5001L)).thenReturn(entry);

        // 跨用户访问必须 403
        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.practiceMistake(intruder, 5001L, new MistakeDtos.PracticeMistakeRequest("B", null))
        );
        assertEquals(40350, ex.getCode());

        // 第一次做对：UNMASTERED -> REVIEWING
        MistakeDtos.PracticeMistakeResponse r1 = service.practiceMistake(
                owner, 5001L, new MistakeDtos.PracticeMistakeRequest("B", null)
        );
        assertEquals(1, r1.isCorrect());
        assertEquals("REVIEWING", r1.masteryStatus());
        assertEquals(1, r1.practiceCount());

        // 第二次做对：REVIEWING -> MASTERED
        MistakeDtos.PracticeMistakeResponse r2 = service.practiceMistake(
                owner, 5001L, new MistakeDtos.PracticeMistakeRequest("B", null)
        );
        assertEquals("MASTERED", r2.masteryStatus());
        assertEquals(2, r2.practiceCount());
    }

    @Test
    void aiDiagnose_blocksInProgressAttempt_andCreatesExamQuestionChatSession() {
        ExamAttempt inProgress = new ExamAttempt();
        inProgress.setId(8001L);
        inProgress.setUserId(owner.userId());
        inProgress.setStatus("IN_PROGRESS");
        when(attemptMapper.selectById(8001L)).thenReturn(inProgress);

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.createAiDiagnoseFromAttemptQuestion(owner, 8001L, 601L)
        );
        assertEquals(40343, ex.getCode());

        MistakeBookEntry entry = sampleEntry(5002L, owner.userId(), "UNMASTERED");
        when(mistakeBookMapper.selectById(5002L)).thenReturn(entry);
        doAnswer(inv -> {
            ChatSession cs = inv.getArgument(0);
            cs.setId(99001L);
            return 1;
        }).when(chatSessionMapper).insert(any(ChatSession.class));

        MistakeDtos.AiDiagnoseSessionResponse resp = service.createAiDiagnoseFromMistake(owner, 5002L);
        assertEquals("99001", resp.sessionId());
        assertTrue(resp.title().startsWith("错题诊断 · "));
        assertTrue(resp.initialPrompt().contains("TCP 慢启动阈值"));
        assertTrue(resp.initialPrompt().contains("ssthresh"));
    }

    private MistakeBookEntry sampleEntry(Long id, Long userId, String status) {
        MistakeBookEntry e = new MistakeBookEntry();
        e.setId(id);
        e.setUserId(userId);
        e.setKbId(300L);
        e.setPaperId(400L);
        e.setAttemptId(700L);
        e.setQuestionId(601L);
        e.setQuestionType("SINGLE_CHOICE");
        e.setDifficulty("MEDIUM");
        e.setMasteryStatus(status);
        e.setWrongCount(1);
        e.setPracticeCount(0);
        e.setLastScore(BigDecimal.ZERO);
        e.setMaxScore(BigDecimal.valueOf(5.0));
        e.setLastUserAnswerJson("\"A\"");
        e.setQuestionSnapshotJson("""
                {
                  "questionId":"601","orderNo":1,"questionType":"SINGLE_CHOICE","difficulty":"MEDIUM","score":5.0,
                  "stem":"TCP 慢启动阈值记作什么？",
                  "options":[{"key":"A","text":"cwnd"},{"key":"B","text":"ssthresh"}],
                  "blankCount":0,"standardAnswer":"B","analysis":"慢启动阈值记作 ssthresh",
                  "scoringRubric":[],"knowledgeNodeIds":[],"sourceAnchors":[]
                }
                """);
        e.setKnowledgeNodeIdsJson("[]");
        return e;
    }
}
