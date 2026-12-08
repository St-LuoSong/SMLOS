-- =============================================================================
-- SMLOS M2 在线答题记录与不可变快照表结构（V4）
-- 关联需求：REQ-004 2.8/2.9（TASK-011 / TASK-012 / TASK-013）与 ADR-008
-- =============================================================================

CREATE TABLE IF NOT EXISTS `exam_attempt` (
    `id` BIGINT NOT NULL COMMENT '答题记录 ID',
    `paper_id` BIGINT NOT NULL COMMENT '关联试卷 ID',
    `user_id` BIGINT NOT NULL COMMENT '作答用户 ID',
    `kb_id` BIGINT NOT NULL COMMENT '所属知识库 ID',
    `paper_title` VARCHAR(255) NOT NULL COMMENT '开考时试卷标题快照',
    `exam_scope` VARCHAR(16) NOT NULL DEFAULT 'PERSONAL' COMMENT 'M3 预留：PERSONAL / GROUP',
    `answer_release_policy` VARCHAR(32) NOT NULL DEFAULT 'IMMEDIATE_AFTER_SUBMIT' COMMENT 'M3 预留：IMMEDIATE_AFTER_SUBMIT / AFTER_DEADLINE / MANUAL',
    `multi_choice_policy` VARCHAR(32) NOT NULL DEFAULT 'HALF_ON_PARTIAL' COMMENT '开考时多选题判分策略快照',
    `status` VARCHAR(24) NOT NULL DEFAULT 'IN_PROGRESS' COMMENT 'IN_PROGRESS / SUBMITTED / GRADING / GRADED',
    `started_at` DATETIME(3) NOT NULL COMMENT '开考时间',
    `expires_at` DATETIME(3) NOT NULL COMMENT '本次作答最晚截止时间（服务端计算：min(started_at + duration, paper.deadline_at)）',
    `submitted_at` DATETIME(3) DEFAULT NULL COMMENT '实际交卷时间',
    `auto_submitted` TINYINT NOT NULL DEFAULT 0 COMMENT '是否超时自动交卷（0=手动交卷 1=超时自动交卷）',
    `duration_minutes` INT NOT NULL DEFAULT 60 COMMENT '开考时答题时长快照（分钟）',
    `question_count` INT NOT NULL DEFAULT 0 COMMENT '总题数快照',
    `answered_count` INT NOT NULL DEFAULT 0 COMMENT '已作答题数',
    `max_score` DECIMAL(6,1) NOT NULL DEFAULT 0.0 COMMENT '试卷满分快照',
    `objective_score` DECIMAL(6,1) DEFAULT NULL COMMENT '客观题得分（TASK-012 填充）',
    `subjective_score` DECIMAL(6,1) DEFAULT NULL COMMENT '主观题得分（TASK-012 填充）',
    `total_score` DECIMAL(6,1) DEFAULT NULL COMMENT '最终总分（TASK-012 填充）',
    `grading_status` VARCHAR(24) NOT NULL DEFAULT 'NOT_STARTED' COMMENT 'NOT_STARTED / PENDING / COMPLETED / NEEDS_REVIEW',
    `paper_snapshot_json` LONGTEXT NOT NULL COMMENT '开考时不可变完整试卷与题目快照 JSON（ADR-008，含答案/解析/得分点/锚点，考前严禁下发）',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_attempt_user_paper_status` (`user_id`, `paper_id`, `status`, `deleted`),
    KEY `idx_attempt_user_time` (`user_id`, `deleted`, `started_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='在线答题记录与不可变试卷快照表（ADR-008）';

CREATE TABLE IF NOT EXISTS `exam_attempt_answer` (
    `id` BIGINT NOT NULL COMMENT '作答明细 ID',
    `attempt_id` BIGINT NOT NULL COMMENT '所属答题记录 ID',
    `question_id` BIGINT NOT NULL COMMENT '试卷题目快照 ID',
    `order_no` INT NOT NULL DEFAULT 1 COMMENT '题号顺序',
    `question_type` VARCHAR(32) NOT NULL COMMENT '7 类题型枚举',
    `max_score` DECIMAL(5,1) NOT NULL DEFAULT 5.0 COMMENT '本题满分',
    `user_answer_json` LONGTEXT DEFAULT NULL COMMENT '用户作答内容 JSON（单选/判断/主观为字符串，多选/填空为数组）',
    `is_answered` TINYINT NOT NULL DEFAULT 0 COMMENT '是否已作答（0=未答 1=已答）',
    `is_flagged` TINYINT NOT NULL DEFAULT 0 COMMENT '是否标记疑问（0=否 1=是）',
    `handwriting_image_key` VARCHAR(512) DEFAULT NULL COMMENT '可选手写演算图片 MinIO Key（REQ-004 2.8）',
    `handwriting_image_name` VARCHAR(255) DEFAULT NULL COMMENT '可选手写演算图片原始文件名',
    `auto_score` DECIMAL(5,1) DEFAULT NULL COMMENT '客观题自动判分（TASK-012）',
    `ai_score` DECIMAL(5,1) DEFAULT NULL COMMENT '主观题 AI 建议得分（TASK-012）',
    `final_score` DECIMAL(5,1) DEFAULT NULL COMMENT '最终确认得分（TASK-012）',
    `is_correct` TINYINT DEFAULT NULL COMMENT 'NULL=未判 0=错误 1=全对 2=部分得分',
    `grading_detail_json` LONGTEXT DEFAULT NULL COMMENT '批改详情与得分点命中 JSON（TASK-012）',
    `needs_manual_review` TINYINT NOT NULL DEFAULT 0 COMMENT '是否待人工复核确认（TASK-012）',
    `manual_adjust_log_json` LONGTEXT DEFAULT NULL COMMENT '人工调分日志 JSON（TASK-012）',
    `saved_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近自动保存时间',
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_attempt_question` (`attempt_id`, `question_id`),
    KEY `idx_attempt_answer_order` (`attempt_id`, `order_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='在线答题逐题作答与批改明细表';
