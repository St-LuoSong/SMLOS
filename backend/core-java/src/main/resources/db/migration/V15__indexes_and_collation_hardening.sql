-- V15: 高频查询索引补齐与 V13/V14 字符集排序规则统一（对齐 V1~V11 utf8mb4_0900_ai_ci）

-- 1. 补齐高频业务查询缺失索引，避免随着数据增长退化为全表扫描
CREATE INDEX idx_async_task_kb_created ON async_task (kb_id, created_at);
CREATE INDEX idx_exam_attempt_paper_status ON exam_attempt (paper_id, status);
CREATE INDEX idx_chat_session_kb_updated ON chat_session (kb_id, updated_at);
CREATE INDEX idx_vocab_book_source_kb ON vocab_book (source_kb_id);
CREATE INDEX idx_vocab_review_log_user_word ON vocab_review_log (user_id, word_id);

-- 2. 统一 V13 / V14 表字符集排序规则至 utf8mb4_0900_ai_ci，消除跨表字符串 JOIN 混排隐患
ALTER TABLE exam_template CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
ALTER TABLE vocab_word CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
ALTER TABLE vocab_book CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
ALTER TABLE vocab_book_word CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
ALTER TABLE vocab_user_progress CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
ALTER TABLE vocab_review_log CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
ALTER TABLE vocab_ai_content CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
ALTER TABLE vocab_user_preference CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
