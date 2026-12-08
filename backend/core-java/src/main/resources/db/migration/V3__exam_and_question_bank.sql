-- =============================================================================
-- SMLOS M2 试题与组卷核心表结构（V3）
-- 关联需求：REQ-004（TASK-010）与 ADR-008（题库沉淀与统考快照预留）
-- =============================================================================

CREATE TABLE IF NOT EXISTS `kb_question_bank` (
    `id` BIGINT NOT NULL COMMENT '题库题目 ID',
    `kb_id` BIGINT NOT NULL COMMENT '所属知识库 ID',
    `owner_user_id` BIGINT NOT NULL COMMENT '创建者/所有者 ID',
    `question_type` VARCHAR(32) NOT NULL COMMENT 'SINGLE_CHOICE / MULTI_CHOICE / TRUE_FALSE / FILL_BLANK / SHORT_ANSWER / CALCULATION / COMPREHENSIVE',
    `difficulty` VARCHAR(16) NOT NULL DEFAULT 'MEDIUM' COMMENT 'EASY / MEDIUM / HARD / HELL',
    `stem` LONGTEXT NOT NULL COMMENT '题干（支持 Markdown / LaTeX）',
    `options_json` JSON DEFAULT NULL COMMENT '选择题选项数组 [{"key":"A","text":"..."}]',
    `standard_answer_json` JSON NOT NULL COMMENT '标准答案 JSON（单选字符串/多选数组/判断布尔字符串/填空数组/主观文本）',
    `analysis` LONGTEXT DEFAULT NULL COMMENT '标准答案解析',
    `scoring_rubric_json` JSON DEFAULT NULL COMMENT '结构化得分点数组 [{"point":"...","score":2.0,"keywords":["..."]}]',
    `default_score` DECIMAL(5,1) NOT NULL DEFAULT 5.0 COMMENT '默认推荐分值',
    `knowledge_node_ids_json` JSON DEFAULT NULL COMMENT '关联知识节点 ID 数组',
    `source_anchors_json` JSON DEFAULT NULL COMMENT '原文来源锚点数组（file_id/filename/page_no/location_label/snippet）',
    `quality_status` VARCHAR(24) NOT NULL DEFAULT 'VALIDATED' COMMENT 'VALIDATED / AUTO_FIXED / USER_EDITED / WARNING',
    `consistency_warnings_json` JSON DEFAULT NULL COMMENT '校验提示记录',
    `usage_count` INT NOT NULL DEFAULT 0 COMMENT '被历史试卷抽题复用次数',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_qbank_kb_filter` (`kb_id`, `question_type`, `difficulty`, `deleted`),
    KEY `idx_qbank_owner` (`owner_user_id`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识库级可复用题库表（ADR-008）';

CREATE TABLE IF NOT EXISTS `exam_paper` (
    `id` BIGINT NOT NULL COMMENT '试卷 ID',
    `user_id` BIGINT NOT NULL COMMENT '出卷所有者 ID',
    `kb_id` BIGINT NOT NULL COMMENT '关联知识库 ID',
    `title` VARCHAR(255) NOT NULL COMMENT '试卷标题',
    `description` VARCHAR(1000) DEFAULT NULL COMMENT '试卷说明',
    `status` VARCHAR(24) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT（考前预览编辑中）/ PUBLISHED（已审核就绪）/ ARCHIVED',
    `generation_mode` VARCHAR(24) NOT NULL DEFAULT 'AI_ONLY' COMMENT 'AI_ONLY / BANK_ONLY / HYBRID',
    `multi_choice_policy` VARCHAR(32) NOT NULL DEFAULT 'HALF_ON_PARTIAL' COMMENT 'HALF_ON_PARTIAL（漏选得一半）/ STRICT_ALL_ONLY（仅全对得分）',
    `config_json` JSON DEFAULT NULL COMMENT '组卷配置快照（所选节点/题型配比/难度分布/抽题比例）',
    `total_score` DECIMAL(6,1) NOT NULL DEFAULT 0.0 COMMENT '试卷总分',
    `question_count` INT NOT NULL DEFAULT 0 COMMENT '题目总数',
    `open_at` DATETIME(3) DEFAULT NULL COMMENT '开放作答时间',
    `deadline_at` DATETIME(3) DEFAULT NULL COMMENT '最晚截止时间',
    `duration_minutes` INT NOT NULL DEFAULT 60 COMMENT '单次答题时长（分钟，与开放/截止时间分离管理）',
    `exam_scope` VARCHAR(16) NOT NULL DEFAULT 'PERSONAL' COMMENT 'M3 预留：PERSONAL / GROUP',
    `target_group_id` BIGINT DEFAULT NULL COMMENT 'M3 预留：发布目标工作组 ID',
    `answer_release_policy` VARCHAR(32) NOT NULL DEFAULT 'IMMEDIATE_AFTER_SUBMIT' COMMENT 'M3 预留：IMMEDIATE_AFTER_SUBMIT / AFTER_DEADLINE / MANUAL',
    `deleted` TINYINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_exam_paper_user` (`user_id`, `status`, `deleted`, `updated_at`),
    KEY `idx_exam_paper_kb` (`kb_id`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='智能组卷试卷主表（含 M3 统考预留字段）';

CREATE TABLE IF NOT EXISTS `exam_paper_question` (
    `id` BIGINT NOT NULL COMMENT '试卷题目明细 ID',
    `paper_id` BIGINT NOT NULL COMMENT '所属试卷 ID',
    `bank_question_id` BIGINT DEFAULT NULL COMMENT '关联题库题目 ID（抽题或审核沉淀后关联）',
    `order_no` INT NOT NULL DEFAULT 1 COMMENT '题号顺序',
    `question_type` VARCHAR(32) NOT NULL COMMENT '7 类题型枚举',
    `difficulty` VARCHAR(16) NOT NULL DEFAULT 'MEDIUM' COMMENT '4 级难度枚举',
    `score` DECIMAL(5,1) NOT NULL DEFAULT 5.0 COMMENT '本题分值',
    `stem` LONGTEXT NOT NULL COMMENT '题干',
    `options_json` JSON DEFAULT NULL COMMENT '选择题选项 JSON',
    `standard_answer_json` JSON NOT NULL COMMENT '标准答案 JSON（考前作答接口必须剔除）',
    `analysis` LONGTEXT DEFAULT NULL COMMENT '解析（考前作答接口必须剔除）',
    `scoring_rubric_json` JSON DEFAULT NULL COMMENT '结构化得分点 JSON（考前作答接口必须剔除）',
    `knowledge_node_ids_json` JSON DEFAULT NULL COMMENT '关联知识节点 ID 数组',
    `source_anchors_json` JSON DEFAULT NULL COMMENT '原文来源锚点数组',
    `source_origin` VARCHAR(24) NOT NULL DEFAULT 'AI_GENERATED' COMMENT 'AI_GENERATED / QUESTION_BANK / USER_EDITED',
    `consistency_status` VARCHAR(24) NOT NULL DEFAULT 'PASSED' COMMENT 'PASSED / AUTO_FIXED / WARNING',
    `consistency_notes` VARCHAR(500) DEFAULT NULL COMMENT '结构化一致性校验说明',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_paper_question_order` (`paper_id`, `order_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='试卷题目明细表（支持考前预览编辑与单题重生成）';
