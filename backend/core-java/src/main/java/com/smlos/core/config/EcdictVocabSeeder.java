package com.smlos.core.config;

import com.smlos.core.entity.VocabBook;
import com.smlos.core.mapper.VocabBookMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * 幂等导入 MIT 协议 ECDICT 考试标签词集（14,930 词）及 6 套系统内置考试词库（TASK-025 / ADR-018）。
 * 采用多行 VALUES 块插 + 单事务 + SmartInitializingSingleton，在 Tomcat 开放 HTTP 流量前约 1~2 秒完成冷启导入；
 * 后续重启检查已就绪则 <5ms 跳过。
 */
@Component
public class EcdictVocabSeeder implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(EcdictVocabSeeder.class);

    private record BuiltinBookDef(
            String code,
            String tag,
            String name,
            String description,
            String coverColor,
            int sortOrder
    ) {}

    private static final List<BuiltinBookDef> BUILTIN_BOOKS = List.of(
            new BuiltinBookDef("SYS_CET4", "cet4", "CET-4 大学英语四级核心",
                    "基于 MIT 协议 ECDICT 精选四级大纲核心词汇，按高频词序编排，适合夯实大学英语基础。", "indigo", 10),
            new BuiltinBookDef("SYS_CET6", "cet6", "CET-6 大学英语六级核心",
                    "覆盖六级高频阅读、写作与听力核心词汇，衔接四级词汇实现平滑进阶。", "violet", 20),
            new BuiltinBookDef("SYS_KY", "ky", "考研英语大纲核心词",
                    "精选硕士研究生入学考试大纲词集，聚焦长难句高频学术词与熟词僻义。", "amber", 30),
            new BuiltinBookDef("SYS_IELTS", "ielts", "IELTS 雅思高频核心词",
                    "面向雅思听说读写全科高频场景词，配合听写与默写模式强化音形联动。", "emerald", 40),
            new BuiltinBookDef("SYS_TOEFL", "toefl", "TOEFL 托福学术核心词",
                    "覆盖托福学科讲座与阅读核心词汇，助你攻克学术英语文献。", "sky", 50),
            new BuiltinBookDef("SYS_GRE", "gre", "GRE 研究生学术进阶词",
                    "高阶学术与专业文献词汇库，适合科研阅读与高强度词汇拓展。", "rose", 60)
    );

    private record CsvWordRow(
            String word,
            String wordLower,
            String phonetic,
            String pos,
            String translation,
            String definition,
            String tags,
            int collins,
            int oxford,
            int bnc,
            int frq,
            String exchange
    ) {}

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final VocabBookMapper bookMapper;
    private final boolean seedEnabled;

    public EcdictVocabSeeder(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            VocabBookMapper bookMapper,
            @Value("${smlos.vocab.seed-enabled:true}") boolean seedEnabled
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.bookMapper = bookMapper;
        this.seedEnabled = seedEnabled;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!seedEnabled) {
            return;
        }
        try {
            seedIfNeeded();
        } catch (Exception ex) {
            log.warn("EcdictVocabSeeder skipped or failed: {}", ex.getMessage());
        }
    }

    public void seedIfNeeded() throws IOException {
        Integer existingWords = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM vocab_word", Integer.class);
        Integer existingSysBooks = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vocab_book WHERE scope = 'SYSTEM' AND deleted = 0 AND word_count > 0", Integer.class);
        if (existingWords != null && existingWords >= 14000
                && existingSysBooks != null && existingSysBooks >= BUILTIN_BOOKS.size()) {
            return;
        }

        ClassPathResource resource = new ClassPathResource("vocab/ecdict_exam_subset.csv.gz");
        if (!resource.exists()) {
            log.warn("ECDICT resource vocab/ecdict_exam_subset.csv.gz not found on classpath");
            return;
        }

        long started = System.currentTimeMillis();
        List<CsvWordRow> rows = readGzipCsv(resource);
        if (rows.isEmpty()) {
            return;
        }

        Integer totalSeeded = transactionTemplate.execute(status -> {
            // 1. 多行 VALUES 块插（每批 400 行，38 条 SQL 写入 14,930 词）
            bulkInsertWords(rows);

            // 2. 加载 word_lower -> id 映射
            Map<String, Long> wordIdMap = new HashMap<>(rows.size() * 2);
            jdbcTemplate.query("SELECT id, word_lower FROM vocab_word", rs -> {
                wordIdMap.put(rs.getString(2), rs.getLong(1));
            });

            // 3. 按高频重要度排序，幂等创建 6 套系统内置词库并多行块插关联表
            Comparator<CsvWordRow> highFreqOrder = Comparator
                    .comparingInt((CsvWordRow r) -> -r.oxford)
                    .thenComparingInt(r -> -r.collins)
                    .thenComparingInt(r -> r.frq > 0 ? r.frq : 999999)
                    .thenComparingInt(r -> r.bnc > 0 ? r.bnc : 999999)
                    .thenComparing(r -> r.wordLower);

            for (BuiltinBookDef def : BUILTIN_BOOKS) {
                Long bookId = ensureSystemBook(def);
                List<CsvWordRow> matched = new ArrayList<>();
                for (CsvWordRow r : rows) {
                    if (hasTag(r.tags, def.tag)) {
                        matched.add(r);
                    }
                }
                matched.sort(highFreqOrder);

                List<long[]> pairs = new ArrayList<>(matched.size());
                int order = 1;
                for (CsvWordRow r : matched) {
                    Long wid = wordIdMap.get(r.wordLower);
                    if (wid != null) {
                        pairs.add(new long[]{bookId, wid, order++});
                    }
                }
                bulkInsertBookWords(pairs);
                jdbcTemplate.update(
                        "UPDATE vocab_book SET word_count = (SELECT COUNT(*) FROM vocab_book_word WHERE book_id = ?) WHERE id = ?",
                        bookId, bookId
                );
            }
            return wordIdMap.size();
        });

        long costMs = System.currentTimeMillis() - started;
        log.info("EcdictVocabSeeder initialized {} MIT ECDICT exam words and {} system books in {} ms",
                totalSeeded, BUILTIN_BOOKS.size(), costMs);
    }

    private void bulkInsertWords(List<CsvWordRow> rows) {
        final int chunkSize = 400;
        for (int i = 0; i < rows.size(); i += chunkSize) {
            List<CsvWordRow> batch = rows.subList(i, Math.min(i + chunkSize, rows.size()));
            StringBuilder sql = new StringBuilder(batch.size() * 32 + 128);
            sql.append("INSERT IGNORE INTO vocab_word ")
                    .append("(word, word_lower, phonetic, pos, translation, definition, tags, collins, oxford, bnc, frq, exchange) VALUES ");
            Object[] args = new Object[batch.size() * 12];
            int p = 0;
            for (int j = 0; j < batch.size(); j++) {
                if (j > 0) sql.append(',');
                sql.append("(?,?,?,?,?,?,?,?,?,?,?,?)");
                CsvWordRow r = batch.get(j);
                args[p++] = r.word;
                args[p++] = r.wordLower;
                args[p++] = emptyToNull(r.phonetic);
                args[p++] = emptyToNull(r.pos);
                args[p++] = r.translation;
                args[p++] = emptyToNull(r.definition);
                args[p++] = emptyToNull(r.tags);
                args[p++] = r.collins;
                args[p++] = r.oxford;
                args[p++] = r.bnc;
                args[p++] = r.frq;
                args[p++] = emptyToNull(r.exchange);
            }
            jdbcTemplate.update(sql.toString(), args);
        }
    }

    private void bulkInsertBookWords(List<long[]> pairs) {
        final int chunkSize = 1000;
        for (int i = 0; i < pairs.size(); i += chunkSize) {
            List<long[]> batch = pairs.subList(i, Math.min(i + chunkSize, pairs.size()));
            StringBuilder sql = new StringBuilder(batch.size() * 10 + 96);
            sql.append("INSERT IGNORE INTO vocab_book_word (book_id, word_id, sort_order) VALUES ");
            Object[] args = new Object[batch.size() * 3];
            int p = 0;
            for (int j = 0; j < batch.size(); j++) {
                if (j > 0) sql.append(',');
                sql.append("(?,?,?)");
                long[] row = batch.get(j);
                args[p++] = row[0];
                args[p++] = row[1];
                args[p++] = (int) row[2];
            }
            jdbcTemplate.update(sql.toString(), args);
        }
    }

    private Long ensureSystemBook(BuiltinBookDef def) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM vocab_book WHERE code = ? LIMIT 1", Long.class, def.code);
        if (!ids.isEmpty()) {
            return ids.get(0);
        }
        VocabBook book = new VocabBook();
        book.setScope("SYSTEM");
        book.setOwnerUserId(null);
        book.setCode(def.code);
        book.setName(def.name);
        book.setDescription(def.description);
        book.setSourceType("BUILTIN");
        book.setCoverColor(def.coverColor);
        book.setWordCount(0);
        book.setSortOrder(def.sortOrder);
        bookMapper.insert(book);
        return book.getId();
    }

    private boolean hasTag(String tags, String target) {
        if (tags == null || tags.isBlank()) return false;
        for (String t : tags.split("\\s+")) {
            if (target.equalsIgnoreCase(t)) return true;
        }
        return false;
    }

    private List<CsvWordRow> readGzipCsv(ClassPathResource resource) throws IOException {
        List<CsvWordRow> out = new ArrayList<>(16000);
        try (GZIPInputStream gzis = new GZIPInputStream(resource.getInputStream());
             BufferedReader reader = new BufferedReader(new InputStreamReader(gzis, StandardCharsets.UTF_8))) {
            readCsvRecord(reader);
            List<String> cols;
            while ((cols = readCsvRecord(reader)) != null) {
                if (cols.size() < 12) continue;
                String word = cols.get(0).trim();
                String wordLower = cols.get(1).trim().toLowerCase(Locale.ROOT);
                String translation = cols.get(4).trim();
                if (word.isEmpty() || wordLower.isEmpty() || translation.isEmpty()) continue;
                out.add(new CsvWordRow(
                        truncate(word, 64),
                        truncate(wordLower, 64),
                        truncate(cols.get(2).trim(), 128),
                        truncate(cols.get(3).trim(), 128),
                        truncate(translation, 1500),
                        truncate(cols.get(5).trim(), 1500),
                        truncate(cols.get(6).trim(), 128),
                        parseIntSafe(cols.get(7)),
                        parseIntSafe(cols.get(8)),
                        parseIntSafe(cols.get(9)),
                        parseIntSafe(cols.get(10)),
                        truncate(cols.get(11).trim(), 512)
                ));
            }
        }
        return out;
    }

    private List<String> readCsvRecord(BufferedReader reader) throws IOException {
        List<String> fields = new ArrayList<>(12);
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        int ch = reader.read();
        if (ch == -1) return null;

        while (ch != -1) {
            if (inQuotes) {
                if (ch == '"') {
                    reader.mark(1);
                    int next = reader.read();
                    if (next == '"') {
                        cur.append('"');
                    } else {
                        inQuotes = false;
                        if (next != -1) {
                            ch = next;
                            continue;
                        }
                        break;
                    }
                } else {
                    cur.append((char) ch);
                }
            } else {
                if (ch == '"') {
                    inQuotes = true;
                } else if (ch == ',') {
                    fields.add(cur.toString());
                    cur.setLength(0);
                } else if (ch == '\r') {
                    reader.mark(1);
                    int next = reader.read();
                    if (next != '\n' && next != -1) {
                        reader.reset();
                    }
                    fields.add(cur.toString());
                    return fields;
                } else if (ch == '\n') {
                    fields.add(cur.toString());
                    return fields;
                } else {
                    cur.append((char) ch);
                }
            }
            ch = reader.read();
        }
        fields.add(cur.toString());
        return fields;
    }

    private int parseIntSafe(String raw) {
        if (raw == null || raw.isBlank()) return 0;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private String emptyToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }
}
