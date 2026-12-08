package com.smlos.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ChatDtos;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.entity.ChatSession;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.ChatMessageMapper;
import com.smlos.core.mapper.ChatSessionMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.service.AiProviderService;
import com.smlos.core.service.AiPythonClient;
import com.smlos.core.service.AsyncTaskService;
import com.smlos.core.service.ChatService;
import com.smlos.core.service.KnowledgeBaseService;
import com.smlos.core.service.MinioStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatAndOutlineServiceTest {

    @Mock
    private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock
    private KbSourceFileMapper sourceFileMapper;
    @Mock
    private KbNodeMapper kbNodeMapper;
    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private MinioStorageService minioStorageService;
    @Mock
    private ObjectProvider<AsyncTaskService> asyncTaskServiceProvider;
    @Mock
    private ObjectProvider<AiPythonClient> aiPythonClientProvider;
    @Mock
    private ChatSessionMapper chatSessionMapper;
    @Mock
    private ChatMessageMapper chatMessageMapper;
    @Mock
    private AiProviderService aiProviderService;
    @Mock
    private AiPythonClient aiPythonClient;

    private KnowledgeBaseService knowledgeBaseService;
    private ChatService chatService;
    private AuthenticatedUser alice;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        knowledgeBaseService = new KnowledgeBaseService(
                knowledgeBaseMapper,
                sourceFileMapper,
                kbNodeMapper,
                sysUserMapper,
                minioStorageService,
                asyncTaskServiceProvider,
                aiPythonClientProvider,
                objectMapper
        );
        chatService = new ChatService(
                chatSessionMapper,
                chatMessageMapper,
                knowledgeBaseMapper,
                kbNodeMapper,
                knowledgeBaseService,
                aiProviderService,
                aiPythonClient,
                objectMapper
        );
        alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "jti-1", Instant.now().plusSeconds(3600));
    }

    @Test
    void listKnowledgeBaseNodesBuildsHierarchyAndFiltersWithAncestors() {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(500L);
        kb.setOwnerUserId(101L);
        when(knowledgeBaseMapper.selectById(500L)).thenReturn(kb);

        KbNode root = new KbNode();
        root.setId(1L);
        root.setKbId(500L);
        root.setParentId(0L);
        root.setNodeType("CHAPTER");
        root.setTitle("计算机网络讲义.md");
        root.setSourceAnchorsJson("[{\"file_id\":\"88\",\"filename\":\"计算机网络讲义.md\",\"page_no\":1,\"location_label\":\"文档首页\"}]");

        KbNode child1 = new KbNode();
        child1.setId(2L);
        child1.setKbId(500L);
        child1.setParentId(1L);
        child1.setNodeType("CONCEPT");
        child1.setTitle("TCP 三次握手");
        child1.setSummary("SYN 与 ACK 握手建立可靠连接");
        child1.setSourceAnchorsJson("[{\"file_id\":\"88\",\"filename\":\"计算机网络讲义.md\",\"page_no\":4,\"location_label\":\"第 4 页\"}]");

        KbNode child2 = new KbNode();
        child2.setId(3L);
        child2.setKbId(500L);
        child2.setParentId(1L);
        child2.setNodeType("CONCEPT");
        child2.setTitle("HTTP 缓存机制");
        child2.setSummary("ETag 与 Cache-Control");

        when(kbNodeMapper.selectList(any())).thenReturn(List.of(root, child1, child2));

        KnowledgeBaseDtos.KbOutlineResponse full = knowledgeBaseService.listKnowledgeBaseNodes(alice, 500L, null);
        assertThat(full.totalNodes()).isEqualTo(3);
        assertThat(full.tree()).hasSize(1);
        assertThat(full.tree().get(0).children()).hasSize(2);
        assertThat(full.tree().get(0).children().get(0).sourceAnchors().get(0).pageNo()).isEqualTo(4);

        KnowledgeBaseDtos.KbOutlineResponse filtered = knowledgeBaseService.listKnowledgeBaseNodes(alice, 500L, "三次握手");
        assertThat(filtered.totalNodes()).isEqualTo(2);
        assertThat(filtered.tree()).hasSize(1);
        assertThat(filtered.tree().get(0).children()).hasSize(1);
        assertThat(filtered.tree().get(0).children().get(0).title()).isEqualTo("TCP 三次握手");
    }

    @Test
    void crossUserChatSessionAccessReturns403() {
        ChatSession bobSession = new ChatSession();
        bobSession.setId(900L);
        bobSession.setUserId(202L);
        when(chatSessionMapper.selectById(900L)).thenReturn(bobSession);

        assertThatThrownBy(() -> chatService.listMessages(alice, 900L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(be.getCode()).isEqualTo(40330);
                });

        assertThatThrownBy(() -> chatService.streamMessage(
                alice,
                900L,
                new ChatDtos.SendMessageRequest("hello", null, null, false, 6)
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                });
    }

    @Test
    void createSessionWithForeignKnowledgeBaseReturns403() {
        KnowledgeBase bobKb = new KnowledgeBase();
        bobKb.setId(777L);
        bobKb.setOwnerUserId(202L);
        when(knowledgeBaseMapper.selectById(777L)).thenReturn(bobKb);

        assertThatThrownBy(() -> chatService.createSession(
                alice,
                new ChatDtos.CreateSessionRequest("越权提问", null, "777", null, null, null, true)
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(be.getCode()).isEqualTo(40310);
                });
    }
}
