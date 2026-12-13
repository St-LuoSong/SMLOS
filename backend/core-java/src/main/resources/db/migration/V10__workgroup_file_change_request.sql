-- =============================================================================
-- SMLOS V2 M4 工作组共享知识库原件变更审批流表（V10）
-- 关联需求：REQ-010 / ADR-017（TASK-020）
-- =============================================================================

CREATE TABLE IF NOT EXISTS `kb_file_change_request` (
    `id` BIGINT NOT NULL COMMENT '审批单 ID',
    `group_id` BIGINT NOT NULL COMMENT '所属工作组 ID',
    `kb_id` BIGINT NOT NULL COMMENT '目标共享知识库 ID',
    `request_type` VARCHAR(16) NOT NULL COMMENT 'ADD 上传申请 / DELETE 删除申请',
    `target_file_id` BIGINT DEFAULT NULL COMMENT '待删除原件 ID（DELETE 必填；ADD 审批通过后回填新建正式 file_id）',
    `original_filename` VARCHAR(255) NOT NULL COMMENT '原件文件名',
    `file_ext` VARCHAR(24) NOT NULL COMMENT '文件扩展名（小写）',
    `mime_type` VARCHAR(128) DEFAULT NULL COMMENT 'MIME 类型',
    `file_size_bytes` BIGINT NOT NULL DEFAULT 0 COMMENT '文件字节大小',
    `content_sha256` VARCHAR(64) DEFAULT NULL COMMENT '文件 SHA-256 指纹',
    `staging_bucket` VARCHAR(64) DEFAULT NULL COMMENT '暂存 MinIO Bucket（ADD 必填）',
    `staging_object_key` VARCHAR(512) DEFAULT NULL COMMENT '暂存 MinIO 路径 kb-staging/{kbId}/{requestId}/...',
    `auto_stage2` TINYINT NOT NULL DEFAULT 1 COMMENT 'ADD 通过后是否自动规划阶段 2',
    `delete_unedited_nodes` TINYINT NOT NULL DEFAULT 0 COMMENT 'DELETE 通过后是否同步删除未编辑解析节点',
    `requester_user_id` BIGINT NOT NULL COMMENT '提交人用户 ID',
    `reason` VARCHAR(500) DEFAULT NULL COMMENT '申请说明/删除理由',
    `status` VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / APPROVED / REJECTED / WITHDRAWN',
    `reviewer_user_id` BIGINT DEFAULT NULL COMMENT '审批人用户 ID',
    `review_comment` VARCHAR(500) DEFAULT NULL COMMENT '审批意见/驳回原因',
    `reviewed_at` DATETIME(3) DEFAULT NULL COMMENT '审批时间',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_kfcr_group_status` (`group_id`, `deleted`, `status`, `created_at`),
    KEY `idx_kfcr_kb_status` (`kb_id`, `deleted`, `status`, `created_at`),
    KEY `idx_kfcr_requester` (`requester_user_id`, `deleted`, `created_at`),
    KEY `idx_kfcr_target_file` (`target_file_id`, `status`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工作组共享知识库原件变更审批单';
