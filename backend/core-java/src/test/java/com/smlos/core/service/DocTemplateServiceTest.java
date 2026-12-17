package com.smlos.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.DocTemplateDtos;
import com.smlos.core.entity.KbDocTemplate;
import com.smlos.core.mapper.KbDocTemplateMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DocTemplateServiceTest {

    @Mock
    private KbDocTemplateMapper templateMapper;

    private DocTemplateService service;
    private AuthenticatedUser alice;
    private AuthenticatedUser bob;

    @BeforeEach
    void setUp() {
        service = new DocTemplateService(templateMapper, new ObjectMapper());
        alice = new AuthenticatedUser(1L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        bob = new AuthenticatedUser(2L, "bob", "USER", 2L, "j2", Instant.now().plusSeconds(3600));
    }

    @Test
    void listsAndFiltersSystemAndOwnUserTemplates() {
        KbDocTemplate sysTpl = new KbDocTemplate();
        sysTpl.setId(10006L);
        sysTpl.setScope("SYSTEM");
        sysTpl.setDocFormat("SPREADSHEET");
        sysTpl.setCategory("期末备考");
        sysTpl.setName("核心公式与定理速查表");
        sysTpl.setDescription("公式速查");
        sysTpl.setContentMarkdown("# 公式表");

        KbDocTemplate myTpl = new KbDocTemplate();
        myTpl.setId(20001L);
        myTpl.setScope("USER");
        myTpl.setOwnerUserId(1L);
        myTpl.setDocFormat("SPREADSHEET");
        myTpl.setCategory("我的模板");
        myTpl.setName("计网实验记录表");
        myTpl.setContentMarkdown("# 计网");

        when(templateMapper.selectList(any())).thenReturn(List.of(sysTpl, myTpl));

        List<DocTemplateDtos.DocTemplateItemDto> all = service.listTemplates(alice, "SPREADSHEET", null, null);
        assertThat(all).hasSize(2);
        assertThat(all.get(0).canDelete()).isFalse();
        assertThat(all.get(1).canDelete()).isTrue();

        List<DocTemplateDtos.DocTemplateItemDto> filtered = service.listTemplates(alice, "SPREADSHEET", null, "公式");
        assertThat(filtered).hasSize(1);
        assertThat(filtered.get(0).id()).isEqualTo("10006");
    }

    @Test
    void protectsSystemAndOtherUsersPrivateTemplates() {
        KbDocTemplate sysTpl = new KbDocTemplate();
        sysTpl.setId(10001L);
        sysTpl.setScope("SYSTEM");
        sysTpl.setDocFormat("RICH_TEXT");
        when(templateMapper.selectById(10001L)).thenReturn(sysTpl);

        assertThat(service.requireReadableTemplate(bob, 10001L)).isSameAs(sysTpl);
        assertThatThrownBy(() -> service.deleteUserTemplate(bob, 10001L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        KbDocTemplate alicePrivate = new KbDocTemplate();
        alicePrivate.setId(20001L);
        alicePrivate.setScope("USER");
        alicePrivate.setOwnerUserId(1L);
        alicePrivate.setDocFormat("SPREADSHEET");
        when(templateMapper.selectById(20001L)).thenReturn(alicePrivate);

        assertThatThrownBy(() -> service.requireReadableTemplate(bob, 20001L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.deleteUserTemplate(bob, 20001L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        service.deleteUserTemplate(alice, 20001L);
        verify(templateMapper).deleteById(20001L);
    }

    @Test
    void createsUserSpreadsheetTemplateWithStructuredJson() {
        doAnswer(inv -> {
            KbDocTemplate t = inv.getArgument(0);
            t.setId(20002L);
            return 1;
        }).when(templateMapper).insert(any(KbDocTemplate.class));
        when(templateMapper.selectById(20002L)).thenReturn(null);

        DocTemplateDtos.DocTemplateDetailDto created = service.createUserTemplate(
                alice,
                new DocTemplateDtos.CreateUserTemplateRequest(
                        "离散数学真值表",
                        "SPREADSHEET",
                        "数学",
                        "真值表模板",
                        "table",
                        Map.of("id", "wb-1", "sheets", Map.of()),
                        "| P | Q |\n| --- | --- |"
                )
        );
        assertThat(created.id()).isEqualTo("20002");
        assertThat(created.scope()).isEqualTo("USER");
        assertThat(created.docFormat()).isEqualTo("SPREADSHEET");
        assertThat(created.canDelete()).isTrue();
    }
}
