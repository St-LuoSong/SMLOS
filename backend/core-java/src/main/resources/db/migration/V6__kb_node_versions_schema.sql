-- TASK-015: 知识节点在线文档不可变版本历史快照表（REQ-003 2.6 / ADR-007）
CREATE TABLE IF NOT EXISTS `kb_node_version` (
    `id` BIGINT NOT NULL,
    `kb_id` BIGINT NOT NULL COMMENT '所属知识库 ID',
    `node_id` BIGINT NOT NULL COMMENT '所属知识节点 ID',
    `version_no` INT NOT NULL COMMENT '对应的乐观锁版本号',
    `title` VARCHAR(255) NOT NULL COMMENT '该版本标题快照',
    `summary` TEXT DEFAULT NULL COMMENT '该版本摘要快照',
    `content_markdown` LONGTEXT DEFAULT NULL COMMENT '该版本 Markdown 正文快照',
    `content_json` JSON DEFAULT NULL COMMENT '该版本 Tiptap ProseMirror JSON 快照',
    `change_summary` VARCHAR(255) DEFAULT NULL COMMENT '本次保存或回滚说明',
    `editor_user_id` BIGINT NOT NULL COMMENT '编辑人用户 ID',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_kb_node_ver_node` (`node_id`, `version_no`),
    KEY `idx_kb_node_ver_kb` (`kb_id`, `node_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识节点在线文档历史版本快照表';
