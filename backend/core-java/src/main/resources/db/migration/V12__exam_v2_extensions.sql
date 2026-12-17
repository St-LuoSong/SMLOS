-- =============================================================================
-- SMLOS V2 M6 智能组卷引擎五项扩展（V12）
-- 关联需求：REQ-012 / TASK-023 / ADR-019
-- 扩展项：多知识库联合出卷（kb_ids_json）、大题分区（layout_json + section_no）、
--         预留模板关联外键（template_id，供 TASK-024 复用）；PROGRAMMING 题型复用既有 VARCHAR(32)
-- =============================================================================

ALTER TABLE `exam_paper`
    ADD COLUMN `template_id` BIGINT DEFAULT NULL COMMENT '关联试题模板 ID（TASK-024）' AFTER `kb_id`,
    ADD COLUMN `kb_ids_json` JSON DEFAULT NULL COMMENT '多知识库联合出卷 ID 数组' AFTER `template_id`,
    ADD COLUMN `layout_json` JSON DEFAULT NULL COMMENT '大题分区结构 JSON' AFTER `config_json`,
    ADD KEY `idx_exam_paper_template` (`template_id`, `deleted`);

ALTER TABLE `exam_paper_question`
    ADD COLUMN `section_no` INT NOT NULL DEFAULT 1 COMMENT '所属大题分区序号（1-based）' AFTER `order_no`,
    ADD KEY `idx_paper_question_section` (`paper_id`, `section_no`, `order_no`);

UPDATE `exam_paper`
SET `kb_ids_json` = JSON_ARRAY(CAST(`kb_id` AS CHAR))
WHERE `kb_ids_json` IS NULL AND `kb_id` IS NOT NULL;
