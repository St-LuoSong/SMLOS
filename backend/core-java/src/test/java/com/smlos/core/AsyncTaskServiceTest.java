package com.smlos.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.dto.TaskDtos;
import com.smlos.core.entity.AsyncTask;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.AsyncTaskMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.service.AiProviderService;
import com.smlos.core.service.AiPythonClient;
import com.smlos.core.service.AsyncTaskService;
import com.smlos.core.service.SystemSettingService;
import com.smlos.core.service.TaskSseHub;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AsyncTaskServiceTest {

    @Mock
    private AsyncTaskMapper asyncTaskMapper;
    @Mock
    private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock
    private KbSourceFileMapper sourceFileMapper;
    @Mock
    private KbNodeMapper kbNodeMapper;
    @Mock
    private AiProviderService aiProviderService;
    @Mock
    private SystemSettingService systemSettingService;
    @Mock
    private AiPythonClient aiPythonClient;
    @Mock
    private ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    private TaskSseHub taskSseHub;
    private AsyncTaskService asyncTaskService;

    @BeforeEach
    void setUp() {
        taskSseHub = new TaskSseHub();
        asyncTaskService = new AsyncTaskService(
                asyncTaskMapper,
                knowledgeBaseMapper,
                sourceFileMapper,
                kbNodeMapper,
                aiProviderService,
                systemSettingService,
                aiPythonClient,
                taskSseHub,
                redisTemplateProvider,
                new ObjectMapper()
        );
    }

    @Test
    void callbackOnLargeDocumentMarksStage2AwaitingConfirmAndCreatesOutlineNodes() {
        AsyncTask task = new AsyncTask();
        task.setId(10L);
        task.setTaskUuid("uuid-large-doc");
        task.setUserId(101L);
        task.setKbId(301L);
        task.setStatus("RUNNING");
        task.setPayloadJson("{\"fileId\":\"501\",\"filename\":\"os_book.pdf\"}");

        KbSourceFile file = new KbSourceFile();
        file.setId(501L);
        file.setKbId(301L);
        file.setOriginalFilename("os_book.pdf");
        file.setStage1Status("INDEXING");
        file.setStage2Status("PENDING");

        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(301L);
        kb.setName("Operating Systems");

        when(asyncTaskMapper.selectOne(any())).thenReturn(task);
        when(asyncTaskMapper.selectById(10L)).thenReturn(task);
        when(sourceFileMapper.selectById(501L)).thenReturn(file);
        when(systemSettingService.getLargeDocPageThreshold()).thenReturn(50);
        when(kbNodeMapper.selectList(any())).thenReturn(List.of());
        when(knowledgeBaseMapper.selectByIds(any())).thenReturn(List.of(kb));

        TaskDtos.TaskCallbackRequest req = new TaskDtos.TaskCallbackRequest(
                "idem-1",
                "501",
                "COMPLETED",
                "COMPLETED",
                "已完成（可检索问答）",
                100,
                88,
                Map.of("chunk_count", 120),
                List.of(
                        new TaskDtos.OutlineNodePayload("第一章 操作系统引论", "介绍内核态与系统调用", 1, "第 1 页"),
                        new TaskDtos.OutlineNodePayload("第二章 进程管理", "介绍进程调度与死锁", 24, "第 24 页")
                ),
                null
        );

        Map<String, Object> result = asyncTaskService.handleTaskCallback("uuid-large-doc", req);
        assertThat(result.get("status")).isEqualTo("accepted");
        assertThat(file.getStage1Status()).isEqualTo("COMPLETED");
        assertThat(file.getPageCount()).isEqualTo(88);
        assertThat(file.getStage2Status()).isEqualTo("AWAITING_CONFIRM");
        // 1 文档根节点 + 2 章节子节点
        verify(kbNodeMapper, atLeast(3)).insert(any(KbNode.class));
    }

    @Test
    void cancelledTaskIgnoresStaleRunningCallback() {
        AsyncTask cancelled = new AsyncTask();
        cancelled.setId(11L);
        cancelled.setTaskUuid("uuid-cancelled");
        cancelled.setUserId(101L);
        cancelled.setStatus("CANCELLED");

        when(asyncTaskMapper.selectOne(any())).thenReturn(cancelled);

        TaskDtos.TaskCallbackRequest stale = new TaskDtos.TaskCallbackRequest(
                "idem-2", "501", "RUNNING", "PARSING", "解析中", 30, null, null, null, null
        );
        Map<String, Object> resp = asyncTaskService.handleTaskCallback("uuid-cancelled", stale);
        assertThat(resp.get("status")).isEqualTo("ignored_cancelled");
        verify(asyncTaskMapper, never()).updateById(any(AsyncTask.class));
    }

    @Test
    void cancelTaskMarksCancelledAndUpdatesFile() {
        AsyncTask running = new AsyncTask();
        running.setId(12L);
        running.setTaskUuid("uuid-running");
        running.setUserId(101L);
        running.setKbId(301L);
        running.setStatus("RUNNING");
        running.setPayloadJson("{\"fileId\":\"502\",\"filename\":\"notes.pdf\"}");

        KbSourceFile file = new KbSourceFile();
        file.setId(502L);
        file.setKbId(301L);
        file.setStage1Status("PARSING");

        when(asyncTaskMapper.selectOne(any())).thenReturn(running);
        when(asyncTaskMapper.selectById(12L)).thenReturn(running);
        when(sourceFileMapper.selectById(502L)).thenReturn(file);
        when(knowledgeBaseMapper.selectByIds(any())).thenReturn(List.of());

        AuthenticatedUser alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        TaskDtos.TaskResponse resp = asyncTaskService.cancelTask(alice, "uuid-running");

        assertThat(resp.status()).isEqualTo("CANCELLED");
        assertThat(file.getStage1Status()).isEqualTo("CANCELLED");
    }

    @Test
    void deleteTaskRemovesOwnedTaskAndRejectsOtherUsers() {
        AsyncTask task = new AsyncTask();
        task.setId(19L);
        task.setTaskUuid("uuid-del-1");
        task.setUserId(101L);
        task.setKbId(301L);
        task.setStatus("COMPLETED");

        when(asyncTaskMapper.selectOne(any())).thenReturn(task);

        AuthenticatedUser alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        AuthenticatedUser bob = new AuthenticatedUser(202L, "bob", "USER", 2L, "j2", Instant.now().plusSeconds(3600));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> asyncTaskService.deleteTask(bob, "uuid-del-1"))
                .hasMessageContaining("无权操作");

        asyncTaskService.deleteTask(alice, "uuid-del-1");
        org.mockito.Mockito.verify(asyncTaskMapper).deleteById(19L);
    }
}
