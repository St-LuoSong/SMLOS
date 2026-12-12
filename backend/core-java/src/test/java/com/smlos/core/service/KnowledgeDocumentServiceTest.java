package com.smlos.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.KnowledgeDocumentDtos;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbNodeVersion;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.SysUser;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbNodeVersionMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KnowledgeDocumentServiceTest {

    @Mock
    private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock
    private KbNodeMapper kbNodeMapper;
    @Mock
    private KbNodeVersionMapper kbNodeVersionMapper;
    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private KnowledgeBaseService knowledgeBaseService;
    @Mock
    private AiProviderService aiProviderService;
    @Mock
    private MinioStorageService minioStorageService;
    @Mock
    private ObjectProvider<AiPythonClient> aiPythonClientProvider;
    @Mock
    private ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    @Mock
    private AiPythonClient aiPythonClient;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private KnowledgeDocumentService service;
    private AuthenticatedUser alice;
    private AuthenticatedUser bob;
    private KnowledgeBase kb;

    @BeforeEach
    void setUp() {
        service = new KnowledgeDocumentService(
                knowledgeBaseMapper,
                kbNodeMapper,
                kbNodeVersionMapper,
                sysUserMapper,
                knowledgeBaseService,
                aiProviderService,
                minioStorageService,
                aiPythonClientProvider,
                redisTemplateProvider,
                objectMapper
        );
        alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        bob = new AuthenticatedUser(202L, "bob", "USER", 2L, "j2", Instant.now().plusSeconds(3600));
        kb = new KnowledgeBase();
        kb.setId(301L);
        kb.setOwnerUserId(101L);
        kb.setName("高等数学");
    }

    @Test
    void saveNodeDocumentCreatesBaselineAndNewVersionAndSyncsVectors() throws Exception {
        KbNode node = makeNode(10L, "极限与连续", "旧内容", 1);
        KbNode updatedNode = makeNode(10L, "极限与连续（修订）", "洛必达法则与泰勒展开", 2);
        updatedNode.setContentJson("{\"type\":\"doc\",\"content\":[]}");

        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectOne(any())).thenReturn(node);
        when(kbNodeVersionMapper.selectCount(any())).thenReturn(0L, 2L);
        when(kbNodeMapper.updateById(any(KbNode.class))).thenReturn(1);
        when(kbNodeMapper.selectById(10L)).thenReturn(updatedNode);
        when(aiPythonClientProvider.getIfAvailable()).thenReturn(aiPythonClient);
        when(aiPythonClient.upsertNodeVectors(any()))
                .thenReturn(objectMapper.readTree("{\"indexed_chunks\":3,\"embedding_mode\":\"local_hybrid\"}"));
        when(knowledgeBaseService.parseSourceAnchors(any())).thenReturn(List.of());
        when(redisTemplateProvider.getIfAvailable()).thenReturn(null);
        SysUser u = new SysUser();
        u.setId(101L);
        u.setNickname("Alice");
        when(sysUserMapper.selectById(101L)).thenReturn(u);

        KnowledgeDocumentDtos.NodeDocumentResponse resp = service.saveNodeDocument(
                alice,
                301L,
                10L,
                new KnowledgeDocumentDtos.SaveNodeDocumentRequest(
                        "极限与连续（修订）",
                        "补充泰勒公式",
                        "洛必达法则与泰勒展开",
                        Map.of("type", "doc", "content", List.of()),
                        "补充核心公式推导",
                        1,
                        false
                )
        );

        assertThat(resp.version()).isEqualTo(2);
        assertThat(resp.indexedChunks()).isEqualTo(3);
        assertThat(resp.vectorSyncStatus()).isEqualTo("SYNCED");
        assertThat(resp.versionCount()).isEqualTo(2);

        ArgumentCaptor<KbNodeVersion> verCaptor = ArgumentCaptor.forClass(KbNodeVersion.class);
        verify(kbNodeVersionMapper, times(2)).insert(verCaptor.capture());
        assertThat(verCaptor.getAllValues().get(0).getChangeSummary()).contains("基线");
        assertThat(verCaptor.getAllValues().get(1).getChangeSummary()).isEqualTo("补充核心公式推导");
        verify(aiPythonClient).upsertNodeVectors(any());
    }

    @Test
    void saveNodeDocumentReturns409WithLatestSnapshotOnStaleVersion() {
        KbNode node = makeNode(10L, "最新版本标题", "最新正文", 4);
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectOne(any())).thenReturn(node);

        assertThatThrownBy(() -> service.saveNodeDocument(
                alice,
                301L,
                10L,
                new KnowledgeDocumentDtos.SaveNodeDocumentRequest("旧草稿", null, "过时内容", null, null, 2, false)
        ))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(be.getCode()).isEqualTo(40930);
                    assertThat(be.getData()).isInstanceOf(KnowledgeDocumentDtos.VersionConflictSnapshot.class);
                    KnowledgeDocumentDtos.VersionConflictSnapshot snap =
                            (KnowledgeDocumentDtos.VersionConflictSnapshot) be.getData();
                    assertThat(snap.latestVersion()).isEqualTo(4);
                    assertThat(snap.contentMarkdown()).isEqualTo("最新正文");
                });
    }

    @Test
    void restoreNodeVersionRestoresSnapshotAndReindexes() throws Exception {
        KbNode current = makeNode(10L, "版本 2", "新正文", 2);
        KbNode restored = makeNode(10L, "版本 1", "原始正文", 3);
        KbNodeVersion v1 = new KbNodeVersion();
        v1.setId(901L);
        v1.setKbId(301L);
        v1.setNodeId(10L);
        v1.setVersionNo(1);
        v1.setTitle("版本 1");
        v1.setContentMarkdown("原始正文");

        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectOne(any())).thenReturn(current);
        when(kbNodeVersionMapper.selectOne(any())).thenReturn(v1);
        when(kbNodeVersionMapper.selectCount(any())).thenReturn(2L, 3L);
        when(kbNodeMapper.updateById(any(KbNode.class))).thenReturn(1);
        when(kbNodeMapper.selectById(10L)).thenReturn(restored);
        when(aiPythonClientProvider.getIfAvailable()).thenReturn(aiPythonClient);
        when(aiPythonClient.upsertNodeVectors(any()))
                .thenReturn(objectMapper.readTree("{\"indexed_chunks\":1}"));
        when(knowledgeBaseService.parseSourceAnchors(any())).thenReturn(List.of());
        when(redisTemplateProvider.getIfAvailable()).thenReturn(null);

        KnowledgeDocumentDtos.NodeDocumentResponse resp = service.restoreNodeVersion(
                alice, 301L, 10L, 901L, new KnowledgeDocumentDtos.RestoreVersionRequest(2, null)
        );

        assertThat(resp.title()).isEqualTo("版本 1");
        assertThat(resp.version()).isEqualTo(3);
        assertThat(resp.vectorSyncStatus()).isEqualTo("SYNCED");
        verify(aiPythonClient).upsertNodeVectors(any());
    }

    @Test
    void uploadAndFetchImageValidatesTypePathTraversalAndOwnership() {
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(minioStorageService.getRawBucket()).thenReturn("smlos-raw-files");

        // 跨用户访问被 403 拦截
        assertThatThrownBy(() -> service.getNodeDocument(bob, 301L, 10L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // 非法图片后缀被 400 拦截
        MockMultipartFile exe = new MockMultipartFile("file", "bad.exe", "application/octet-stream", new byte[]{1, 2});
        assertThatThrownBy(() -> service.uploadKbImage(alice, 301L, exe))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("仅支持");

        // 合法 PNG 上传至 MinIO
        MockMultipartFile png = new MockMultipartFile("file", "diagram.png", "image/png", new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        KnowledgeDocumentDtos.KbImageUploadResponse uploaded = service.uploadKbImage(alice, 301L, png);
        assertThat(uploaded.url()).startsWith("/api/v1/knowledge-bases/301/images/");
        assertThat(uploaded.mimeType()).isEqualTo("image/png");
        verify(minioStorageService).uploadBytes(eq("smlos-raw-files"), eq(uploaded.imageKey()), any(), eq("image/png"));

        // 路径穿越被拦截
        assertThatThrownBy(() -> service.openKbImage(alice, 301L, "../../etc/passwd"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("非法");
    }

    @Test
    void openParsedAssetEnforcesOwnershipAndPreventsPathTraversal() {
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(minioStorageService.getRawBucket()).thenReturn("smlos-raw-files");
        when(minioStorageService.downloadStream("smlos-raw-files", "kb-assets/301/88/p1_fig1.png"))
                .thenReturn(new java.io.ByteArrayInputStream(new byte[]{1, 2, 3}));

        // 跨用户访问资产返回 403
        assertThatThrownBy(() -> service.openParsedAsset(bob, 301L, 88L, "p1_fig1.png"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // 路径穿越 / 非法扩展名返回 400
        assertThatThrownBy(() -> service.openParsedAsset(alice, 301L, 88L, "../secret.png"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("非法");
        assertThatThrownBy(() -> service.openParsedAsset(alice, 301L, 88L, "shell.sh"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("非法");

        // 所有者正常读取资产流
        KnowledgeDocumentService.DownloadedKbImage asset = service.openParsedAsset(alice, 301L, 88L, "p1_fig1.png");
        assertThat(asset.mimeType()).isEqualTo("image/png");
        assertThat(asset.imageId()).isEqualTo("p1_fig1.png");
        verify(minioStorageService).downloadStream("smlos-raw-files", "kb-assets/301/88/p1_fig1.png");
    }

    @Test
    void forceOverwriteCannotConvertSourceToNativeDocument() {
        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectOne(any())).thenReturn(new KbNode());
        var request = new KnowledgeDocumentDtos.SaveNodeDocumentRequest(
                "覆盖", null, "新内容", null, null, 1, true);

        assertThatThrownBy(() -> service.saveNodeDocument(alice, 301L, 10L, request))
                .isInstanceOf(BusinessException.class).hasMessageContaining("只读");
    }

    private KbNode makeNode(Long id, String title, String md, int version) {
        KbNode node = KbNode.newRichText(101L);
        node.setId(id);
        node.setKbId(301L);
        node.setParentId(0L);
        node.setNodeType("CONCEPT");
        node.setTitle(title);
        node.setContentMarkdown(md);
        node.setVersion(version);
        node.setLastModifiedBy(101L);
        return node;
    }
}
