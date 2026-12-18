package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.TaskDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.AsyncTaskService;
import com.smlos.core.service.KnowledgeExportService;
import com.smlos.core.service.TaskSseHub;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/v1")
public class AsyncTaskController {

    private final AsyncTaskService asyncTaskService;
    private final KnowledgeExportService knowledgeExportService;
    private final TaskSseHub taskSseHub;

    public AsyncTaskController(
            AsyncTaskService asyncTaskService,
            KnowledgeExportService knowledgeExportService,
            TaskSseHub taskSseHub
    ) {
        this.asyncTaskService = asyncTaskService;
        this.knowledgeExportService = knowledgeExportService;
        this.taskSseHub = taskSseHub;
    }

    @GetMapping("/tasks")
    public ApiResponse<List<TaskDtos.TaskResponse>> listTasks(
            @RequestParam(required = false) Long kbId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "50") int limit
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(asyncTaskService.listUserTasks(currentUser, kbId, status, limit));
    }

    @PostMapping("/knowledge-bases/{kbId}/files/{fileId}/parse")
    public ApiResponse<TaskDtos.TaskResponse> triggerParse(
            @PathVariable Long kbId,
            @PathVariable Long fileId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(asyncTaskService.triggerFileParse(currentUser, kbId, fileId));
    }

    @PostMapping("/knowledge-bases/{kbId}/files/{fileId}/stage2")
    public ApiResponse<TaskDtos.TaskResponse> triggerStage2(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @RequestBody(required = false) TaskDtos.Stage2TriggerRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(asyncTaskService.triggerFileStage2Deepening(currentUser, kbId, fileId, request));
    }

    @GetMapping("/knowledge-bases/{kbId}/files/{fileId}/vision-estimate")
    public ApiResponse<TaskDtos.VisionEnhanceEstimateResponse> estimateVisionEnhance(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @RequestParam(required = false) Integer pageStart,
            @RequestParam(required = false) Integer pageEnd,
            @RequestParam(required = false) Boolean onlyComplex,
            @RequestParam(required = false) Long providerId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(asyncTaskService.estimateFileVisionEnhance(
                currentUser, kbId, fileId, pageStart, pageEnd, onlyComplex, providerId
        ));
    }

    @PostMapping("/knowledge-bases/{kbId}/files/{fileId}/vision-enhance")
    public ApiResponse<TaskDtos.TaskResponse> triggerVisionEnhance(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @RequestBody(required = false) TaskDtos.VisionEnhanceTriggerRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(asyncTaskService.triggerFileVisionEnhance(currentUser, kbId, fileId, request));
    }

    @PostMapping("/tasks/{taskUuid}/retry")
    public ApiResponse<TaskDtos.TaskResponse> retryTask(@PathVariable String taskUuid) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(asyncTaskService.retryTask(currentUser, taskUuid));
    }

    @PostMapping("/tasks/{taskUuid}/cancel")
    public ApiResponse<TaskDtos.TaskResponse> cancelTask(@PathVariable String taskUuid) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(asyncTaskService.cancelTask(currentUser, taskUuid));
    }

    @DeleteMapping("/tasks/{taskUuid}")
    public ApiResponse<Void> deleteTask(@PathVariable String taskUuid) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        asyncTaskService.deleteTask(currentUser, taskUuid);
        return ApiResponse.ok(null);
    }

    @GetMapping("/tasks/{taskUuid}/export-download")
    public ResponseEntity<InputStreamResource> downloadExportedFile(@PathVariable String taskUuid) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        KnowledgeExportService.DownloadedExportFile file =
                knowledgeExportService.openExportedFileForDownload(currentUser, taskUuid);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(file.filename(), StandardCharsets.UTF_8)
                .build();
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(file.mimeType()));
        if (file.contentLength() >= 0) {
            builder.contentLength(file.contentLength());
        }
        return builder.body(new InputStreamResource(file.stream()));
    }

    @GetMapping(value = "/tasks/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamTasks() {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return taskSseHub.subscribe(currentUser.userId());
    }
}
