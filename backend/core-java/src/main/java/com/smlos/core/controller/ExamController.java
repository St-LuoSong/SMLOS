package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.dto.TaskDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.ExamService;
import jakarta.validation.Valid;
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

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class ExamController {

    private final ExamService examService;

    public ExamController(ExamService examService) {
        this.examService = examService;
    }

    @GetMapping("/exams")
    public ApiResponse<List<ExamDtos.PaperSummaryResponse>> listPapers(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long kbId,
            @RequestParam(defaultValue = "ALL") String status
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(examService.listPapers(currentUser, keyword, kbId, status));
    }

    @PostMapping("/exams/generate")
    public ApiResponse<ExamDtos.PaperPreviewDetailResponse> generatePaper(
            @Valid @RequestBody ExamDtos.GenerateExamRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(examService.generatePaper(currentUser, request));
    }

    @GetMapping("/exams/{paperId}")
    public ApiResponse<ExamDtos.PaperPreviewDetailResponse> getPaperPreview(@PathVariable Long paperId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(examService.getPaperPreview(currentUser, paperId));
    }

    @PatchMapping("/exams/{paperId}")
    public ApiResponse<ExamDtos.PaperSummaryResponse> updatePaperMeta(
            @PathVariable Long paperId,
            @Valid @RequestBody ExamDtos.UpdatePaperMetaRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(examService.updatePaperMeta(currentUser, paperId, request));
    }

    @PutMapping("/exams/{paperId}/questions/{questionId}")
    public ApiResponse<ExamDtos.PreviewQuestionResponse> updateQuestion(
            @PathVariable Long paperId,
            @PathVariable Long questionId,
            @Valid @RequestBody ExamDtos.UpdateQuestionRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(examService.updateQuestion(currentUser, paperId, questionId, request));
    }

    @PostMapping("/exams/{paperId}/questions/{questionId}/regenerate")
    public ApiResponse<ExamDtos.PreviewQuestionResponse> regenerateQuestion(
            @PathVariable Long paperId,
            @PathVariable Long questionId,
            @Valid @RequestBody ExamDtos.RegenerateQuestionRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(examService.regenerateQuestion(currentUser, paperId, questionId, request));
    }

    @DeleteMapping("/exams/{paperId}/questions/{questionId}")
    public ApiResponse<Map<String, Object>> deleteQuestion(
            @PathVariable Long paperId,
            @PathVariable Long questionId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        examService.deleteQuestion(currentUser, paperId, questionId);
        return ApiResponse.ok(Map.of("deleted", true, "questionId", String.valueOf(questionId)));
    }

    @PostMapping("/exams/{paperId}/publish")
    public ApiResponse<ExamDtos.PublishPaperResponse> publishPaper(@PathVariable Long paperId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(examService.publishPaper(currentUser, paperId));
    }

    @PostMapping("/exams/{paperId}/release-answers")
    public ApiResponse<Map<String, Object>> releasePaperAnswers(@PathVariable Long paperId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(examService.releasePaperAnswers(currentUser, paperId));
    }

    @PostMapping("/exams/{paperId}/export")
    public ApiResponse<TaskDtos.TaskResponse> exportPaper(
            @PathVariable Long paperId,
            @RequestBody(required = false) ExamDtos.ExportExamPaperRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(examService.exportPaper(currentUser, paperId, request));
    }

    @DeleteMapping("/exams/{paperId}")
    public ApiResponse<Map<String, Object>> deletePaper(@PathVariable Long paperId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        examService.deletePaper(currentUser, paperId);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(paperId)));
    }

    @GetMapping("/question-bank")
    public ApiResponse<List<ExamDtos.BankQuestionResponse>> listBankQuestions(
            @RequestParam(required = false) Long kbId,
            @RequestParam(required = false) String questionType,
            @RequestParam(required = false) String difficulty,
            @RequestParam(required = false) String keyword
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(examService.listBankQuestions(currentUser, kbId, questionType, difficulty, keyword));
    }

    @DeleteMapping("/question-bank/{bankQuestionId}")
    public ApiResponse<Map<String, Object>> deleteBankQuestion(@PathVariable Long bankQuestionId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        examService.deleteBankQuestion(currentUser, bankQuestionId);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(bankQuestionId)));
    }
}
