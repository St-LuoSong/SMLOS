package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.ExamAttemptDtos;
import com.smlos.core.dto.ExamGradingDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.ExamAttemptService;
import com.smlos.core.service.ExamGradingService;
import jakarta.validation.Valid;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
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
@RequestMapping("/api/v1")
public class ExamAttemptController {

    private final ExamAttemptService attemptService;
    private final ExamGradingService gradingService;

    public ExamAttemptController(ExamAttemptService attemptService, ExamGradingService gradingService) {
        this.attemptService = attemptService;
        this.gradingService = gradingService;
    }

    @PostMapping("/exams/{paperId}/attempts/start")
    public ApiResponse<ExamAttemptDtos.TakingAttemptResponse> startOrResumeAttempt(@PathVariable Long paperId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(attemptService.startOrResumeAttempt(currentUser, paperId));
    }

    @GetMapping("/exam-attempts")
    public ApiResponse<List<ExamAttemptDtos.AttemptSummaryResponse>> listAttempts(
            @RequestParam(required = false) Long paperId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(attemptService.listAttempts(currentUser, paperId));
    }

    @GetMapping("/exam-attempts/{attemptId}")
    public ApiResponse<ExamAttemptDtos.TakingAttemptResponse> getAttemptTakingView(@PathVariable Long attemptId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(attemptService.getAttemptTakingView(currentUser, attemptId));
    }

    @PutMapping("/exam-attempts/{attemptId}/answers")
    public ApiResponse<ExamAttemptDtos.SaveAnswersResponse> saveAnswers(
            @PathVariable Long attemptId,
            @Valid @RequestBody ExamAttemptDtos.SaveAnswersRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(attemptService.saveAnswers(currentUser, attemptId, request));
    }

    @PostMapping("/exam-attempts/{attemptId}/submit")
    public ApiResponse<ExamAttemptDtos.SubmitAttemptResponse> submitAttempt(
            @PathVariable Long attemptId,
            @RequestBody(required = false) ExamAttemptDtos.SubmitAttemptRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        boolean autoSubmitted = request != null && Boolean.TRUE.equals(request.autoSubmitted());
        return ApiResponse.ok(attemptService.submitAttempt(currentUser, attemptId, autoSubmitted));
    }

    @PostMapping(value = "/exam-attempts/{attemptId}/questions/{questionId}/handwriting", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<ExamAttemptDtos.HandwritingUploadResponse> uploadHandwriting(
            @PathVariable Long attemptId,
            @PathVariable Long questionId,
            @RequestParam("file") MultipartFile file
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(attemptService.uploadHandwritingImage(currentUser, attemptId, questionId, file));
    }

    @GetMapping("/exam-attempts/{attemptId}/questions/{questionId}/handwriting")
    public ResponseEntity<InputStreamResource> getHandwriting(
            @PathVariable Long attemptId,
            @PathVariable Long questionId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        ExamAttemptService.HandwritingDownload dl = attemptService.openHandwritingImage(currentUser, attemptId, questionId);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(dl.contentType()));
        headers.set("X-Content-Type-Options", "nosniff");
        headers.setContentDisposition(ContentDisposition.inline().filename(dl.filename(), StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(new InputStreamResource(dl.stream()));
    }

    @DeleteMapping("/exam-attempts/{attemptId}/questions/{questionId}/handwriting")
    public ApiResponse<Map<String, Object>> deleteHandwriting(
            @PathVariable Long attemptId,
            @PathVariable Long questionId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        attemptService.deleteHandwritingImage(currentUser, attemptId, questionId);
        return ApiResponse.ok(Map.of("deleted", true, "questionId", String.valueOf(questionId)));
    }

    @PostMapping("/exam-attempts/{attemptId}/grade")
    public ApiResponse<ExamGradingDtos.AttemptGradingReportResponse> gradeAttempt(
            @PathVariable Long attemptId,
            @RequestBody(required = false) ExamGradingDtos.GradeAttemptRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(gradingService.gradeAttempt(currentUser, attemptId, request));
    }

    @GetMapping("/exam-attempts/{attemptId}/report")
    public ApiResponse<ExamGradingDtos.AttemptGradingReportResponse> getAttemptReport(
            @PathVariable Long attemptId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(gradingService.getAttemptReport(currentUser, attemptId));
    }

    @PatchMapping("/exam-attempts/{attemptId}/answers/{questionId}/score")
    public ApiResponse<ExamGradingDtos.AttemptGradingReportResponse> adjustQuestionScore(
            @PathVariable Long attemptId,
            @PathVariable Long questionId,
            @Valid @RequestBody ExamGradingDtos.AdjustScoreRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(gradingService.adjustQuestionScore(currentUser, attemptId, questionId, request));
    }
}
