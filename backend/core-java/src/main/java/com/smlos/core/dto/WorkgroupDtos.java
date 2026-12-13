package com.smlos.core.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class WorkgroupDtos {

    private WorkgroupDtos() {
    }

    public record CreateWorkgroupRequest(
            @NotBlank(message = "工作组名称不能为空")
            @Size(max = 120, message = "工作组名称不能超过 120 个字符")
            String name,
            @Size(max = 1000, message = "工作组简介不能超过 1000 个字符")
            String description
    ) {}

    public record UpdateWorkgroupRequest(
            @NotBlank(message = "工作组名称不能为空")
            @Size(max = 120, message = "工作组名称不能超过 120 个字符")
            String name,
            @Size(max = 1000, message = "工作组简介不能超过 1000 个字符")
            String description
    ) {}

    public record JoinByCodeRequest(
            @NotBlank(message = "邀请码不能为空")
            String inviteCode
    ) {}

    public record AddMemberRequest(
            @NotBlank(message = "请输入被邀请用户的用户名或邮箱")
            String account,
            String role
    ) {}

    public record UpdateMemberRoleRequest(
            @NotBlank(message = "目标角色不能为空")
            String role
    ) {}

    public record TransferOwnershipRequest(
            @NotNull(message = "请选择新组长")
            Long targetUserId
    ) {}

    public record ShareKbRequest(
            @NotNull(message = "请选择要共享的知识库")
            Long kbId,
            String permission
    ) {}

    public record PublishGroupExamRequest(
            String answerReleasePolicy,
            LocalDateTime openAt,
            LocalDateTime deadlineAt
    ) {}

    public record WorkgroupSummaryDto(
            String id,
            String name,
            String description,
            String ownerUserId,
            String ownerName,
            String myRole,
            String inviteCode,
            int memberCount,
            int sharedKbCount,
            int groupExamCount,
            int pendingFileRequestCount,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {
        public WorkgroupSummaryDto(
                String id,
                String name,
                String description,
                String ownerUserId,
                String ownerName,
                String myRole,
                String inviteCode,
                int memberCount,
                int sharedKbCount,
                int groupExamCount,
                LocalDateTime createdAt,
                LocalDateTime updatedAt
        ) {
            this(
                    id, name, description, ownerUserId, ownerName, myRole, inviteCode,
                    memberCount, sharedKbCount, groupExamCount, 0, createdAt, updatedAt
            );
        }
    }

    public record WorkgroupMemberDto(
            String id,
            String userId,
            String username,
            String nickname,
            String email,
            String role,
            LocalDateTime joinedAt
    ) {}

    public record SharedKbItemDto(
            String shareId,
            String kbId,
            String kbName,
            String category,
            String ownerUserId,
            String ownerName,
            String permission,
            int fileCount,
            int nodeCount,
            LocalDateTime sharedAt
    ) {}

    public record GroupExamItemDto(
            String paperId,
            String title,
            String kbId,
            String kbName,
            String creatorUserId,
            String creatorName,
            int questionCount,
            double totalScore,
            int durationMinutes,
            String answerReleasePolicy,
            LocalDateTime openAt,
            LocalDateTime deadlineAt,
            int submissionCount,
            Double averageScore,
            String myLatestAttemptId,
            String myLatestStatus,
            Double myLatestScore
    ) {}

    public record GroupExamScoreboardRowDto(
            String userId,
            String username,
            String nickname,
            String role,
            String attemptId,
            String status,
            Double score,
            Double maxScore,
            LocalDateTime submittedAt
    ) {}

    public record WorkgroupDetailDto(
            WorkgroupSummaryDto group,
            List<WorkgroupMemberDto> members,
            List<SharedKbItemDto> sharedKbs,
            List<GroupExamItemDto> groupExams
    ) {}
}
