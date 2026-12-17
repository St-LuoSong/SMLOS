package com.smlos.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.dto.ExamTemplateDtos;
import com.smlos.core.entity.ExamTemplate;
import com.smlos.core.mapper.ExamTemplateMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExamTemplateServiceTest {

    @Mock
    private ExamTemplateMapper templateMapper;
    @Mock
    private MinioStorageService minioStorageService;
    @Mock
    private AiProviderService aiProviderService;
    @Mock
    private AiPythonClient aiPythonClient;
    @Mock
    private ExamService examService;

    private ObjectMapper objectMapper;
    private ExamTemplateService service;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        service = new ExamTemplateService(
                templateMapper,
                minioStorageService,
                aiProviderService,
                aiPythonClient,
                examService,
                objectMapper
        );
    }

    @Test
    void privateAndSystemTemplatePermissionsAreStrictlyEnforced() {
        AuthenticatedUser userA = new AuthenticatedUser(10L, "alice", "USER", 1L, "jti-a", Instant.now().plusSeconds(3600));
        AuthenticatedUser userB = new AuthenticatedUser(20L, "bob", "USER", 2L, "jti-b", Instant.now().plusSeconds(3600));

        ExamTemplate privateTpl = new ExamTemplate();
        privateTpl.setId(5001L);
        privateTpl.setScope("USER");
        privateTpl.setOwnerUserId(10L);
        privateTpl.setName("Alice 私有卷");
        privateTpl.setSectionsJson("[]");
        when(templateMapper.selectById(5001L)).thenReturn(privateTpl);

        BusinessException readDenied = assertThrows(
                BusinessException.class,
                () -> service.getTemplateDetail(userB, 5001L)
        );
        assertEquals(HttpStatus.FORBIDDEN, readDenied.getStatus());

        ExamTemplate sysTpl = new ExamTemplate();
        sysTpl.setId(20001L);
        sysTpl.setScope("SYSTEM");
        sysTpl.setName("系统内置卷");
        sysTpl.setSectionsJson("[]");
        when(templateMapper.selectById(20001L)).thenReturn(sysTpl);

        BusinessException delSystemDenied = assertThrows(
                BusinessException.class,
                () -> service.deleteTemplate(userA, 20001L)
        );
        assertEquals(HttpStatus.FORBIDDEN, delSystemDenied.getStatus());

        BusinessException badDraftKey = assertThrows(
                BusinessException.class,
                () -> service.openDraftPreview(userB, "exam-templates/10/secret.pdf", "secret.pdf")
        );
        assertEquals(HttpStatus.FORBIDDEN, badDraftKey.getStatus());
    }

    @Test
    void generatePaperFromTemplateMapsExactSectionsScoresAndDifficultyPreference() throws Exception {
        AuthenticatedUser user = new AuthenticatedUser(10L, "alice", "USER", 1L, "jti-a", Instant.now().plusSeconds(3600));

        ExamTemplate tpl = new ExamTemplate();
        tpl.setId(20002L);
        tpl.setScope("SYSTEM");
        tpl.setName("计算机机试标准卷");
        tpl.setExamType("机试编程卷");
        tpl.setDurationMinutes(120);
        tpl.setTotalScore(BigDecimal.valueOf(100.0));
        tpl.setUsageCount(2);
        tpl.setSectionsJson(objectMapper.writeValueAsString(List.of(
                new ExamTemplateDtos.TemplateSectionDto(1, "一、单选题", "SINGLE_CHOICE", "EASY", 10, 2.0, 20.0, "基础概念", List.of("样例单选")),
                new ExamTemplateDtos.TemplateSectionDto(2, "二、编程题", "PROGRAMMING", "MEDIUM", 2, 40.0, 80.0, "写出复杂度", List.of())
        )));
        tpl.setFormattingJson(objectMapper.writeValueAsString(
                new ExamTemplateDtos.FormattingConfigDto(true, true, "STRICT_ALL_ONLY", "STANDARD_ACADEMIC")
        ));
        when(templateMapper.selectById(20002L)).thenReturn(tpl);

        ExamDtos.PaperPreviewDetailResponse mockResp = mock(ExamDtos.PaperPreviewDetailResponse.class);
        when(examService.generatePaper(eq(user), any(ExamDtos.GenerateExamRequest.class))).thenReturn(mockResp);

        ExamTemplateDtos.GenerateFromTemplateRequest req = new ExamTemplateDtos.GenerateFromTemplateRequest(
                List.of("101", "102"),
                null,
                null,
                null,
                "CHALLENGE",
                "HYBRID",
                null,
                40,
                null,
                null,
                "重点考查图论与动态规划",
                true,
                null,
                null,
                null
        );

        service.generatePaperFromTemplate(user, 20002L, req);

        ArgumentCaptor<ExamDtos.GenerateExamRequest> captor = ArgumentCaptor.forClass(ExamDtos.GenerateExamRequest.class);
        verify(examService).generatePaper(eq(user), captor.capture());

        ExamDtos.GenerateExamRequest mapped = captor.getValue();
        assertEquals("20002", mapped.templateId());
        assertEquals(List.of("101", "102"), mapped.kbIds());
        assertEquals(120, mapped.durationMinutes());
        assertEquals("STRICT_ALL_ONLY", mapped.multiChoicePolicy());
        assertEquals(2, mapped.specs().size());

        // CHALLENGE shifts EASY -> MEDIUM, MEDIUM -> HARD
        assertEquals("SINGLE_CHOICE", mapped.specs().get(0).questionType());
        assertEquals("MEDIUM", mapped.specs().get(0).difficulty());
        assertEquals(10, mapped.specs().get(0).count());
        assertEquals(2.0, mapped.specs().get(0).score());
        assertEquals(1, mapped.specs().get(0).sectionNo());
        assertEquals("一、单选题", mapped.specs().get(0).sectionTitle());

        assertEquals("PROGRAMMING", mapped.specs().get(1).questionType());
        assertEquals("HARD", mapped.specs().get(1).difficulty());
        assertEquals(2, mapped.specs().get(1).count());
        assertEquals(40.0, mapped.specs().get(1).score());
        assertEquals(2, mapped.specs().get(1).sectionNo());

        assertTrue(mapped.customInstruction().contains("样例单选"));
        assertTrue(mapped.customInstruction().contains("图论与动态规划"));
        assertEquals(3, tpl.getUsageCount());
        verify(templateMapper).updateById(tpl);
    }
}
