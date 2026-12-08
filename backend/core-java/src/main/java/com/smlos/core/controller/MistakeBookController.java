package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.MistakeDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.MistakeBookService;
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
@RequestMapping("/api/v1")
public class MistakeBookController {

    private final MistakeBookService mistakeBookService;

    public MistakeBookController(MistakeBookService mistakeBookService) {
        this.mistakeBookService = mistakeBookService;
    }

    @GetMapping("/mistakes")
    public ApiResponse<List<MistakeDtos.MistakeEntryResponse>> listMistakes(
            @RequestParam(required = false) Long kbId,
            @RequestParam(required = false) String kbNodeId,
            @RequestParam(required = false) String questionType,
            @RequestParam(required = false) String difficulty,
            @RequestParam(defaultValue = "ALL") String masteryStatus,
            @RequestParam(required = false) String keyword
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(mistakeBookService.listMistakes(
                currentUser, kbId, kbNodeId, questionType, difficulty, masteryStatus, keyword
        ));
    }

    @GetMapping("/mistakes/stats")
    public ApiResponse<MistakeDtos.MistakeStatsResponse> getStats(
            @RequestParam(required = false) Long kbId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(mistakeBookService.getWeakPointStats(currentUser, kbId));
    }

    @PatchMapping("/mistakes/{mistakeId}")
    public ApiResponse<MistakeDtos.MistakeEntryResponse> updateMistake(
            @PathVariable Long mistakeId,
            @Valid @RequestBody MistakeDtos.UpdateMistakeRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(mistakeBookService.updateMistake(currentUser, mistakeId, request));
    }

    @PostMapping("/mistakes/{mistakeId}/practice")
    public ApiResponse<MistakeDtos.PracticeMistakeResponse> practiceMistake(
            @PathVariable Long mistakeId,
            @RequestBody MistakeDtos.PracticeMistakeRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(mistakeBookService.practiceMistake(currentUser, mistakeId, request));
    }

    @PostMapping("/mistakes/generate-practice-paper")
    public ApiResponse<MistakeDtos.GeneratePracticePaperResponse> generatePracticePaper(
            @Valid @RequestBody(required = false) MistakeDtos.GeneratePracticePaperRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(mistakeBookService.generatePracticePaper(currentUser, request));
    }

    @PostMapping("/mistakes/{mistakeId}/ai-diagnose")
    public ApiResponse<MistakeDtos.AiDiagnoseSessionResponse> aiDiagnoseMistake(
            @PathVariable Long mistakeId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(mistakeBookService.createAiDiagnoseFromMistake(currentUser, mistakeId));
    }

    @PostMapping("/exam-attempts/{attemptId}/questions/{questionId}/ai-diagnose")
    public ApiResponse<MistakeDtos.AiDiagnoseSessionResponse> aiDiagnoseAttemptQuestion(
            @PathVariable Long attemptId,
            @PathVariable Long questionId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(mistakeBookService.createAiDiagnoseFromAttemptQuestion(currentUser, attemptId, questionId));
    }

    @DeleteMapping("/mistakes/{mistakeId}")
    public ApiResponse<Map<String, Object>> deleteMistake(@PathVariable Long mistakeId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        mistakeBookService.deleteMistake(currentUser, mistakeId);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(mistakeId)));
    }
}
