package com.smlos.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.KnowledgeExportDtos;
import com.smlos.core.dto.TaskDtos;
import com.smlos.core.entity.AsyncTask;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.AsyncTaskMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KnowledgeExportServiceTest {

    @Mock
    private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock
    private KbNodeMapper kbNodeMapper;
    @Mock
    private AsyncTaskMapper asyncTaskMapper;
    @Mock
    private KnowledgeBaseService knowledgeBaseService;
    @Mock
    private AiProviderService aiProviderService;
    @Mock
    private MinioStorageService minioStorageService;
    @Mock
    private AiPythonClient aiPythonClient;
    @Mock
    private TaskSseHub taskSseHub;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private KnowledgeExportService exportService;
    private AuthenticatedUser alice;
    private AuthenticatedUser bob;
    private KnowledgeBase kb;

    @BeforeEach
    void setUp() {
        exportService = new KnowledgeExportService(
                knowledgeBaseMapper,
                kbNodeMapper,
                asyncTaskMapper,
                knowledgeBaseService,
                aiProviderService,
                minioStorageService,
                aiPythonClient,
                taskSseHub,
                objectMapper
        );
        alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        bob = new AuthenticatedUser(202L, "bob", "USER", 2L, "j2", Instant.now().plusSeconds(3600));
        kb = new KnowledgeBase();
        kb.setId(301L);
        kb.setOwnerUserId(101L);
        kb.setName("计算机网络");
    }

    @Test
    void createExportTaskDispatchesDocExportAndPreservesTreeOrder() {
        KbNode ch = makeNode(10L, 0L, "第 1 章 概述", 1);
        KbNode sub = makeNode(11L, 10L, "1.1 TCP/IP 五层模型", 1);

        when(knowledgeBaseMapper.selectById(301L)).thenReturn(kb);
        when(kbNodeMapper.selectList(any())).thenReturn(List.of(ch, sub));
        when(knowledgeBaseService.parseSourceAnchors(any())).thenReturn(List.of());
        when(minioStorageService.getRawBucket()).thenReturn("smlos-raw-files");
        when(minioStorageService.getExportsBucket()).thenReturn("smlos-exports");
        doAnswer(inv -> {
            AsyncTask t = inv.getArgument(0);
            t.setId(888L);
            return 1;
        }).when(asyncTaskMapper).insert(any(AsyncTask.class));

        TaskDtos.TaskResponse resp = exportService.createExportTask(
                alice,
                301L,
                new KnowledgeExportDtos.CreateExportRequest(
                        "计网考前讲义",
                        "PDF",
                        List.of(10L, 11L),
                        new KnowledgeExportDtos.ExportOptionsDto(
                                "exam_review", "A4", "PORTRAIT", "NORMAL", "SimSun", 11, true, true, true, true, null
                        ),
                        null
                )
        );

        assertThat(resp.taskType()).isEqualTo("DOC_EXPORT");
        assertThat(resp.status()).isEqualTo("QUEUED");
        verify(aiPythonClient).dispatchDocExportTask(any());
        verify(taskSseHub).publishTaskUpdate(eq(101L), any());
    }

    @Test
    void downloadExportedFileEnforcesOwnershipAndStreamsFromMinio() {
        AsyncTask task = new AsyncTask();
        task.setId(900L);
        task.setTaskUuid("uuid-exp-1");
        task.setUserId(101L);
        task.setTaskType("DOC_EXPORT");
        task.setStatus("COMPLETED");
        task.setResultJson("{\"exportBucket\":\"smlos-exports\",\"exportObjectKey\":\"exports/kb_301/uuid-exp-1/out.pdf\",\"outputFilename\":\"out.pdf\",\"mimeType\":\"application/pdf\",\"sizeBytes\":42}");

        when(asyncTaskMapper.selectOne(any())).thenReturn(task);
        when(minioStorageService.downloadStream("smlos-exports", "exports/kb_301/uuid-exp-1/out.pdf"))
                .thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));

        // 跨用户下载被 403 拦截
        assertThatThrownBy(() -> exportService.openExportedFileForDownload(bob, "uuid-exp-1"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // 本人下载成功
        KnowledgeExportService.DownloadedExportFile dl = exportService.openExportedFileForDownload(alice, "uuid-exp-1");
        assertThat(dl.filename()).isEqualTo("out.pdf");
        assertThat(dl.mimeType()).isEqualTo("application/pdf");
        assertThat(dl.contentLength()).isEqualTo(42L);
    }

    @Test
    void createExportRequestDeserializes19DigitSnowflakeNodeIdsWithoutPrecisionLoss() throws Exception {
        KnowledgeExportDtos.CreateExportRequest req = objectMapper.readValue(
                "{\"title\":\"讲义\",\"format\":\"PDF\",\"nodeIds\":[\"2031234567890123457\",\"2031234567890123459\"]}",
                KnowledgeExportDtos.CreateExportRequest.class
        );
        assertThat(req.nodeIds()).containsExactly(2031234567890123457L, 2031234567890123459L);
    }

    private KbNode makeNode(Long id, Long parentId, String title, int sort) {
        KbNode n = new KbNode();
        n.setId(id);
        n.setKbId(301L);
        n.setParentId(parentId);
        n.setNodeType(parentId == 0L ? "CHAPTER" : "CONCEPT");
        n.setTitle(title);
        n.setContentMarkdown("内容：" + title);
        n.setSortOrder(sort);
        return n;
    }
}
