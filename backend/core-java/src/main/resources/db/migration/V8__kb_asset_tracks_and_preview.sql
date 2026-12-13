-- TASK-018. Keep node IDs and version history intact. Never infer ownership from the last editor.
ALTER TABLE kb_node
    ADD COLUMN asset_origin VARCHAR(16) NOT NULL DEFAULT 'SOURCE',
    ADD COLUMN doc_format VARCHAR(32) NULL,
    ADD COLUMN created_by BIGINT NULL COMMENT 'NULL for generated nodes and unknown legacy authors',
    ADD INDEX idx_kb_node_track (kb_id, deleted, asset_origin, parent_id, sort_order);

UPDATE kb_node
SET asset_origin = 'NATIVE', doc_format = 'RICH_TEXT', updated_at = updated_at
WHERE is_user_edited = 1;

UPDATE kb_node n
INNER JOIN kb_node_version v ON v.node_id = n.id AND v.kb_id = n.kb_id
SET n.asset_origin = 'NATIVE', n.doc_format = 'RICH_TEXT', n.is_user_edited = 1, n.updated_at = n.updated_at
WHERE n.asset_origin = 'SOURCE';

ALTER TABLE kb_source_file
    ADD COLUMN preview_status VARCHAR(16) NOT NULL DEFAULT 'IDLE',
    ADD COLUMN preview_attempt CHAR(36) NULL,
    ADD COLUMN preview_changed_at DATETIME(3) NULL;
