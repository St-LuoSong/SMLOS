package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.WorkgroupDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.WorkgroupService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/workgroups")
public class WorkgroupController {

    private final WorkgroupService workgroupService;

    public WorkgroupController(WorkgroupService workgroupService) {
        this.workgroupService = workgroupService;
    }

    @GetMapping
    public ApiResponse<List<WorkgroupDtos.WorkgroupSummaryDto>> listMyWorkgroups() {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(workgroupService.listMyWorkgroups(currentUser));
    }

    @PostMapping
    public ApiResponse<WorkgroupDtos.WorkgroupSummaryDto> createWorkgroup(
            @Valid @RequestBody WorkgroupDtos.CreateWorkgroupRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(workgroupService.createWorkgroup(currentUser, request));
    }

    @GetMapping("/{groupId}")
    public ApiResponse<WorkgroupDtos.WorkgroupDetailDto> getWorkgroupDetail(@PathVariable Long groupId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(workgroupService.getWorkgroupDetail(currentUser, groupId));
    }

    @PutMapping("/{groupId}")
    public ApiResponse<WorkgroupDtos.WorkgroupSummaryDto> updateWorkgroup(
            @PathVariable Long groupId,
            @Valid @RequestBody WorkgroupDtos.UpdateWorkgroupRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(workgroupService.updateWorkgroup(currentUser, groupId, request));
    }

    @DeleteMapping("/{groupId}")
    public ApiResponse<Void> dissolveWorkgroup(@PathVariable Long groupId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        workgroupService.dissolveWorkgroup(currentUser, groupId);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{groupId}/invite-code/refresh")
    public ApiResponse<Map<String, String>> refreshInviteCode(@PathVariable Long groupId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        String code = workgroupService.refreshInviteCode(currentUser, groupId);
        return ApiResponse.ok(Map.of("inviteCode", code));
    }

    @PostMapping("/join")
    public ApiResponse<WorkgroupDtos.WorkgroupSummaryDto> joinByCode(
            @Valid @RequestBody WorkgroupDtos.JoinByCodeRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(workgroupService.joinByInviteCode(currentUser, request));
    }

    @PostMapping("/{groupId}/members")
    public ApiResponse<WorkgroupDtos.WorkgroupMemberDto> addMember(
            @PathVariable Long groupId,
            @Valid @RequestBody WorkgroupDtos.AddMemberRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(workgroupService.addMember(currentUser, groupId, request));
    }

    @PatchMapping("/{groupId}/members/{memberUserId}/role")
    public ApiResponse<WorkgroupDtos.WorkgroupMemberDto> updateMemberRole(
            @PathVariable Long groupId,
            @PathVariable Long memberUserId,
            @Valid @RequestBody WorkgroupDtos.UpdateMemberRoleRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(workgroupService.updateMemberRole(currentUser, groupId, memberUserId, request));
    }

    @DeleteMapping("/{groupId}/members/{memberUserId}")
    public ApiResponse<Void> removeOrLeaveMember(
            @PathVariable Long groupId,
            @PathVariable Long memberUserId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        workgroupService.removeOrLeaveMember(currentUser, groupId, memberUserId);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{groupId}/transfer-ownership")
    public ApiResponse<Void> transferOwnership(
            @PathVariable Long groupId,
            @Valid @RequestBody WorkgroupDtos.TransferOwnershipRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        workgroupService.transferOwnership(currentUser, groupId, request);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{groupId}/shared-kbs")
    public ApiResponse<WorkgroupDtos.SharedKbItemDto> shareKnowledgeBase(
            @PathVariable Long groupId,
            @Valid @RequestBody WorkgroupDtos.ShareKbRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(workgroupService.shareKnowledgeBase(currentUser, groupId, request));
    }

    @DeleteMapping("/{groupId}/shared-kbs/{kbId}")
    public ApiResponse<Void> revokeKnowledgeBaseShare(
            @PathVariable Long groupId,
            @PathVariable Long kbId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        workgroupService.revokeKnowledgeBaseShare(currentUser, groupId, kbId);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{groupId}/exams/{paperId}/publish")
    public ApiResponse<WorkgroupDtos.GroupExamItemDto> publishGroupExam(
            @PathVariable Long groupId,
            @PathVariable Long paperId,
            @RequestBody(required = false) WorkgroupDtos.PublishGroupExamRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(workgroupService.publishGroupExam(currentUser, groupId, paperId, request));
    }

    @GetMapping("/{groupId}/exams/{paperId}/scoreboard")
    public ApiResponse<List<WorkgroupDtos.GroupExamScoreboardRowDto>> getGroupExamScoreboard(
            @PathVariable Long groupId,
            @PathVariable Long paperId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(workgroupService.getGroupExamScoreboard(currentUser, groupId, paperId));
    }
}
