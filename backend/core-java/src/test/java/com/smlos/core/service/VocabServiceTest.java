package com.smlos.core.service;

import com.smlos.core.common.BusinessException;
import com.smlos.core.entity.VocabBook;
import com.smlos.core.entity.VocabUserProgress;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.VocabBookMapper;
import com.smlos.core.mapper.VocabBookWordMapper;
import com.smlos.core.mapper.VocabReviewLogMapper;
import com.smlos.core.mapper.VocabUserPreferenceMapper;
import com.smlos.core.mapper.VocabUserProgressMapper;
import com.smlos.core.mapper.VocabWordMapper;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.service.vocab.FixedEbbinghausLadderStrategy;
import com.smlos.core.service.vocab.VocabScheduleStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VocabServiceTest {

    @Mock private VocabWordMapper wordMapper;
    @Mock private VocabBookMapper bookMapper;
    @Mock private VocabBookWordMapper bookWordMapper;
    @Mock private VocabUserProgressMapper progressMapper;
    @Mock private VocabReviewLogMapper reviewLogMapper;
    @Mock private VocabUserPreferenceMapper preferenceMapper;
    @Mock private KnowledgeBaseService knowledgeBaseService;
    @Mock private KbSourceFileMapper kbSourceFileMapper;
    @Mock private KbNodeMapper kbNodeMapper;
    @Mock private AiPythonClient aiPythonClient;
    @Mock private JdbcTemplate jdbcTemplate;

    private FixedEbbinghausLadderStrategy ladder;
    private VocabService vocabService;

    @BeforeEach
    void setUp() {
        ladder = new FixedEbbinghausLadderStrategy();
        vocabService = new VocabService(
                wordMapper, bookMapper, bookWordMapper, progressMapper,
                reviewLogMapper, preferenceMapper, knowledgeBaseService,
                kbSourceFileMapper, kbNodeMapper, aiPythonClient, jdbcTemplate,
                List.of(ladder)
        );
    }

    @Test
    void fixedEbbinghausLadderFollowsExact8StepIntervalsAndRequeuesOnForgot() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 17, 20, 0);

        // New word -> KNOW => stage 1 (30m), LEARNING, no requeue
        VocabScheduleStrategy.ScheduleResult r1 = ladder.schedule(null, "KNOW", now);
        assertEquals(1, r1.nextStage());
        assertEquals(30, r1.nextIntervalMinutes());
        assertEquals("LEARNING", r1.nextStatus());
        assertFalse(r1.requeueInSession());
        assertEquals(now.plusMinutes(30), r1.nextReviewAt());

        // Stage 5 -> KNOW => stage 6 (7 days = 10080m), MASTERED
        VocabUserProgress p5 = new VocabUserProgress();
        p5.setStatus("REVIEW");
        p5.setStage(5);
        p5.setEaseFactor(new BigDecimal("2.50"));
        p5.setRepetitions(5);
        p5.setLastReviewedAt(now.minusDays(4));
        VocabScheduleStrategy.ScheduleResult rMaster = ladder.schedule(p5, "KNOW", now);
        assertEquals(6, rMaster.nextStage());
        assertEquals(10080, rMaster.nextIntervalMinutes());
        assertEquals("MASTERED", rMaster.nextStatus());
        assertFalse(rMaster.requeueInSession());

        // Stage 6 -> FORGOT => reset to stage 0 (5m), LEARNING, lapses +1, requeueInSession=true, ease drops
        VocabUserProgress p6 = new VocabUserProgress();
        p6.setStatus("MASTERED");
        p6.setStage(6);
        p6.setEaseFactor(new BigDecimal("2.50"));
        p6.setRepetitions(6);
        p6.setLapses(0);
        p6.setLastReviewedAt(now.minusDays(7));
        VocabScheduleStrategy.ScheduleResult rForgot = ladder.schedule(p6, "FORGOT", now);
        assertEquals(0, rForgot.nextStage());
        assertEquals(5, rForgot.nextIntervalMinutes());
        assertEquals("LEARNING", rForgot.nextStatus());
        assertEquals(1, rForgot.nextLapses());
        assertTrue(rForgot.requeueInSession());
        assertEquals(new BigDecimal("2.30"), rForgot.nextEaseFactor());
    }

    @Test
    void parseExchangeIntoIndexHandlesInflectionsAndIrregularForms() {
        Map<String, String> idx = new HashMap<>();
        VocabService.parseExchangeIntoIndex("study", "d:studied/p:studied/i:studying/3:studies", idx);
        VocabService.parseExchangeIntoIndex("went", "0:go/1:p", idx);

        assertEquals("study", idx.get("studied"));
        assertEquals("study", idx.get("studying"));
        assertEquals("study", idx.get("studies"));
        assertEquals("go", idx.get("went"));
    }

    @Test
    void privateAndSystemBookPermissionsEnforce403() {
        AuthenticatedUser alice = new AuthenticatedUser(10L, "alice", "USER", 1L, "jti-1", Instant.now().plusSeconds(3600));
        AuthenticatedUser bob = new AuthenticatedUser(20L, "bob", "USER", 2L, "jti-2", Instant.now().plusSeconds(3600));

        VocabBook privateBook = new VocabBook();
        privateBook.setId(901L);
        privateBook.setScope("USER");
        privateBook.setOwnerUserId(10L);
        when(bookMapper.selectById(901L)).thenReturn(privateBook);

        BusinessException readDenied = assertThrows(BusinessException.class, () -> vocabService.requireReadableBook(bob, 901L));
        assertEquals(HttpStatus.FORBIDDEN, readDenied.getStatus());

        VocabBook sysBook = new VocabBook();
        sysBook.setId(1L);
        sysBook.setScope("SYSTEM");
        when(bookMapper.selectById(1L)).thenReturn(sysBook);

        BusinessException delSysDenied = assertThrows(BusinessException.class, () -> vocabService.deleteUserBook(alice, 1L));
        assertEquals(HttpStatus.FORBIDDEN, delSysDenied.getStatus());
    }
}
