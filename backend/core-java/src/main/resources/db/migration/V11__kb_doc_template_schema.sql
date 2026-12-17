-- =============================================================================
-- SMLOS V2 M5 原生多形态文档模板库表（V11）
-- 关联需求：REQ-008 / REQ-009 / ADR-016（TASK-021）
-- =============================================================================

CREATE TABLE IF NOT EXISTS `kb_doc_template` (
    `id` BIGINT NOT NULL COMMENT '模板 ID',
    `scope` VARCHAR(16) NOT NULL DEFAULT 'SYSTEM' COMMENT 'SYSTEM 系统内置 / USER 个人模板 / WORKGROUP 工作组模板',
    `owner_user_id` BIGINT DEFAULT NULL COMMENT '个人模板所属用户 ID（SYSTEM 为 NULL）',
    `workgroup_id` BIGINT DEFAULT NULL COMMENT '工作组模板所属工作组 ID（预留）',
    `doc_format` VARCHAR(24) NOT NULL DEFAULT 'RICH_TEXT' COMMENT 'RICH_TEXT / SPREADSHEET / SLIDE_DECK / MINDMAP / FLOWCHART',
    `category` VARCHAR(64) NOT NULL DEFAULT '通用学习' COMMENT '模板分类标签',
    `name` VARCHAR(128) NOT NULL COMMENT '模板名称',
    `description` VARCHAR(500) DEFAULT NULL COMMENT '模板简介与适用场景',
    `cover_icon` VARCHAR(32) NOT NULL DEFAULT 'file-text' COMMENT '图标标识',
    `content_json` LONGTEXT DEFAULT NULL COMMENT '结构化模板 JSON（Univer / Tiptap / SlideDeck / MindMap / VueFlow）',
    `content_markdown` LONGTEXT DEFAULT NULL COMMENT '模板初始 Markdown 或检索文本摘要',
    `sort_order` INT NOT NULL DEFAULT 100 COMMENT '排序权重（越小越靠前）',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_kdt_scope_format` (`scope`, `doc_format`, `deleted`, `sort_order`),
    KEY `idx_kdt_owner` (`owner_user_id`, `doc_format`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='原生多形态自建文档模板库';
