-- =============================================================================
-- SMLOS M3 工作组 RBAC 协作授权与知识库共享表结构（V7）
-- 关联需求：REQ-002 / REQ-003 / REQ-004（TASK-017）
-- =============================================================================

CREATE TABLE IF NOT EXISTS `workgroup` (
    `id` BIGINT NOT NULL COMMENT '工作组 ID',
    `name` VARCHAR(128) NOT NULL COMMENT '工作组名称',
    `description` VARCHAR(1000) DEFAULT NULL COMMENT '工作组简介',
    `owner_user_id` BIGINT NOT NULL COMMENT '当前组长（OWNER）用户 ID',
    `invite_code` VARCHAR(32) NOT NULL COMMENT '加入邀请码（唯一，可刷新）',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_workgroup_invite_code` (`invite_code`),
    KEY `idx_workgroup_owner` (`owner_user_id`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='协作工作组主表';

CREATE TABLE IF NOT EXISTS `workgroup_member` (
    `id` BIGINT NOT NULL COMMENT '成员关联 ID',
    `group_id` BIGINT NOT NULL COMMENT '工作组 ID',
    `user_id` BIGINT NOT NULL COMMENT '成员用户 ID',
    `role` VARCHAR(16) NOT NULL DEFAULT 'VIEWER' COMMENT 'OWNER / ADMIN / EDITOR / VIEWER',
    `joined_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_workgroup_member_pair` (`group_id`, `user_id`),
    KEY `idx_workgroup_member_user` (`user_id`, `group_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工作组成员与 RBAC 角色表';

CREATE TABLE IF NOT EXISTS `workgroup_kb_share` (
    `id` BIGINT NOT NULL COMMENT '共享授权记录 ID',
    `group_id` BIGINT NOT NULL COMMENT '目标工作组 ID',
    `kb_id` BIGINT NOT NULL COMMENT '共享知识库 ID',
    `permission` VARCHAR(16) NOT NULL DEFAULT 'READ' COMMENT 'READ / EDIT / MANAGE',
    `shared_by_user_id` BIGINT NOT NULL COMMENT '共享发起人 ID',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_workgroup_kb_share` (`group_id`, `kb_id`),
    KEY `idx_workgroup_kb_share_kb` (`kb_id`, `group_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工作组知识库共享授权表';
