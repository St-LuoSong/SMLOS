package com.smlos.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.dto.KnowledgeNodeDtos;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KnowledgeNodeServiceTest {

    @Mock
    private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock
    private KbNodeMapper kbNodeMapper;
    @Mock
    private KnowledgeBaseService knowledgeBaseService;
    @Mock
    private AiProviderService aiProviderService;
    @Mock
    private ObjectProvider<AiPythonClient> aiPythonClientProvider;

    private KnowledgeNodeService nodeService;
    private AuthenticatedUser alice;
    private AuthenticatedUser bob;
    private KnowledgeBase kb;

    @BeforeEach
    void setUp() {
        nodeService = new KnowledgeNodeService(
                knowledgeBaseMapper,
                kbNodeMapper,
                knowledgeBaseService,
                aiProviderService,
                aiPythonClientProvider,
                new ObjectMapper()
        );
        alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        bob = new AuthenticatedUser(202L, "bob", "USER", 2L, "j2", Instant.now().plusSeconds(3600));
        kb = new KnowledgeBase();
        kb.setId(301L);
        kb.setOwnerUserId(101L);
        kb.setName("计算机网络");
    }

    @Test
    void updateNodeRejectsStaleOptimisticLockVersionAndCrossUser() {
        KbNode node = makeNode(10L, 0L, "第 1 章 概述", 3);
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectOne(any())).thenReturn(node);

        assertThatThrownBy(() -> nodeService.updateNode(
                bob, 301L, 10L, new KnowledgeNodeDtos.UpdateNodeRequest("篡改", null, null, null, 3)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无权操作");

        assertThatThrownBy(() -> nodeService.updateNode(
                alice, 301L, 10L, new KnowledgeNodeDtos.UpdateNodeRequest("新标题", null, null, null, 2)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("版本");
    }

    @Test
    void reorderRejectsDraggingParentIntoOwnDescendantCycle() {
        KbNode parent = makeNode(10L, 0L, "父章节", 1);
        KbNode child = makeNode(11L, 10L, "子知识点", 1);
        KbNode grandChild = makeNode(12L, 11L, "孙知识点", 1);

        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectOne(any())).thenReturn(parent);
        when(kbNodeMapper.selectList(any())).thenReturn(List.of(parent, child, grandChild));

        assertThatThrownBy(() -> nodeService.reorderNode(
                alice, 301L, new KnowledgeNodeDtos.ReorderNodeRequest(10L, 12L, 0)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("循环");
    }

    @Test
    void mergeNodesCombinesContentAnchorsAndDeletesAbsorbedNode() {
        KbNode n1 = makeNode(10L, 0L, "TCP 三次握手", 1);
        n1.setSummary("建立连接");
        n1.setContentMarkdown("SYN 与 ACK 握手过程");
        n1.setSourceAnchorsJson("[{\"file_id\":\"501\",\"filename\":\"net.pdf\",\"page_no\":12,\"location_label\":\"第 12 页\"}]");

        KbNode n2 = makeNode(11L, 0L, "TCP 四次挥手", 1);
        n2.setSummary("释放连接");
        n2.setContentMarkdown("FIN 与 TIME_WAIT 状态说明");
        n2.setSourceAnchorsJson("[{\"file_id\":\"501\",\"filename\":\"net.pdf\",\"page_no\":15,\"location_label\":\"第 15 页\"}]");

        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectOne(any())).thenReturn(n1, n2);
        when(kbNodeMapper.selectList(any())).thenReturn(List.of(n1, n2), List.of());
        when(kbNodeMapper.selectById(10L)).thenReturn(n1);
        when(knowledgeBaseService.parseSourceAnchors(any())).thenReturn(List.of());

        KnowledgeBaseDtos.KbNodeResponse merged = nodeService.mergeNodes(
                alice, 301L, new KnowledgeNodeDtos.MergeNodesRequest(List.of(10L, 11L), "TCP 连接管理全解", "CHAPTER")
        );

        assertThat(merged.title()).isEqualTo("TCP 连接管理全解");
        assertThat(n1.getContentMarkdown()).contains("SYN 与 ACK", "TIME_WAIT");
        assertThat(n1.getSourceAnchorsJson()).contains("第 12 页", "第 15 页");
        assertThat(n1.getIsUserEdited()).isEqualTo(1);
        verify(kbNodeMapper).deleteById(11L);
    }

    @Test
    void splitNodeAutoSplitsByMarkdownHeadings() {
        KbNode src = makeNode(20L, 0L, "路由协议汇总", 1);
        src.setContentMarkdown("## RIP 协议\n基于距离向量算法。\n\n## OSPF 协议\n基于链路状态与 Dijkstra 算法。");

        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectOne(any())).thenReturn(src);
        when(kbNodeMapper.selectList(any())).thenReturn(List.of());
        doAnswer(inv -> {
            KbNode n = inv.getArgument(0);
            n.setId(100L + (n.getSortOrder() != null ? n.getSortOrder() : 1));
            return 1;
        }).when(kbNodeMapper).insert(any(KbNode.class));
        when(knowledgeBaseService.parseSourceAnchors(any())).thenReturn(List.of());

        List<KnowledgeBaseDtos.KbNodeResponse> created = nodeService.splitNode(
                alice, 301L, 20L, new KnowledgeNodeDtos.SplitNodeRequest("CHILDREN", null)
        );

        assertThat(created).hasSize(2);
        assertThat(created.get(0).title()).isEqualTo("RIP 协议");
        assertThat(created.get(1).title()).isEqualTo("OSPF 协议");
        ArgumentCaptor<KbNode> cap = ArgumentCaptor.forClass(KbNode.class);
        verify(kbNodeMapper, atLeastOnce()).insert(cap.capture());
        assertThat(cap.getAllValues()).allSatisfy(n -> assertThat(n.getParentId()).isEqualTo(20L));
    }

    @Test
    void sourceNodeRejectsMutationEvenForOwner() {
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectOne(any())).thenReturn(new KbNode());

        assertThatThrownBy(() -> nodeService.deleteNode(alice, 301L, 10L, true))
                .isInstanceOf(BusinessException.class).hasMessageContaining("只读");
    }

    @Test
    void workgroupEditorCanOnlyDeleteSelfCreatedNativeNodes() {
        KbPermissionService perm = org.mockito.Mockito.mock(KbPermissionService.class);
        nodeService.setKbPermissionService(perm);
        AuthenticatedUser editor = new AuthenticatedUser(202L, "editor", "USER", 2L, "j2", Instant.now().plusSeconds(3600));

        KbNode otherNode = makeNode(30L, 0L, "他人创建的笔记", 1);
        otherNode.setCreatedBy(101L);
        KbNode ownNode = makeNode(31L, 0L, "自己创建的笔记", 1);
        ownNode.setCreatedBy(202L);

        when(perm.requireEditAccess(editor, 301L)).thenReturn(kb);
        when(perm.canDirectManageSourceFiles(editor, kb)).thenReturn(false);

        // Deleting someone else's native doc -> 403
        when(kbNodeMapper.selectOne(any())).thenReturn(otherNode);
        when(kbNodeMapper.selectList(any())).thenReturn(List.of(otherNode, ownNode));
        assertThatThrownBy(() -> nodeService.deleteNode(editor, 301L, 30L, true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("仅可直接删除本人创建");

        // Deleting own native doc -> succeeds
        when(kbNodeMapper.selectOne(any())).thenReturn(ownNode);
        KnowledgeNodeDtos.DeleteNodeResult res = nodeService.deleteNode(editor, 301L, 31L, true);
        assertThat(res.deletedCount()).isEqualTo(1);
        verify(kbNodeMapper).deleteById(31L);
    }

    @Test
    void createNodeSupportsSpreadsheetBlankAndTemplateInstantiation() {
        DocTemplateService tplService = org.mockito.Mockito.mock(DocTemplateService.class);
        nodeService.setDocTemplateService(tplService);
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectList(any())).thenReturn(List.of());
        when(knowledgeBaseService.parseSourceAnchors(any())).thenReturn(List.of());

        com.smlos.core.entity.KbDocTemplate tpl = new com.smlos.core.entity.KbDocTemplate();
        tpl.setId(10008L);
        tpl.setScope("SYSTEM");
        tpl.setDocFormat("SPREADSHEET");
        tpl.setContentJson("{\"id\":\"wb-exp\",\"sheets\":{\"s1\":{\"name\":\"实验数据\"}}}");
        tpl.setContentMarkdown("# 实验数据记录表");
        when(tplService.requireReadableTemplate(alice, 10008L)).thenReturn(tpl);

        ArgumentCaptor<KbNode> cap = ArgumentCaptor.forClass(KbNode.class);
        doAnswer(inv -> {
            KbNode n = inv.getArgument(0);
            n.setId(501L);
            return 1;
        }).when(kbNodeMapper).insert(cap.capture());
        when(kbNodeMapper.selectById(501L)).thenAnswer(inv -> cap.getValue());

        KnowledgeBaseDtos.KbNodeResponse resp = nodeService.createNode(
                alice,
                301L,
                new KnowledgeNodeDtos.CreateNodeRequest(
                        0L, "NOTE_DOC", "物理实验一记录", null, null, "SPREADSHEET", 10008L, null
                )
        );
        assertThat(resp.docFormat()).isEqualTo("SPREADSHEET");
        assertThat(resp.assetOrigin()).isEqualTo("NATIVE");
        assertThat(cap.getValue().getContentJson()).contains("wb-exp");
        assertThat(cap.getValue().getContentMarkdown()).contains("实验数据记录表");
    }

    @Test
    void createBlankMindmapFlowchartAndSlideDeckPopulatesValidDefaultJson() {
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectList(any())).thenReturn(List.of());
        when(knowledgeBaseService.parseSourceAnchors(any())).thenReturn(List.of());
        ArgumentCaptor<KbNode> cap = ArgumentCaptor.forClass(KbNode.class);
        long[] idSeq = {600L};
        doAnswer(inv -> {
            KbNode n = inv.getArgument(0);
            n.setId(++idSeq[0]);
            return 1;
        }).when(kbNodeMapper).insert(cap.capture());
        when(kbNodeMapper.selectById(any())).thenReturn(null);

        for (String fmt : List.of("MINDMAP", "FLOWCHART", "SLIDE_DECK")) {
            var resp = nodeService.createNode(
                    alice,
                    301L,
                    new KnowledgeNodeDtos.CreateNodeRequest(0L, "NOTE_DOC", "新建" + fmt, null, null, fmt, null, null)
            );
            assertThat(resp.docFormat()).isEqualTo(fmt);
            assertThat(resp.assetOrigin()).isEqualTo("NATIVE");
        }
        List<KbNode> inserted = cap.getAllValues();
        assertThat(inserted).hasSize(3);
        assertThat(inserted.get(0).getContentJson()).contains("logicalStructure").contains("root");
        assertThat(inserted.get(1).getContentJson()).contains("\"nodes\"").contains("\"edges\"");
        assertThat(inserted.get(2).getContentJson()).contains("\"slides\"").contains("16:9");
    }

    private KbNode makeNode(Long id, Long parentId, String title, int version) {
        KbNode n = KbNode.newRichText(101L);
        n.setId(id);
        n.setKbId(301L);
        n.setParentId(parentId);
        n.setNodeType("CHAPTER");
        n.setTitle(title);
        n.setVersion(version);
        n.setSortOrder(1);
        n.setSourceFileRemoved(0);
        return n;
    }
}
