package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.VocabDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.VocabService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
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
@RequestMapping("/api/v1/vocab")
public class VocabController {

    private final VocabService vocabService;

    public VocabController(VocabService vocabService) {
        this.vocabService = vocabService;
    }

    @GetMapping("/overview")
    public ApiResponse<VocabDtos.VocabOverviewResponse> getOverview() {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.getOverview(currentUser));
    }

    @PutMapping("/preferences")
    public ApiResponse<VocabDtos.VocabPreferenceDto> updatePreference(
            @Valid @RequestBody VocabDtos.UpdatePreferenceRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.updatePreference(currentUser, request));
    }

    @GetMapping("/books")
    public ApiResponse<List<VocabDtos.VocabBookDto>> listBooks() {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.listBooksWithProgress(currentUser));
    }

    @PostMapping("/books")
    public ApiResponse<VocabDtos.VocabBookDto> createUserBook(
            @Valid @RequestBody VocabDtos.CreateWordBookRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.createUserBook(currentUser, request));
    }

    @DeleteMapping("/books/{bookId}")
    public ApiResponse<Map<String, Object>> deleteUserBook(@PathVariable Long bookId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        vocabService.deleteUserBook(currentUser, bookId);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(bookId)));
    }

    @GetMapping("/books/{bookId}/words")
    public ApiResponse<VocabDtos.BookWordsPageResponse> listBookWords(
            @PathVariable Long bookId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "30") int pageSize,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "ALL") String status
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.listBookWords(currentUser, bookId, page, pageSize, keyword, status));
    }

    @PostMapping("/books/{bookId}/words")
    public ApiResponse<VocabDtos.AddWordsResultResponse> addWordsToBook(
            @PathVariable Long bookId,
            @Valid @RequestBody VocabDtos.AddWordsToBookRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.addWordsToBook(currentUser, bookId, request));
    }

    @DeleteMapping("/books/{bookId}/words/{wordId}")
    public ApiResponse<Map<String, Object>> removeWordFromBook(
            @PathVariable Long bookId,
            @PathVariable Long wordId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        vocabService.removeWordFromBook(currentUser, bookId, wordId);
        return ApiResponse.ok(Map.of("deleted", true, "wordId", String.valueOf(wordId)));
    }

    @GetMapping("/search")
    public ApiResponse<List<VocabDtos.VocabWordItemDto>> searchDictionary(
            @RequestParam("q") String query,
            @RequestParam(defaultValue = "20") int limit
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.searchDictionary(currentUser, query, limit));
    }

    @PostMapping("/books/extract-from-kb")
    public ApiResponse<VocabDtos.ExtractFromKbResponse> extractFromKb(
            @Valid @RequestBody VocabDtos.ExtractFromKbRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.extractVocabFromKb(currentUser, request));
    }

    @GetMapping("/study/queue")
    public ApiResponse<VocabDtos.StudyQueueResponse> getStudyQueue(
            @RequestParam(required = false) Long bookId,
            @RequestParam(defaultValue = "CARD") String mode,
            @RequestParam(defaultValue = "0") int extraNewCount
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.getStudyQueue(currentUser, bookId, mode, extraNewCount));
    }

    @PostMapping("/study/submit")
    public ApiResponse<VocabDtos.SubmitReviewResponse> submitReview(
            @Valid @RequestBody VocabDtos.SubmitReviewRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.submitReview(currentUser, request));
    }

    @GetMapping("/analytics")
    public ApiResponse<VocabDtos.VocabAnalyticsResponse> getAnalytics(
            @RequestParam(required = false) Long bookId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.getAnalytics(currentUser, bookId));
    }

    @PostMapping("/words/{wordId}/ai-assist")
    public ApiResponse<VocabDtos.WordAiAssistResponse> getWordAiAssist(
            @PathVariable Long wordId,
            @RequestBody(required = false) VocabDtos.WordAiAssistRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.getOrGenerateWordAiAssist(currentUser, wordId, request));
    }

    @PostMapping("/ai/story")
    public ApiResponse<VocabDtos.MicroStoryResponse> generateMicroStory(
            @RequestBody VocabDtos.MicroStoryRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.generateMicroStory(currentUser, request));
    }

    @PostMapping("/ai/kb-sentences")
    public ApiResponse<VocabDtos.KbSentenceResponse> generateKbSentences(
            @Valid @RequestBody VocabDtos.KbSentenceRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(vocabService.generateKbSentences(currentUser, request));
    }
}
