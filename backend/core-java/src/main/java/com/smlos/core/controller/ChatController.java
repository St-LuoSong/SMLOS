package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.ChatDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.ChatService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @GetMapping("/sessions")
    public ApiResponse<List<ChatDtos.SessionResponse>> listSessions(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "active") String archived,
            @RequestParam(required = false) Long kbId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(chatService.listSessions(currentUser, keyword, archived, kbId));
    }

    @PostMapping("/sessions")
    public ApiResponse<ChatDtos.SessionResponse> createSession(
            @Valid @RequestBody ChatDtos.CreateSessionRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(chatService.createSession(currentUser, request));
    }

    @PatchMapping("/sessions/{sessionId}")
    public ApiResponse<ChatDtos.SessionResponse> updateSession(
            @PathVariable Long sessionId,
            @Valid @RequestBody ChatDtos.UpdateSessionRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(chatService.updateSession(currentUser, sessionId, request));
    }

    @DeleteMapping("/sessions/{sessionId}")
    public ApiResponse<Map<String, Object>> deleteSession(@PathVariable Long sessionId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        chatService.deleteSession(currentUser, sessionId);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(sessionId)));
    }

    @GetMapping("/sessions/{sessionId}/messages")
    public ApiResponse<List<ChatDtos.MessageResponse>> listMessages(@PathVariable Long sessionId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(chatService.listMessages(currentUser, sessionId));
    }

    @PostMapping("/sessions/{sessionId}/messages/stream")
    public SseEmitter streamMessage(
            @PathVariable Long sessionId,
            @Valid @RequestBody ChatDtos.SendMessageRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return chatService.streamMessage(currentUser, sessionId, request);
    }
}
