-- =============================================================================
-- SMLOS V2 M6 试题模板库表结构（V13）
-- 关联需求：REQ-012 / TASK-024 / ADR-019
-- 隔离约束：上传的样卷原件仅存 MinIO exam-templates/ 前缀，不写入 kb_source_file 与 Qdrant
-- =============================================================================

CREATE TABLE IF NOT EXISTS `exam_template` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '模板主键 ID',
    `scope` VARCHAR(16) NOT NULL DEFAULT 'USER' COMMENT '作用域：SYSTEM / USER',
    `owner_user_id` BIGINT DEFAULT NULL COMMENT '个人模板所有者 ID（SYSTEM 为 NULL）',
    `name` VARCHAR(200) NOT NULL COMMENT '模板名称',
    `subject_tag` VARCHAR(64) DEFAULT NULL COMMENT '学科/课程标签',
    `exam_type` VARCHAR(64) NOT NULL DEFAULT '期末闭卷考试' COMMENT '试卷种类',
    `description` VARCHAR(500) DEFAULT NULL COMMENT '模板说明',
    `duration_minutes` INT NOT NULL DEFAULT 90 COMMENT '建议考试时长（分钟）',
    `total_score` DECIMAL(6,1) NOT NULL DEFAULT 100.0 COMMENT '卷面总分',
    `header_config_json` JSON DEFAULT NULL COMMENT '卷头信息栏配置 JSON',
    `sections_json` JSON NOT NULL COMMENT '有序大题结构 JSON（题型/题量/分值/难度/备注/可选样题）',
    `formatting_json` JSON DEFAULT NULL COMMENT '排版与判分特征 JSON',
    `source_filename` VARCHAR(255) DEFAULT NULL COMMENT '来源样卷原文件名',
    `source_file_ext` VARCHAR(16) DEFAULT NULL COMMENT '来源样卷扩展名（pdf/docx/md）',
    `source_minio_bucket` VARCHAR(128) DEFAULT NULL COMMENT '来源样卷 MinIO 桶名',
    `source_minio_key` VARCHAR(512) DEFAULT NULL COMMENT '来源样卷 MinIO 对象键（严格 exam-templates/ 前缀）',
    `usage_count` INT NOT NULL DEFAULT 0 COMMENT '累计用于组卷次数',
    `sort_order` INT NOT NULL DEFAULT 500 COMMENT '展示排序（SYSTEM 靠前）',
    `deleted` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '逻辑删除标记',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_exam_tpl_scope_owner` (`scope`, `owner_user_id`, `deleted`),
    KEY `idx_exam_tpl_subject` (`subject_tag`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能组卷试题模板库（REQ-012 / ADR-019）';
