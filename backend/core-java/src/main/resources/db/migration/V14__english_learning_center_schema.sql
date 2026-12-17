-- =============================================================================
-- SMLOS V2 M7 英语学习中心数据库表结构（V14）
-- 关联需求：REQ-011 / TASK-025 / TASK-026 / ADR-018
-- 说明：
--   1. vocab_word 存储 MIT 协议 ECDICT 考试标签词集（cet4/cet6/ky/ielts/toefl/zk/gk/gre）；
--   2. vocab_user_progress 按 (user_id, word_id) 全局唯一，实现同词跨词库进度互通，
--      并预留 SM-2 动态调度字段（ease_factor / interval_minutes），二期零改表升级；
--   3. vocab_ai_content 预留按词全局缓存 AI 助记与通用例句（TASK-026）。
-- =============================================================================

CREATE TABLE IF NOT EXISTS `vocab_word` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '词条主键 ID',
    `word` VARCHAR(64) NOT NULL COMMENT '英文原词',
    `word_lower` VARCHAR(64) NOT NULL COMMENT '全小写规范词形（用于去重与查词）',
    `phonetic` VARCHAR(128) DEFAULT NULL COMMENT 'IPA 音标',
    `pos` VARCHAR(128) DEFAULT NULL COMMENT '词性分布',
    `translation` VARCHAR(1500) NOT NULL COMMENT '中文释义',
    `definition` VARCHAR(1500) DEFAULT NULL COMMENT '英文释义',
    `tags` VARCHAR(128) DEFAULT NULL COMMENT '考试标签（空格分隔：cet4 cet6 ky ielts toefl zk gk gre）',
    `collins` TINYINT NOT NULL DEFAULT 0 COMMENT '柯林斯星级',
    `oxford` TINYINT NOT NULL DEFAULT 0 COMMENT '牛津核心3000标记',
    `bnc` INT NOT NULL DEFAULT 0 COMMENT 'BNC 词频排名',
    `frq` INT NOT NULL DEFAULT 0 COMMENT '当代语料词频排名',
    `exchange` VARCHAR(512) DEFAULT NULL COMMENT 'ECDICT 词形变化字段（供知识库提词词形还原）',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_vocab_word_lower` (`word_lower`),
    KEY `idx_vocab_word_tags` (`tags`),
    KEY `idx_vocab_word_frq` (`frq`, `bnc`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ECDICT（MIT）核心词典库';

CREATE TABLE IF NOT EXISTS `vocab_book` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '词库/单词本主键 ID',
    `scope` VARCHAR(16) NOT NULL DEFAULT 'USER' COMMENT '作用域：SYSTEM / USER',
    `owner_user_id` BIGINT DEFAULT NULL COMMENT '所属用户 ID（SYSTEM 为 NULL）',
    `code` VARCHAR(64) DEFAULT NULL COMMENT '系统词库幂等标识码（如 SYS_CET4）',
    `name` VARCHAR(128) NOT NULL COMMENT '词库/单词本名称',
    `description` VARCHAR(500) DEFAULT NULL COMMENT '词库说明',
    `source_type` VARCHAR(24) NOT NULL DEFAULT 'BUILTIN' COMMENT '来源：BUILTIN / CUSTOM / KB_EXTRACTED',
    `source_kb_id` BIGINT DEFAULT NULL COMMENT '关联提取来源的知识库 ID',
    `cover_color` VARCHAR(32) NOT NULL DEFAULT 'indigo' COMMENT '封面主题色标记',
    `word_count` INT NOT NULL DEFAULT 0 COMMENT '词库总词量',
    `sort_order` INT NOT NULL DEFAULT 500 COMMENT '展示排序',
    `deleted` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '逻辑删除标记',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_vocab_book_code` (`code`),
    KEY `idx_vocab_book_scope_owner` (`scope`, `owner_user_id`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='内置考试词库与个人单词本';

CREATE TABLE IF NOT EXISTS `vocab_book_word` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `book_id` BIGINT NOT NULL COMMENT '所属词库/单词本 ID',
    `word_id` BIGINT NOT NULL COMMENT '词条 ID',
    `sort_order` INT NOT NULL DEFAULT 0 COMMENT '词库内学习顺序',
    `source_filename` VARCHAR(255) DEFAULT NULL COMMENT '知识库提词出处文件名',
    `source_page_no` INT DEFAULT NULL COMMENT '知识库提词出处页码',
    `source_snippet` VARCHAR(500) DEFAULT NULL COMMENT '知识库提词原句摘录',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_book_word` (`book_id`, `word_id`),
    KEY `idx_book_word_order` (`book_id`, `sort_order`, `id`),
    KEY `idx_book_word_word` (`word_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='词库与词条关联表（附知识库出处溯源）';

CREATE TABLE IF NOT EXISTS `vocab_user_progress` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL COMMENT '用户 ID',
    `word_id` BIGINT NOT NULL COMMENT '词条 ID（跨词库全局互通）',
    `status` VARCHAR(16) NOT NULL DEFAULT 'NEW' COMMENT '记忆状态：NEW / LEARNING / REVIEW / MASTERED',
    `stage` INT NOT NULL DEFAULT 0 COMMENT '固定艾宾浩斯阶梯档位（0..7）',
    `ease_factor` DECIMAL(4,2) NOT NULL DEFAULT 2.50 COMMENT 'SM-2 难易系数（二期平滑切换预留）',
    `interval_minutes` INT NOT NULL DEFAULT 0 COMMENT '当前复习间隔分钟数（SM-2 预留）',
    `repetitions` INT NOT NULL DEFAULT 0 COMMENT '连续成功回忆次数',
    `lapses` INT NOT NULL DEFAULT 0 COMMENT '累计遗忘/拼错次数',
    `correct_streak` INT NOT NULL DEFAULT 0 COMMENT '当前连续正确次数',
    `last_mode` VARCHAR(16) DEFAULT NULL COMMENT '最近训练模式：CARD / DICTATION / LISTENING',
    `last_outcome` VARCHAR(16) DEFAULT NULL COMMENT '最近判定：KNOW / FUZZY / FORGOT',
    `last_reviewed_at` DATETIME DEFAULT NULL COMMENT '最近复习时间',
    `next_review_at` DATETIME DEFAULT NULL COMMENT '下次到期复习时间',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_vocab_user_word` (`user_id`, `word_id`),
    KEY `idx_vocab_user_due` (`user_id`, `next_review_at`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户单词记忆进度表（跨词库全局共享 + SM-2 预留）';

CREATE TABLE IF NOT EXISTS `vocab_review_log` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `word_id` BIGINT NOT NULL,
    `book_id` BIGINT DEFAULT NULL,
    `mode` VARCHAR(16) NOT NULL COMMENT 'CARD / DICTATION / LISTENING',
    `outcome` VARCHAR(16) NOT NULL COMMENT 'KNOW / FUZZY / FORGOT',
    `typed_answer` VARCHAR(128) DEFAULT NULL COMMENT '默写/听写输入记录',
    `response_ms` INT DEFAULT NULL COMMENT '作答耗时毫秒',
    `scheduler_algo` VARCHAR(24) NOT NULL DEFAULT 'FIXED_LADDER' COMMENT 'FIXED_LADDER / SM2',
    `prev_stage` INT NOT NULL DEFAULT 0,
    `next_stage` INT NOT NULL DEFAULT 0,
    `reviewed_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_vocab_log_user_time` (`user_id`, `reviewed_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='英语学习复习日志（驱动打卡热力图与记忆保持率统计）';

CREATE TABLE IF NOT EXISTS `vocab_ai_content` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `word_id` BIGINT NOT NULL,
    `content_type` VARCHAR(24) NOT NULL COMMENT 'MNEMONIC / EXAMPLES',
    `payload_json` JSON NOT NULL,
    `model_name` VARCHAR(128) DEFAULT NULL,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_vocab_ai_word_type` (`word_id`, `content_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='按单词全局复用的 AI 助记与通用例句缓存（TASK-026）';

CREATE TABLE IF NOT EXISTS `vocab_user_preference` (
    `user_id` BIGINT NOT NULL PRIMARY KEY,
    `active_book_id` BIGINT DEFAULT NULL COMMENT '当前选中词库 ID',
    `daily_new_limit` INT NOT NULL DEFAULT 20 COMMENT '每日新词目标上限',
    `daily_review_limit` INT NOT NULL DEFAULT 60 COMMENT '每日复习队列上限',
    `voice_accent` VARCHAR(16) NOT NULL DEFAULT 'en-US' COMMENT 'Web Speech 发音口音（en-US / en-GB）',
    `speech_rate` DECIMAL(3,2) NOT NULL DEFAULT 1.00 COMMENT 'Web Speech 语速（0.60 ~ 1.40）',
    `scheduler_algo` VARCHAR(24) NOT NULL DEFAULT 'FIXED_LADDER' COMMENT '调度策略：FIXED_LADDER / SM2',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户英语学习偏好设置';
