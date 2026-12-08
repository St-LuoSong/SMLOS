-- =============================================================================
-- SMLOS 核心表扩展（V2）：用户偏好、设备会话管理与知识库共享注销约束预留
-- 关联需求：REQ-002（TASK-005）
-- =============================================================================

ALTER TABLE `sys_user`
    ADD COLUMN `preferences_json` JSON DEFAULT NULL COMMENT '隐私与通知偏好 JSON' AFTER `theme_preference`;

ALTER TABLE `knowledge_base`
    ADD COLUMN `shared_group_count` INT NOT NULL DEFAULT 0 COMMENT '已共享给工作组数量（非 0 时阻止所有者直接注销账号）' AFTER `is_archived`;

CREATE TABLE IF NOT EXISTS `user_session` (
    `id` BIGINT NOT NULL COMMENT '会话 ID',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID',
    `access_jti` VARCHAR(64) NOT NULL COMMENT '当前 Access Token JTI',
    `refresh_jti` VARCHAR(64) NOT NULL COMMENT '当前 Refresh Token JTI',
    `device_info` VARCHAR(255) DEFAULT NULL COMMENT '设备/浏览器摘要',
    `ip_address` VARCHAR(64) DEFAULT NULL COMMENT '最近登录或刷新 IP',
    `revoked` TINYINT NOT NULL DEFAULT 0 COMMENT '是否已撤销：0活跃 1已撤销',
    `expires_at` DATETIME(3) NOT NULL COMMENT '会话/Refresh 过期时间',
    `last_active_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_session_access_jti` (`access_jti`),
    UNIQUE KEY `uk_user_session_refresh_jti` (`refresh_jti`),
    KEY `idx_user_session_user` (`user_id`, `revoked`, `expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户登录设备会话表';
