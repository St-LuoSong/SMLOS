package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.dto.ExamTemplateDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.ExamTemplateService;
import jakarta.validation.Valid;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/exam-templates")
public class ExamTemplateController {

    private final ExamTemplateService templateService;

    public ExamTemplateController(ExamTemplateService templateService) {
        this.templateService = templateService;
    }

    @GetMapping
    public ApiResponse<List<ExamTemplateDtos.ExamTemplateResponse>> listTemplates(
            @RequestParam(defaultValue = "ALL") String scope,
            @RequestParam(required = false) String examType,
            @RequestParam(required = false) String subjectTag,
            @RequestParam(required = false) String keyword
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(templateService.listTemplates(currentUser, scope, examType, subjectTag, keyword));
    }

    @GetMapping("/{templateId}")
    public ApiResponse<ExamTemplateDtos.ExamTemplateResponse> getDetail(@PathVariable Long templateId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(templateService.getTemplateDetail(currentUser, templateId));
    }

    @PostMapping(value = "/scan", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<ExamTemplateDtos.TemplateScanResponse> uploadAndScanSample(
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) String providerId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(templateService.uploadAndScanSample(currentUser, file, providerId));
    }

    @GetMapping("/draft-preview")
    public ResponseEntity<InputStreamResource> previewDraft(
            @RequestParam("key") String draftKey,
            @RequestParam(required = false) String filename
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        ExamTemplateService.PreviewStreamPayload payload =
                templateService.openDraftPreview(currentUser, draftKey, filename);
        return buildInlinePreviewResponse(payload);
    }

    @GetMapping("/{templateId}/source-preview")
    public ResponseEntity<InputStreamResource> previewTemplateSource(@PathVariable Long templateId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        ExamTemplateService.PreviewStreamPayload payload =
                templateService.openTemplateSourcePreview(currentUser, templateId);
        return buildInlinePreviewResponse(payload);
    }

    @PostMapping
    public ApiResponse<ExamTemplateDtos.ExamTemplateResponse> createTemplate(
            @Valid @RequestBody ExamTemplateDtos.SaveExamTemplateRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(templateService.createTemplate(currentUser, request));
    }

    @PutMapping("/{templateId}")
    public ApiResponse<ExamTemplateDtos.ExamTemplateResponse> updateTemplate(
            @PathVariable Long templateId,
            @Valid @RequestBody ExamTemplateDtos.SaveExamTemplateRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(templateService.updateTemplate(currentUser, templateId, request));
    }

    @DeleteMapping("/{templateId}")
    public ApiResponse<Map<String, Object>> deleteTemplate(@PathVariable Long templateId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        templateService.deleteTemplate(currentUser, templateId);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(templateId)));
    }

    @PostMapping("/{templateId}/generate")
    public ApiResponse<ExamDtos.PaperPreviewDetailResponse> generateFromTemplate(
            @PathVariable Long templateId,
            @Valid @RequestBody ExamTemplateDtos.GenerateFromTemplateRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(templateService.generatePaperFromTemplate(currentUser, templateId, request));
    }

    private ResponseEntity<InputStreamResource> buildInlinePreviewResponse(
            ExamTemplateService.PreviewStreamPayload payload
    ) {
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(payload.filename(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(payload.mediaType()))
                .body(new InputStreamResource(payload.stream()));
    }
}
