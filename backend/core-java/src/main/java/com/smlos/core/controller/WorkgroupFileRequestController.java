package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.WorkgroupFileRequestDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.WorkgroupFileRequestService;
import jakarta.validation.Valid;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/v1/workgroups/{groupId}/file-requests")
public class WorkgroupFileRequestController {

    private final WorkgroupFileRequestService fileRequestService;

    public WorkgroupFileRequestController(WorkgroupFileRequestService fileRequestService) {
        this.fileRequestService = fileRequestService;
    }

    @GetMapping
    public ApiResponse<List<WorkgroupFileRequestDtos.FileChangeRequestItemDto>> listRequests(
            @PathVariable Long groupId,
            @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(required = false) Long kbId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(fileRequestService.listRequests(currentUser, groupId, status, kbId));
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<WorkgroupFileRequestDtos.FileChangeRequestItemDto> submitUpload(
            @PathVariable Long groupId,
            @RequestParam("kbId") Long kbId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) String reason,
            @RequestParam(defaultValue = "true") boolean autoStage2
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(fileRequestService.submitUploadRequest(currentUser, groupId, kbId, file, reason, autoStage2));
    }

    @PostMapping("/delete")
    public ApiResponse<WorkgroupFileRequestDtos.FileChangeRequestItemDto> submitDelete(
            @PathVariable Long groupId,
            @Valid @RequestBody WorkgroupFileRequestDtos.SubmitDeleteFileRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(fileRequestService.submitDeleteRequest(currentUser, groupId, request));
    }

    @GetMapping("/{requestId}/preview")
    public ResponseEntity<InputStreamResource> previewRequest(
            @PathVariable Long groupId,
            @PathVariable Long requestId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        WorkgroupFileRequestService.PreviewPayload payload =
                fileRequestService.openRequestPreview(currentUser, groupId, requestId);
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(payload.filename(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(payload.mediaType()))
                .body(new InputStreamResource(payload.stream()));
    }

    @PostMapping("/{requestId}/approve")
    public ApiResponse<WorkgroupFileRequestDtos.FileChangeRequestItemDto> approve(
            @PathVariable Long groupId,
            @PathVariable Long requestId,
            @Valid @RequestBody(required = false) WorkgroupFileRequestDtos.ReviewDecisionRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        String comment = request != null ? request.comment() : null;
        return ApiResponse.ok(fileRequestService.approveRequest(currentUser, groupId, requestId, comment));
    }

    @PostMapping("/{requestId}/reject")
    public ApiResponse<WorkgroupFileRequestDtos.FileChangeRequestItemDto> reject(
            @PathVariable Long groupId,
            @PathVariable Long requestId,
            @Valid @RequestBody(required = false) WorkgroupFileRequestDtos.ReviewDecisionRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        String comment = request != null ? request.comment() : null;
        return ApiResponse.ok(fileRequestService.rejectRequest(currentUser, groupId, requestId, comment));
    }

    @PostMapping("/{requestId}/withdraw")
    public ApiResponse<WorkgroupFileRequestDtos.FileChangeRequestItemDto> withdraw(
            @PathVariable Long groupId,
            @PathVariable Long requestId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(fileRequestService.withdrawRequest(currentUser, groupId, requestId));
    }
}
