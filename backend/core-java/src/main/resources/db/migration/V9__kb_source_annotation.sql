-- =============================================================================
-- SMLOS V2 M4 原件互动预览独立批注表（V9）
-- 关联需求：REQ-007 / ADR-015（TASK-019）
-- =============================================================================

CREATE TABLE IF NOT EXISTS `kb_source_annotation` (
    `id` BIGINT NOT NULL COMMENT '批注 ID',
    `kb_id` BIGINT NOT NULL COMMENT '所属知识库 ID',
    `file_id` BIGINT NOT NULL COMMENT '所属原始资料文件 ID',
    `user_id` BIGINT NOT NULL COMMENT '批注作者用户 ID',
    `page_no` INT NOT NULL DEFAULT 1 COMMENT '原件页码或 Sheet 序号（1-based）',
    `location_label` VARCHAR(128) DEFAULT NULL COMMENT '位置展示标签（如 第 3 页 / Sheet1）',
    `annotation_type` VARCHAR(16) NOT NULL DEFAULT 'HIGHLIGHT' COMMENT 'HIGHLIGHT / NOTE / AREA',
    `color` VARCHAR(24) NOT NULL DEFAULT 'amber' COMMENT 'amber / sky / emerald / rose / violet',
    `quote_text` TEXT DEFAULT NULL COMMENT '划词摘录文本',
    `note_content` TEXT DEFAULT NULL COMMENT '批注评论正文',
    `anchor_json` JSON DEFAULT NULL COMMENT '页内归一化坐标或高亮选区元数据',
    `visibility` VARCHAR(16) NOT NULL DEFAULT 'PRIVATE' COMMENT 'PRIVATE 私有 / WORKGROUP 组内共享',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_kb_annotation_file` (`kb_id`, `file_id`, `deleted`, `page_no`, `created_at`),
    KEY `idx_kb_annotation_user` (`user_id`, `kb_id`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='原件只读预览独立批注表';
