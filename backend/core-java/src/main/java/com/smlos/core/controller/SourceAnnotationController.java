package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.SourceAnnotationDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.SourceAnnotationService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/knowledge-bases/{kbId}/files/{fileId}")
public class SourceAnnotationController {

    private final SourceAnnotationService annotationService;

    public SourceAnnotationController(SourceAnnotationService annotationService) {
        this.annotationService = annotationService;
    }

    @GetMapping("/annotations")
    public ApiResponse<List<SourceAnnotationDtos.AnnotationResponse>> listAnnotations(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @RequestParam(required = false) Integer pageNo,
            @RequestParam(defaultValue = "all") String scope
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(annotationService.listAnnotations(currentUser, kbId, fileId, pageNo, scope));
    }

    @PostMapping("/annotations")
    public ApiResponse<SourceAnnotationDtos.AnnotationResponse> createAnnotation(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @Valid @RequestBody SourceAnnotationDtos.CreateAnnotationRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(annotationService.createAnnotation(currentUser, kbId, fileId, request));
    }

    @PatchMapping("/annotations/{annotationId}")
    public ApiResponse<SourceAnnotationDtos.AnnotationResponse> updateAnnotation(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @PathVariable Long annotationId,
            @Valid @RequestBody SourceAnnotationDtos.UpdateAnnotationRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(annotationService.updateAnnotation(currentUser, kbId, fileId, annotationId, request));
    }

    @DeleteMapping("/annotations/{annotationId}")
    public ApiResponse<Map<String, Object>> deleteAnnotation(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @PathVariable Long annotationId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        annotationService.deleteAnnotation(currentUser, kbId, fileId, annotationId);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(annotationId)));
    }

    @PostMapping("/preview-vision-explain")
    public ApiResponse<SourceAnnotationDtos.VisionCropExplainResponse> explainPreviewCrop(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @Valid @RequestBody SourceAnnotationDtos.VisionCropExplainRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(annotationService.explainPreviewCrop(currentUser, kbId, fileId, request));
    }
}
