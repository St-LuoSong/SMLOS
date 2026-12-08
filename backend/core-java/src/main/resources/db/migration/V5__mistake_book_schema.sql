-- =============================================================================
-- SMLOS M2 错题本与薄弱点统计表结构（V5）
-- 关联需求：REQ-004 2.9 / REQ-005（TASK-013）与 ADR-008（不可变题目快照）
-- =============================================================================

CREATE TABLE IF NOT EXISTS `mistake_book_entry` (
    `id` BIGINT NOT NULL COMMENT '错题本记录 ID',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID',
    `kb_id` BIGINT NOT NULL COMMENT '所属课程知识库 ID',
    `paper_id` BIGINT DEFAULT NULL COMMENT '最近错题所属试卷 ID',
    `attempt_id` BIGINT NOT NULL COMMENT '最近一次错题对应答题记录 ID',
    `question_id` BIGINT NOT NULL COMMENT '快照题目 ID',
    `bank_question_id` BIGINT DEFAULT NULL COMMENT '关联题库题目 ID（可选）',
    `question_fingerprint` VARCHAR(64) NOT NULL COMMENT '题干+题型+知识库 SHA-256 去重指纹',
    `question_type` VARCHAR(32) NOT NULL COMMENT '7 类题型枚举',
    `difficulty` VARCHAR(16) NOT NULL DEFAULT 'MEDIUM' COMMENT '4 级难度枚举',
    `mastery_status` VARCHAR(24) NOT NULL DEFAULT 'UNMASTERED' COMMENT 'UNMASTERED（未掌握）/ REVIEWING（巩固中）/ MASTERED（已掌握）',
    `wrong_count` INT NOT NULL DEFAULT 1 COMMENT '累计答错/扣分次数',
    `practice_count` INT NOT NULL DEFAULT 0 COMMENT '错题本内重练或复测次数',
    `last_score` DECIMAL(5,1) NOT NULL DEFAULT 0.0 COMMENT '最近一次得分',
    `max_score` DECIMAL(5,1) NOT NULL DEFAULT 5.0 COMMENT '本题满分',
    `last_user_answer_json` LONGTEXT DEFAULT NULL COMMENT '最近一次错误作答快照 JSON',
    `last_grading_detail_json` LONGTEXT DEFAULT NULL COMMENT '最近一次批改扣分详情快照 JSON',
    `question_snapshot_json` LONGTEXT NOT NULL COMMENT '不可变试题完整快照 JSON（题干/选项/答案/解析/得分点/节点/来源锚点，ADR-008）',
    `knowledge_node_ids_json` JSON DEFAULT NULL COMMENT '关联知识节点 ID 数组（用于薄弱点聚合与筛选）',
    `user_note` VARCHAR(2000) DEFAULT NULL COMMENT '个人错题复盘笔记',
    `last_wrong_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近答错时间',
    `last_practiced_at` DATETIME(3) DEFAULT NULL COMMENT '最近重练时间',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_mistake_user_fp` (`user_id`, `question_fingerprint`, `deleted`),
    KEY `idx_mistake_user_filter` (`user_id`, `kb_id`, `mastery_status`, `question_type`, `deleted`),
    KEY `idx_mistake_user_time` (`user_id`, `deleted`, `last_wrong_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='错题本与薄弱点复盘表（含不可变快照，ADR-008）';
