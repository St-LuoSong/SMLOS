-- =============================================================================
-- SMLOS 核心业务基线表结构（V1）
-- 覆盖 M0/M1 基础表，并预留 M2 题库/统考快照与 M3 协作乐观锁扩展字段
-- =============================================================================

CREATE TABLE IF NOT EXISTS `sys_user` (
    `id` BIGINT NOT NULL COMMENT '主键 ID',
    `username` VARCHAR(64) NOT NULL COMMENT '登录用户名',
    `email` VARCHAR(128) DEFAULT NULL COMMENT '邮箱',
    `password_hash` VARCHAR(255) NOT NULL COMMENT 'BCrypt 密码摘要',
    `nickname` VARCHAR(64) NOT NULL COMMENT '显示昵称',
    `avatar_url` VARCHAR(512) DEFAULT NULL COMMENT '头像地址',
    `bio` VARCHAR(500) DEFAULT NULL COMMENT '个人简介',
    `role` VARCHAR(32) NOT NULL DEFAULT 'USER' COMMENT '系统角色：ADMIN / USER',
    `theme_preference` VARCHAR(16) NOT NULL DEFAULT 'system' COMMENT '主题偏好：system / light / dark',
    `status` TINYINT NOT NULL DEFAULT 1 COMMENT '账号状态：1正常 0禁用',
    `deleted` TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_sys_user_username` (`username`),
    UNIQUE KEY `uk_sys_user_email` (`email`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='系统用户表';

CREATE TABLE IF NOT EXISTS `sys_setting` (
    `setting_key` VARCHAR(64) NOT NULL COMMENT '配置键',
    `setting_value` VARCHAR(1024) NOT NULL COMMENT '配置值',
    `description` VARCHAR(255) DEFAULT NULL COMMENT '配置说明',
    `updated_by` BIGINT DEFAULT NULL COMMENT '最近修改人 ID',
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`setting_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='系统全局配置表';

CREATE TABLE IF NOT EXISTS `sys_invite_code` (
    `id` BIGINT NOT NULL,
    `code` VARCHAR(64) NOT NULL COMMENT '邀请码',
    `max_uses` INT NOT NULL DEFAULT 1 COMMENT '最大使用次数',
    `used_count` INT NOT NULL DEFAULT 0 COMMENT '已使用次数',
    `expires_at` DATETIME(3) DEFAULT NULL COMMENT '过期时间',
    `created_by` BIGINT NOT NULL COMMENT '创建管理员 ID',
    `enabled` TINYINT NOT NULL DEFAULT 1,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_sys_invite_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='邀请码注册表';

CREATE TABLE IF NOT EXISTS `ai_provider_config` (
    `id` BIGINT NOT NULL,
    `scope` VARCHAR(16) NOT NULL COMMENT '归属作用域：SYSTEM / USER',
    `owner_user_id` BIGINT DEFAULT NULL COMMENT 'USER 作用域归属用户 ID',
    `name` VARCHAR(100) NOT NULL COMMENT 'Provider 展示名称',
    `provider_type` VARCHAR(32) NOT NULL COMMENT '厂商协议类型：openai / anthropic / gemini / deepseek / ollama / openai_compatible',
    `base_url` VARCHAR(512) NOT NULL COMMENT '上游 API Base URL',
    `api_key_encrypted` TEXT NOT NULL COMMENT 'AES-256-GCM 加密后的 API Key',
    `api_key_masked` VARCHAR(64) NOT NULL COMMENT '脱敏展示前缀/后缀',
    `model_name` VARCHAR(128) NOT NULL COMMENT '模型标识',
    `model_capability` VARCHAR(32) NOT NULL COMMENT '能力类型：CHAT / REASONING / EMBEDDING / RERANKER / VISION',
    `supports_reasoning_effort` TINYINT NOT NULL DEFAULT 0 COMMENT '是否支持 reasoning_effort 参数',
    `is_default` TINYINT NOT NULL DEFAULT 0 COMMENT '是否为对应能力默认模型',
    `daily_token_soft_limit` BIGINT DEFAULT NULL COMMENT 'SYSTEM 作用域每用户日软限额（Token）',
    `monthly_token_soft_limit` BIGINT DEFAULT NULL COMMENT 'SYSTEM 作用域每用户月软限额（Token）',
    `enabled` TINYINT NOT NULL DEFAULT 1,
    `last_test_status` VARCHAR(32) DEFAULT 'UNTESTED' COMMENT 'UNTESTED / SUCCESS / FAILED',
    `last_tested_at` DATETIME(3) DEFAULT NULL,
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_provider_scope_owner` (`scope`, `owner_user_id`, `model_capability`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='混合作用域 AI Provider 配置表';

CREATE TABLE IF NOT EXISTS `ai_call_log` (
    `id` BIGINT NOT NULL,
    `user_id` BIGINT NOT NULL COMMENT '触发用户 ID',
    `provider_id` BIGINT DEFAULT NULL COMMENT '关联 Provider ID',
    `scope` VARCHAR(16) NOT NULL COMMENT 'SYSTEM / USER',
    `model_name` VARCHAR(128) NOT NULL,
    `scene` VARCHAR(32) NOT NULL COMMENT 'CHAT / EMBEDDING / RERANK / VISION_OCR / STAGE2_EXTRACT / EXAM_GEN / EXAM_GRADE',
    `prompt_tokens` INT NOT NULL DEFAULT 0,
    `completion_tokens` INT NOT NULL DEFAULT 0,
    `total_tokens` INT NOT NULL DEFAULT 0,
    `latency_ms` INT NOT NULL DEFAULT 0,
    `status` VARCHAR(16) NOT NULL COMMENT 'SUCCESS / FAILED / QUOTA_EXCEEDED',
    `error_message` VARCHAR(512) DEFAULT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_call_log_user_time` (`user_id`, `scope`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI 模型调用审计与限额统计日志';

CREATE TABLE IF NOT EXISTS `knowledge_base` (
    `id` BIGINT NOT NULL,
    `owner_user_id` BIGINT NOT NULL COMMENT '知识库唯一所有者 ID',
    `name` VARCHAR(128) NOT NULL COMMENT '知识库名称',
    `description` VARCHAR(1000) DEFAULT NULL COMMENT '简介',
    `category` VARCHAR(64) DEFAULT NULL COMMENT '课程分类',
    `tags_json` JSON DEFAULT NULL COMMENT '课程标签数组',
    `is_archived` TINYINT NOT NULL DEFAULT 0,
    `last_modified_by` BIGINT NOT NULL COMMENT '最近修改人 ID',
    `last_modified_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_kb_owner` (`owner_user_id`, `is_archived`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='课程知识库主表';

CREATE TABLE IF NOT EXISTS `kb_source_file` (
    `id` BIGINT NOT NULL,
    `kb_id` BIGINT NOT NULL,
    `uploader_user_id` BIGINT NOT NULL,
    `original_filename` VARCHAR(255) NOT NULL,
    `file_ext` VARCHAR(32) NOT NULL,
    `mime_type` VARCHAR(128) DEFAULT NULL,
    `file_size_bytes` BIGINT NOT NULL,
    `content_sha256` CHAR(64) NOT NULL COMMENT '文件内容指纹（增量检测）',
    `minio_bucket` VARCHAR(64) NOT NULL,
    `minio_object_key` VARCHAR(512) NOT NULL,
    `page_count` INT DEFAULT NULL COMMENT '页数/Sheet数/幻灯片数',
    `stage1_status` VARCHAR(32) NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED / PARSING / INDEXING / COMPLETED / FAILED / CANCELLED',
    `stage2_status` VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / AWAITING_CONFIRM / EXTRACTING / COMPLETED / SKIPPED / FAILED',
    `parse_error` VARCHAR(1000) DEFAULT NULL,
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_source_file_kb` (`kb_id`, `deleted`),
    KEY `idx_source_file_sha` (`kb_id`, `content_sha256`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识库原始资料留存表';

CREATE TABLE IF NOT EXISTS `kb_node` (
    `id` BIGINT NOT NULL,
    `kb_id` BIGINT NOT NULL,
    `parent_id` BIGINT NOT NULL DEFAULT 0 COMMENT '父节点 ID，根节点为 0',
    `node_type` VARCHAR(32) NOT NULL DEFAULT 'CONCEPT' COMMENT 'CHAPTER / CONCEPT / NOTE_DOC',
    `title` VARCHAR(255) NOT NULL,
    `summary` TEXT DEFAULT NULL,
    `content_markdown` LONGTEXT DEFAULT NULL COMMENT '结构化知识正文 / Tiptap 同步 Markdown',
    `content_json` JSON DEFAULT NULL COMMENT 'Tiptap ProseMirror 文档 JSON',
    `source_anchors_json` JSON DEFAULT NULL COMMENT '原文位置锚点数组（file_id / filename / page / sheet / slide）',
    `is_user_edited` TINYINT NOT NULL DEFAULT 0 COMMENT '是否被人工修改（删除原文件时保护）',
    `source_file_removed` TINYINT NOT NULL DEFAULT 0 COMMENT '关联原文件是否已移除标记',
    `sort_order` INT NOT NULL DEFAULT 0,
    `version` INT NOT NULL DEFAULT 1 COMMENT 'MyBatis-Plus 乐观锁版本号（ADR-007）',
    `last_modified_by` BIGINT NOT NULL,
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_kb_node_tree` (`kb_id`, `parent_id`, `sort_order`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识库多级目录与知识文档节点表';

CREATE TABLE IF NOT EXISTS `async_task` (
    `id` BIGINT NOT NULL,
    `task_uuid` CHAR(36) NOT NULL,
    `idempotency_key` VARCHAR(128) DEFAULT NULL,
    `user_id` BIGINT NOT NULL,
    `kb_id` BIGINT DEFAULT NULL,
    `task_type` VARCHAR(32) NOT NULL COMMENT 'DOC_STAGE1 / DOC_STAGE2 / DOC_REINDEX / EXAM_GENERATE / EXAM_GRADE / DOC_EXPORT',
    `status` VARCHAR(32) NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED / RUNNING / COMPLETED / FAILED / CANCELLED',
    `stage_label` VARCHAR(64) DEFAULT NULL COMMENT '当前阶段中文提示',
    `progress_percent` TINYINT NOT NULL DEFAULT 0,
    `payload_json` JSON DEFAULT NULL,
    `result_json` JSON DEFAULT NULL,
    `error_message` VARCHAR(1000) DEFAULT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_async_task_uuid` (`task_uuid`),
    UNIQUE KEY `uk_async_task_idem` (`idempotency_key`),
    KEY `idx_async_task_user` (`user_id`, `status`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='统一异步任务状态追踪表';

CREATE TABLE IF NOT EXISTS `chat_session` (
    `id` BIGINT NOT NULL,
    `user_id` BIGINT NOT NULL,
    `title` VARCHAR(255) NOT NULL DEFAULT '新对话',
    `context_type` VARCHAR(32) NOT NULL DEFAULT 'GENERAL' COMMENT 'GENERAL / KNOWLEDGE_BASE / KB_NODE / EXAM_QUESTION / TEMP_FILE',
    `kb_id` BIGINT DEFAULT NULL,
    `kb_node_id` BIGINT DEFAULT NULL,
    `exam_question_id` BIGINT DEFAULT NULL,
    `provider_id` BIGINT DEFAULT NULL,
    `model_name` VARCHAR(128) DEFAULT NULL,
    `reasoning_effort` VARCHAR(16) DEFAULT NULL,
    `strict_kb_mode` TINYINT NOT NULL DEFAULT 0 COMMENT '是否开启仅基于知识库严格模式',
    `is_archived` TINYINT NOT NULL DEFAULT 0,
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_chat_session_user` (`user_id`, `is_archived`, `updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI 问答会话元数据表';

CREATE TABLE IF NOT EXISTS `chat_message` (
    `id` BIGINT NOT NULL,
    `session_id` BIGINT NOT NULL,
    `role` VARCHAR(16) NOT NULL COMMENT 'user / assistant / system',
    `content` LONGTEXT NOT NULL,
    `citations_json` JSON DEFAULT NULL COMMENT 'RAG 来源引用列表（文件名/节点/页码/置信度）',
    `fallback_general_used` TINYINT NOT NULL DEFAULT 0 COMMENT '是否触发知识库未覆盖后的通用补充块',
    `token_usage_json` JSON DEFAULT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_chat_msg_session` (`session_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI 问答消息记录表';

INSERT INTO `sys_setting` (`setting_key`, `setting_value`, `description`) VALUES
    ('brand_name', 'SMLOS 智学助手', '前端产品展示名称，支持配置化替换'),
    ('registration_mode', 'OPEN', '注册准入模式：OPEN（开放注册）/ INVITE_ONLY（邀请码注册）'),
    ('large_doc_page_threshold', '50', '超大文档阈值（超过该页数时阶段 2 知识深化需手动确认触发）')
ON DUPLICATE KEY UPDATE `description` = VALUES(`description`);
