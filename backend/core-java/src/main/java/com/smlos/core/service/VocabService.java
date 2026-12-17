package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.VocabDtos;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.VocabBook;
import com.smlos.core.entity.VocabBookWord;
import com.smlos.core.entity.VocabReviewLog;
import com.smlos.core.entity.VocabUserPreference;
import com.smlos.core.entity.VocabUserProgress;
import com.smlos.core.entity.VocabWord;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.VocabBookMapper;
import com.smlos.core.mapper.VocabBookWordMapper;
import com.smlos.core.mapper.VocabReviewLogMapper;
import com.smlos.core.mapper.VocabUserPreferenceMapper;
import com.smlos.core.mapper.VocabUserProgressMapper;
import com.smlos.core.mapper.VocabWordMapper;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.service.vocab.FixedEbbinghausLadderStrategy;
import com.smlos.core.service.vocab.VocabScheduleStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 英语学习中心业务服务（TASK-025 / REQ-011 / ADR-018）：
 * - 内置 MIT ECDICT 6 套考试词库 + 自建/知识库提词单词本
 * - (user_id × word_id) 全局互通学习进度
 * - 每日复习优先 + 新词限额队列 + 固定艾宾浩斯阶梯调度（预留 TASK-026 SM-2 平滑切换）
 */
@Service
public class VocabService {

    private static final Logger log = LoggerFactory.getLogger(VocabService.class);

    public static final Set<String> VALID_MODES = Set.of("CARD", "DICTATION", "LISTENING");
    public static final Set<String> VALID_OUTCOMES = Set.of("KNOW", "FUZZY", "FORGOT");
    public static final Set<String> VALID_ACCENTS = Set.of("en-US", "en-GB");
    private static final Pattern EN_TOKEN_PATTERN = Pattern.compile("\\b[A-Za-z]{3,28}\\b");

    private final VocabWordMapper wordMapper;
    private final VocabBookMapper bookMapper;
    private final VocabBookWordMapper bookWordMapper;
    private final VocabUserProgressMapper progressMapper;
    private final VocabReviewLogMapper reviewLogMapper;
    private final VocabUserPreferenceMapper preferenceMapper;
    private final KnowledgeBaseService knowledgeBaseService;
    private final KbSourceFileMapper kbSourceFileMapper;
    private final KbNodeMapper kbNodeMapper;
    private final AiPythonClient aiPythonClient;
    private final JdbcTemplate jdbcTemplate;
    private final Map<String, VocabScheduleStrategy> scheduleStrategies;

    // 懒加载缓存：ECDICT exchange 屈折词形 -> 规范原形 word_lower
    private volatile Map<String, String> exchangeInflectionIndex;

    public VocabService(
            VocabWordMapper wordMapper,
            VocabBookMapper bookMapper,
            VocabBookWordMapper bookWordMapper,
            VocabUserProgressMapper progressMapper,
            VocabReviewLogMapper reviewLogMapper,
            VocabUserPreferenceMapper preferenceMapper,
            KnowledgeBaseService knowledgeBaseService,
            KbSourceFileMapper kbSourceFileMapper,
            KbNodeMapper kbNodeMapper,
            AiPythonClient aiPythonClient,
            JdbcTemplate jdbcTemplate,
            List<VocabScheduleStrategy> strategies
    ) {
        this.wordMapper = wordMapper;
        this.bookMapper = bookMapper;
        this.bookWordMapper = bookWordMapper;
        this.progressMapper = progressMapper;
        this.reviewLogMapper = reviewLogMapper;
        this.preferenceMapper = preferenceMapper;
        this.knowledgeBaseService = knowledgeBaseService;
        this.kbSourceFileMapper = kbSourceFileMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.aiPythonClient = aiPythonClient;
        this.jdbcTemplate = jdbcTemplate;
        Map<String, VocabScheduleStrategy> map = new HashMap<>();
        if (strategies != null) {
            for (VocabScheduleStrategy s : strategies) {
                map.put(s.algorithmCode(), s);
            }
        }
        this.scheduleStrategies = map;
    }

    public VocabDtos.VocabOverviewResponse getOverview(AuthenticatedUser currentUser) {
        List<VocabDtos.VocabBookDto> books = listBooksWithProgress(currentUser);
        VocabUserPreference pref = ensurePreference(currentUser.userId(), books);
        VocabDtos.VocabBookDto activeBook = resolveActiveBook(pref, books);
        VocabDtos.OverviewStatsDto stats = computeOverviewStats(currentUser.userId(), activeBook != null ? Long.parseLong(activeBook.id()) : null);
        return new VocabDtos.VocabOverviewResponse(
                toPreferenceDto(pref, activeBook != null ? activeBook.id() : null),
                stats,
                activeBook,
                books
        );
    }

    @Transactional
    public VocabDtos.VocabPreferenceDto updatePreference(
            AuthenticatedUser currentUser,
            VocabDtos.UpdatePreferenceRequest req
    ) {
        VocabUserPreference pref = preferenceMapper.selectById(currentUser.userId());
        boolean isNew = (pref == null);
        if (isNew) {
            pref = new VocabUserPreference();
            pref.setUserId(currentUser.userId());
            pref.setDailyNewLimit(20);
            pref.setDailyReviewLimit(60);
            pref.setVoiceAccent("en-US");
            pref.setSpeechRate(new BigDecimal("1.00"));
            pref.setSchedulerAlgo(FixedEbbinghausLadderStrategy.ALGO_CODE);
        }

        if (req.activeBookId() != null && !req.activeBookId().isBlank()) {
            Long bookId = parseRequiredId(req.activeBookId(), "无效的词库 ID");
            requireReadableBook(currentUser, bookId);
            pref.setActiveBookId(bookId);
        }
        if (req.dailyNewLimit() != null) {
            pref.setDailyNewLimit(req.dailyNewLimit());
        }
        if (req.dailyReviewLimit() != null) {
            pref.setDailyReviewLimit(req.dailyReviewLimit());
        }
        if (req.voiceAccent() != null && !req.voiceAccent().isBlank()) {
            String accent = req.voiceAccent().trim();
            if (!VALID_ACCENTS.contains(accent)) {
                throw BusinessException.badRequest(40091, "发音口音仅支持 en-US（美音）或 en-GB（英音）");
            }
            pref.setVoiceAccent(accent);
        }
        if (req.speechRate() != null) {
            pref.setSpeechRate(BigDecimal.valueOf(req.speechRate()).setScale(2, RoundingMode.HALF_UP));
        }

        if (isNew) {
            preferenceMapper.insert(pref);
        } else {
            preferenceMapper.updateById(pref);
        }
        return toPreferenceDto(pref, pref.getActiveBookId() != null ? String.valueOf(pref.getActiveBookId()) : null);
    }

    public List<VocabDtos.VocabBookDto> listBooksWithProgress(AuthenticatedUser currentUser) {
        List<VocabBook> books = bookMapper.selectList(
                new LambdaQueryWrapper<VocabBook>()
                        .and(w -> w.eq(VocabBook::getScope, "SYSTEM")
                                .or(u -> u.eq(VocabBook::getScope, "USER")
                                        .eq(VocabBook::getOwnerUserId, currentUser.userId())))
                        .orderByAsc(VocabBook::getSortOrder)
                        .orderByDesc(VocabBook::getCreatedAt)
                        .orderByAsc(VocabBook::getId)
        );
        if (books.isEmpty()) {
            return List.of();
        }

        // 一次聚合查询全部词库在本用户的全局互通掌握度与到期复习量
        Map<Long, int[]> progressMap = new HashMap<>();
        String sql = """
                SELECT vbw.book_id,
                       SUM(CASE WHEN vup.status = 'MASTERED' THEN 1 ELSE 0 END) AS mastered_cnt,
                       SUM(CASE WHEN vup.status = 'LEARNING' THEN 1 ELSE 0 END) AS learning_cnt,
                       SUM(CASE WHEN vup.status = 'REVIEW' THEN 1 ELSE 0 END) AS review_cnt,
                       SUM(CASE WHEN vup.status IS NOT NULL AND vup.status <> 'NEW'
                                     AND vup.next_review_at IS NOT NULL AND vup.next_review_at <= NOW()
                                THEN 1 ELSE 0 END) AS due_cnt
                FROM vocab_book_word vbw
                INNER JOIN vocab_user_progress vup
                        ON vup.word_id = vbw.word_id AND vup.user_id = ?
                GROUP BY vbw.book_id
                """;
        jdbcTemplate.query(sql, rs -> {
            long bid = rs.getLong("book_id");
            progressMap.put(bid, new int[]{
                    rs.getInt("mastered_cnt"),
                    rs.getInt("learning_cnt"),
                    rs.getInt("review_cnt"),
                    rs.getInt("due_cnt")
            });
        }, currentUser.userId());

        return books.stream()
                .map(b -> toBookDto(currentUser, b, progressMap.getOrDefault(b.getId(), new int[]{0, 0, 0, 0})))
                .toList();
    }

    public VocabDtos.BookWordsPageResponse listBookWords(
            AuthenticatedUser currentUser,
            Long bookId,
            int page,
            int pageSize,
            String keyword,
            String statusFilter
    ) {
        VocabBook book = requireReadableBook(currentUser, bookId);
        int safePage = Math.max(1, page);
        int safeSize = Math.max(10, Math.min(pageSize, 100));
        int offset = (safePage - 1) * safeSize;

        StringBuilder where = new StringBuilder(" WHERE vbw.book_id = ? ");
        List<Object> args = new ArrayList<>();
        args.add(bookId);

        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
            where.append(" AND (vw.word_lower LIKE ? OR vw.translation LIKE ?) ");
            args.add(like);
            args.add(like);
        }
        String sf = statusFilter != null ? statusFilter.trim().toUpperCase(Locale.ROOT) : "ALL";
        if ("NEW".equals(sf)) {
            where.append(" AND (vup.id IS NULL OR vup.status = 'NEW') ");
        } else if (Set.of("LEARNING", "REVIEW", "MASTERED").contains(sf)) {
            where.append(" AND vup.status = ? ");
            args.add(sf);
        } else if ("DUE".equals(sf)) {
            where.append(" AND vup.status IS NOT NULL AND vup.status <> 'NEW' AND vup.next_review_at <= NOW() ");
        }

        List<Object> countArgs = new ArrayList<>();
        countArgs.add(currentUser.userId());
        countArgs.addAll(args);
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vocab_book_word vbw "
                        + "INNER JOIN vocab_word vw ON vw.id = vbw.word_id "
                        + "LEFT JOIN vocab_user_progress vup ON vup.word_id = vw.id AND vup.user_id = ? "
                        + where,
                Long.class,
                countArgs.toArray()
        );

        List<Object> queryArgs = new ArrayList<>();
        queryArgs.add(currentUser.userId());
        queryArgs.addAll(args);
        queryArgs.add(safeSize);
        queryArgs.add(offset);

        String dataSql = """
                SELECT vw.id, vw.word, vw.phonetic, vw.pos, vw.translation, vw.definition,
                       vw.tags, vw.collins, vw.oxford,
                       COALESCE(vup.status, 'NEW') AS user_status,
                       COALESCE(vup.stage, 0) AS stage,
                       COALESCE(vup.ease_factor, 2.50) AS ease_factor,
                       COALESCE(vup.interval_minutes, 0) AS interval_minutes,
                       COALESCE(vup.repetitions, 0) AS repetitions,
                       COALESCE(vup.lapses, 0) AS lapses,
                       vup.next_review_at,
                       vbw.source_filename, vbw.source_page_no, vbw.source_snippet
                FROM vocab_book_word vbw
                INNER JOIN vocab_word vw ON vw.id = vbw.word_id
                LEFT JOIN vocab_user_progress vup ON vup.word_id = vw.id AND vup.user_id = ?
                """ + where + " ORDER BY vbw.sort_order ASC, vbw.id ASC LIMIT ? OFFSET ?";

        List<VocabDtos.VocabWordItemDto> items = jdbcTemplate.query(dataSql, (rs, rowNum) -> {
            java.sql.Timestamp ts = rs.getTimestamp("next_review_at");
            return new VocabDtos.VocabWordItemDto(
                    String.valueOf(rs.getLong("id")),
                    rs.getString("word"),
                    rs.getString("phonetic"),
                    rs.getString("pos"),
                    rs.getString("translation"),
                    rs.getString("definition"),
                    splitTags(rs.getString("tags")),
                    rs.getInt("collins"),
                    rs.getInt("oxford"),
                    rs.getString("user_status"),
                    rs.getInt("stage"),
                    rs.getBigDecimal("ease_factor").doubleValue(),
                    rs.getInt("interval_minutes"),
                    rs.getInt("repetitions"),
                    rs.getInt("lapses"),
                    ts != null ? ts.toLocalDateTime() : null,
                    rs.getString("source_filename"),
                    rs.getObject("source_page_no") != null ? rs.getInt("source_page_no") : null,
                    rs.getString("source_snippet")
            );
        }, queryArgs.toArray());

        VocabDtos.VocabBookDto bookDto = listBooksWithProgress(currentUser).stream()
                .filter(b -> b.id().equals(String.valueOf(book.getId())))
                .findFirst()
                .orElseGet(() -> toBookDto(currentUser, book, new int[]{0, 0, 0, 0}));

        return new VocabDtos.BookWordsPageResponse(bookDto, safePage, safeSize, total != null ? total : 0L, items);
    }

    public List<VocabDtos.VocabWordItemDto> searchDictionary(AuthenticatedUser currentUser, String q, int limit) {
        if (q == null || q.isBlank()) {
            return List.of();
        }
        String clean = q.trim().toLowerCase(Locale.ROOT);
        int safeLimit = Math.max(5, Math.min(limit, 50));
        String sql = """
                SELECT vw.id, vw.word, vw.phonetic, vw.pos, vw.translation, vw.definition,
                       vw.tags, vw.collins, vw.oxford,
                       COALESCE(vup.status, 'NEW') AS user_status,
                       COALESCE(vup.stage, 0) AS stage,
                       COALESCE(vup.ease_factor, 2.50) AS ease_factor,
                       COALESCE(vup.interval_minutes, 0) AS interval_minutes,
                       COALESCE(vup.repetitions, 0) AS repetitions,
                       COALESCE(vup.lapses, 0) AS lapses,
                       vup.next_review_at
                FROM vocab_word vw
                LEFT JOIN vocab_user_progress vup ON vup.word_id = vw.id AND vup.user_id = ?
                WHERE vw.word_lower LIKE ? OR vw.translation LIKE ?
                ORDER BY CASE WHEN vw.word_lower = ? THEN 0 WHEN vw.word_lower LIKE ? THEN 1 ELSE 2 END,
                         CASE WHEN vw.frq > 0 THEN vw.frq ELSE 999999 END ASC
                LIMIT ?
                """;
        String prefix = clean + "%";
        String contains = "%" + clean + "%";
        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            java.sql.Timestamp ts = rs.getTimestamp("next_review_at");
            return new VocabDtos.VocabWordItemDto(
                    String.valueOf(rs.getLong("id")),
                    rs.getString("word"),
                    rs.getString("phonetic"),
                    rs.getString("pos"),
                    rs.getString("translation"),
                    rs.getString("definition"),
                    splitTags(rs.getString("tags")),
                    rs.getInt("collins"),
                    rs.getInt("oxford"),
                    rs.getString("user_status"),
                    rs.getInt("stage"),
                    rs.getBigDecimal("ease_factor").doubleValue(),
                    rs.getInt("interval_minutes"),
                    rs.getInt("repetitions"),
                    rs.getInt("lapses"),
                    ts != null ? ts.toLocalDateTime() : null,
                    null, null, null
            );
        }, currentUser.userId(), contains, contains, clean, prefix, safeLimit);
    }

    @Transactional
    public VocabDtos.VocabBookDto createUserBook(
            AuthenticatedUser currentUser,
            VocabDtos.CreateWordBookRequest req
    ) {
        VocabBook book = new VocabBook();
        book.setScope("USER");
        book.setOwnerUserId(currentUser.userId());
        book.setName(req.name().trim());
        book.setDescription(trimToNull(req.description()));
        book.setSourceType("CUSTOM");
        book.setCoverColor(req.coverColor() != null && !req.coverColor().isBlank() ? req.coverColor().trim() : "indigo");
        book.setWordCount(0);
        book.setSortOrder(500);
        bookMapper.insert(book);

        if (req.initialWords() != null && !req.initialWords().isEmpty()) {
            addWordsToBookInternal(book.getId(), req.initialWords());
            refreshBookWordCount(book.getId());
            book = bookMapper.selectById(book.getId());
        }
        return toBookDto(currentUser, book, new int[]{0, 0, 0, 0});
    }

    @Transactional
    public VocabDtos.AddWordsResultResponse addWordsToBook(
            AuthenticatedUser currentUser,
            Long bookId,
            VocabDtos.AddWordsToBookRequest req
    ) {
        requireOwnedUserBook(currentUser, bookId);
        VocabDtos.AddWordsResultResponse res = addWordsToBookInternal(bookId, req.words());
        refreshBookWordCount(bookId);
        int total = countBookWords(bookId);
        return new VocabDtos.AddWordsResultResponse(res.addedCount(), res.skippedExistingCount(), res.unmatchedWords(), total);
    }

    @Transactional
    public void removeWordFromBook(AuthenticatedUser currentUser, Long bookId, Long wordId) {
        requireOwnedUserBook(currentUser, bookId);
        bookWordMapper.delete(
                new LambdaQueryWrapper<VocabBookWord>()
                        .eq(VocabBookWord::getBookId, bookId)
                        .eq(VocabBookWord::getWordId, wordId)
        );
        refreshBookWordCount(bookId);
    }

    @Transactional
    public void deleteUserBook(AuthenticatedUser currentUser, Long bookId) {
        requireOwnedUserBook(currentUser, bookId);
        bookMapper.deleteById(bookId);
        bookWordMapper.delete(new LambdaQueryWrapper<VocabBookWord>().eq(VocabBookWord::getBookId, bookId));
        // 若删除的是当前激活词库，重置用户偏好中的 activeBookId
        VocabUserPreference pref = preferenceMapper.selectById(currentUser.userId());
        if (pref != null && bookId.equals(pref.getActiveBookId())) {
            pref.setActiveBookId(null);
            preferenceMapper.updateById(pref);
        }
    }

    /**
     * 结合课程知识库一键提取生词生成专属单词本（TASK-025 / REQ-011 / ADR-018）：
     * 1. 强校验知识库读权限（未授权返回 403）；
     * 2. 调用无状态 ai-python 清洗 Qdrant 原件切片与 kb_node 文本并提取候选词与出处页码/原句；
     * 3. 结合 ECDICT exchange 词形还原索引去重匹配音标/释义；
     * 4. 支持 previewOnly 先行预览筛选，或直接落库创建 KB_EXTRACTED 专属单词本。
     */
    @Transactional
    public VocabDtos.ExtractFromKbResponse extractVocabFromKb(
            AuthenticatedUser currentUser,
            VocabDtos.ExtractFromKbRequest req
    ) {
        Long kbId = parseRequiredId(req.kbId(), "无效的知识库 ID");
        KnowledgeBase kb = knowledgeBaseService.requireReadableKb(currentUser, kbId);

        List<KbSourceFile> files = kbSourceFileMapper.selectList(
                new LambdaQueryWrapper<KbSourceFile>()
                        .eq(KbSourceFile::getKbId, kbId)
                        .orderByDesc(KbSourceFile::getCreatedAt)
                        .last("LIMIT 25")
        );
        List<KbNode> nodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getKbId, kbId)
                        .orderByAsc(KbNode::getSortOrder)
                        .last("LIMIT 120")
        );

        List<Map<String, Object>> passages = new ArrayList<>();
        for (KbNode node : nodes) {
            StringBuilder sb = new StringBuilder();
            if (node.getTitle() != null) sb.append(node.getTitle()).append('\n');
            if (node.getContentMarkdown() != null && !node.getContentMarkdown().isBlank()) {
                sb.append(node.getContentMarkdown());
            } else if (node.getSummary() != null) {
                sb.append(node.getSummary());
            }
            String txt = sb.toString().trim();
            if (!txt.isEmpty()) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("filename", node.getTitle() != null ? node.getTitle() : kb.getName());
                p.put("page_no", null);
                p.put("text", txt.length() > 12000 ? txt.substring(0, 12000) : txt);
                passages.add(p);
            }
        }

        List<Map<String, Object>> fileMetas = new ArrayList<>();
        for (KbSourceFile f : files) {
            if ("DONE".equalsIgnoreCase(f.getStage1Status()) || "COMPLETED".equalsIgnoreCase(f.getStage1Status())) {
                Map<String, Object> fm = new LinkedHashMap<>();
                fm.put("file_id", String.valueOf(f.getId()));
                fm.put("filename", f.getOriginalFilename());
                fileMetas.add(fm);
            }
        }

        // 调用 ai-python 无状态提取候选词（若 ai-python 暂不可用则自动降级本地文本提取）
        int scannedPassages = passages.size();
        List<RawCandidate> rawCandidates = extractRawCandidatesViaPythonOrFallback(kbId, passages, fileMetas);
        if (rawCandidates.isEmpty()) {
            throw BusinessException.badRequest(40092, "所选知识库暂无可提取的英文正文内容，请先上传英文课件/PDF 并等待解析完成");
        }

        Map<String, String> inflectionIndex = getOrBuildExchangeIndex();
        boolean excludeBasicZk = Boolean.TRUE.equals(req.excludeBasicZk());
        boolean excludeMastered = Boolean.TRUE.equals(req.excludeMastered());
        Set<String> filterTagSet = new HashSet<>();
        if (req.filterTags() != null) {
            for (String t : req.filterTags()) {
                if (t != null && !t.isBlank()) filterTagSet.add(t.trim().toLowerCase(Locale.ROOT));
            }
        }
        int maxWords = req.maxWords() != null ? Math.max(10, Math.min(req.maxWords(), 300)) : 80;

        // 将所有候选词经 ECDICT exchange + 规则候选归并到标准 word_lower
        Map<String, RawCandidate> mergedByLemma = new LinkedHashMap<>();
        Set<String> lookupLowers = new LinkedHashSet<>();
        for (RawCandidate rc : rawCandidates) {
            String resolved = resolveLemmaViaExchange(rc.token, rc.lemmaCandidates, inflectionIndex);
            lookupLowers.add(resolved);
            lookupLowers.add(rc.token);
            for (String cand : rc.lemmaCandidates) {
                lookupLowers.add(cand);
            }
            RawCandidate existing = mergedByLemma.get(resolved);
            if (existing == null) {
                mergedByLemma.put(resolved, new RawCandidate(
                        resolved, rc.lemmaCandidates, rc.frequency,
                        rc.sourceFilename, rc.sourcePageNo, rc.sourceSnippet
                ));
            } else {
                existing.frequency += rc.frequency;
            }
        }

        Map<String, VocabWord> dictMap = loadWordsByLowers(lookupLowers);
        // 加载当前用户已有进度用于状态展示与“排除已掌握”
        Map<Long, String> userStatusMap = loadUserStatusMap(currentUser.userId(), dictMap.values().stream().map(VocabWord::getId).toList());

        Set<Long> seenWordIds = new HashSet<>();
        List<VocabDtos.ExtractedWordCandidateDto> matched = new ArrayList<>();
        for (RawCandidate rc : mergedByLemma.values()) {
            VocabWord word = dictMap.get(rc.token);
            if (word == null) {
                for (String alt : rc.lemmaCandidates) {
                    word = dictMap.get(alt);
                    if (word != null) break;
                }
            }
            if (word == null || !seenWordIds.add(word.getId())) {
                continue;
            }
            List<String> tags = splitTags(word.getTags());
            if (excludeBasicZk && tags.contains("zk") && !tags.contains("cet6") && !tags.contains("ky") && !tags.contains("ielts") && !tags.contains("toefl") && !tags.contains("gre")) {
                continue;
            }
            if (!filterTagSet.isEmpty() && tags.stream().noneMatch(filterTagSet::contains)) {
                continue;
            }
            String uStatus = userStatusMap.getOrDefault(word.getId(), "NEW");
            if (excludeMastered && "MASTERED".equalsIgnoreCase(uStatus)) {
                continue;
            }
            matched.add(new VocabDtos.ExtractedWordCandidateDto(
                    String.valueOf(word.getId()),
                    word.getWord(),
                    word.getPhonetic(),
                    word.getPos(),
                    word.getTranslation(),
                    tags,
                    rc.frequency,
                    uStatus,
                    rc.sourceFilename,
                    rc.sourcePageNo,
                    rc.sourceSnippet
            ));
            if (matched.size() >= maxWords) {
                break;
            }
        }

        if (Boolean.TRUE.equals(req.previewOnly())) {
            return new VocabDtos.ExtractFromKbResponse(
                    true, String.valueOf(kbId), kb.getName(), scannedPassages, matched.size(), null, matched
            );
        }

        Set<String> selectedSet = (req.selectedWordIds() != null && !req.selectedWordIds().isEmpty())
                ? new HashSet<>(req.selectedWordIds())
                : null;
        List<VocabDtos.ExtractedWordCandidateDto> toSave = selectedSet == null
                ? matched
                : matched.stream().filter(c -> selectedSet.contains(c.wordId())).toList();

        if (toSave.isEmpty()) {
            throw BusinessException.badRequest(40093, "未匹配到符合条件的生词，请放宽过滤标签或检查知识库内容");
        }

        VocabBook book = new VocabBook();
        book.setScope("USER");
        book.setOwnerUserId(currentUser.userId());
        String bName = (req.bookName() != null && !req.bookName().isBlank())
                ? req.bookName().trim()
                : ("《" + kb.getName() + "》课程生词本");
        book.setName(bName.length() > 128 ? bName.substring(0, 128) : bName);
        book.setDescription(req.description() != null && !req.description().isBlank()
                ? req.description().trim()
                : ("从课程知识库「" + kb.getName() + "」自动提取并去重匹配音标释义（含原件页码溯源）"));
        book.setSourceType("KB_EXTRACTED");
        book.setSourceKbId(kbId);
        book.setCoverColor("teal");
        book.setWordCount(toSave.size());
        book.setSortOrder(400);
        bookMapper.insert(book);

        String insertSql = """
                INSERT IGNORE INTO vocab_book_word
                  (book_id, word_id, sort_order, source_filename, source_page_no, source_snippet)
                VALUES (?, ?, ?, ?, ?, ?)
                """;
        int order = 1;
        List<Object[]> batchArgs = new ArrayList<>(toSave.size());
        for (VocabDtos.ExtractedWordCandidateDto c : toSave) {
            batchArgs.add(new Object[]{
                    book.getId(),
                    Long.parseLong(c.wordId()),
                    order++,
                    c.sourceFilename(),
                    c.sourcePageNo(),
                    c.sourceSnippet()
            });
        }
        jdbcTemplate.batchUpdate(insertSql, batchArgs);
        refreshBookWordCount(book.getId());

        VocabDtos.VocabBookDto bookDto = listBooksWithProgress(currentUser).stream()
                .filter(b -> b.id().equals(String.valueOf(book.getId())))
                .findFirst()
                .orElseGet(() -> toBookDto(currentUser, book, new int[]{0, 0, 0, 0}));

        return new VocabDtos.ExtractFromKbResponse(
                false, String.valueOf(kbId), kb.getName(), scannedPassages, toSave.size(), bookDto, toSave
        );
    }

    /**
     * 获取今日背词训练队列：到期复习词优先 + 今日剩余新词配额（附听写模式 4 选 1 释义干扰项）。
     */
    public VocabDtos.StudyQueueResponse getStudyQueue(
            AuthenticatedUser currentUser,
            Long bookId,
            String modeRaw,
            int extraNewCount
    ) {
        String mode = normalizeMode(modeRaw);
        List<VocabDtos.VocabBookDto> books = listBooksWithProgress(currentUser);
        VocabUserPreference pref = ensurePreference(currentUser.userId(), books);

        Long targetBookId = bookId != null ? bookId : pref.getActiveBookId();
        if (targetBookId == null && !books.isEmpty()) {
            targetBookId = Long.parseLong(books.get(0).id());
        }
        if (targetBookId == null) {
            throw BusinessException.badRequest(40094, "当前暂无可用词库，请等待系统内置词库初始化完成");
        }
        requireReadableBook(currentUser, targetBookId);
        final Long resolvedBookId = targetBookId;
        VocabDtos.VocabBookDto bookDto = books.stream()
                .filter(b -> b.id().equals(String.valueOf(resolvedBookId)))
                .findFirst()
                .orElseThrow(() -> BusinessException.notFound(40490, "词库不存在"));

        int todayReviewed = countTodayReviewed(currentUser.userId());
        int todayNewLearned = countTodayNewLearned(currentUser.userId());
        int dailyNewLimit = pref.getDailyNewLimit() != null ? pref.getDailyNewLimit() : 20;
        int dailyReviewLimit = pref.getDailyReviewLimit() != null ? pref.getDailyReviewLimit() : 60;

        // 1. 查询本词库所有到期复习词（next_review_at <= NOW()）
        String dueSql = """
                SELECT vw.id, vw.word, vw.phonetic, vw.pos, vw.translation, vw.definition, vw.tags,
                       vup.status, vup.stage, vup.ease_factor, vup.repetitions, vup.lapses,
                       vbw.source_filename, vbw.source_page_no, vbw.source_snippet
                FROM vocab_book_word vbw
                INNER JOIN vocab_word vw ON vw.id = vbw.word_id
                INNER JOIN vocab_user_progress vup ON vup.word_id = vw.id AND vup.user_id = ?
                WHERE vbw.book_id = ?
                  AND vup.status <> 'NEW'
                  AND vup.next_review_at IS NOT NULL
                  AND vup.next_review_at <= NOW()
                ORDER BY vup.next_review_at ASC
                LIMIT ?
                """;
        List<QueueRawItem> dueItems = jdbcTemplate.query(dueSql, (rs, rn) -> new QueueRawItem(
                rs.getLong("id"), rs.getString("word"), rs.getString("phonetic"), rs.getString("pos"),
                rs.getString("translation"), rs.getString("definition"), splitTags(rs.getString("tags")),
                "DUE_REVIEW", rs.getString("status"), rs.getInt("stage"),
                rs.getBigDecimal("ease_factor").doubleValue(), rs.getInt("repetitions"), rs.getInt("lapses"),
                rs.getString("source_filename"),
                rs.getObject("source_page_no") != null ? rs.getInt("source_page_no") : null,
                rs.getString("source_snippet")
        ), currentUser.userId(), resolvedBookId, dailyReviewLimit);

        // 2. 查询今日剩余新词配额（支持额外加练 extraNewCount）
        int remainingNewQuota = Math.max(0, dailyNewLimit - todayNewLearned) + Math.max(0, Math.min(extraNewCount, 30));
        List<QueueRawItem> newItems = new ArrayList<>();
        if (remainingNewQuota > 0) {
            String newSql = """
                    SELECT vw.id, vw.word, vw.phonetic, vw.pos, vw.translation, vw.definition, vw.tags,
                           vbw.source_filename, vbw.source_page_no, vbw.source_snippet
                    FROM vocab_book_word vbw
                    INNER JOIN vocab_word vw ON vw.id = vbw.word_id
                    LEFT JOIN vocab_user_progress vup ON vup.word_id = vw.id AND vup.user_id = ?
                    WHERE vbw.book_id = ?
                      AND (vup.id IS NULL OR vup.status = 'NEW')
                    ORDER BY vbw.sort_order ASC, vbw.id ASC
                    LIMIT ?
                    """;
            newItems = jdbcTemplate.query(newSql, (rs, rn) -> new QueueRawItem(
                    rs.getLong("id"), rs.getString("word"), rs.getString("phonetic"), rs.getString("pos"),
                    rs.getString("translation"), rs.getString("definition"), splitTags(rs.getString("tags")),
                    "NEW_WORD", "NEW", 0, 2.50, 0, 0,
                    rs.getString("source_filename"),
                    rs.getObject("source_page_no") != null ? rs.getInt("source_page_no") : null,
                    rs.getString("source_snippet")
            ), currentUser.userId(), resolvedBookId, remainingNewQuota);
        }

        List<QueueRawItem> combined = new ArrayList<>(dueItems.size() + newItems.size());
        combined.addAll(dueItems);
        combined.addAll(newItems);

        // 3. 为听写模式（及卡片速测）构造本地 4 选 1 释义选项池
        List<VocabDtos.MeaningOptionDto> distractorPool = loadDistractorPool(resolvedBookId, 60);
        List<VocabDtos.StudyQueueItemDto> outItems = new ArrayList<>(combined.size());
        for (QueueRawItem item : combined) {
            List<VocabDtos.MeaningOptionDto> options = buildMeaningOptions(item, distractorPool);
            outItems.add(new VocabDtos.StudyQueueItemDto(
                    String.valueOf(item.wordId),
                    item.word,
                    item.phonetic,
                    item.pos,
                    item.translation,
                    item.definition,
                    item.tags,
                    item.queueKind,
                    item.status,
                    item.stage,
                    item.easeFactor,
                    item.repetitions,
                    item.lapses,
                    item.sourceFilename,
                    item.sourcePageNo,
                    item.sourceSnippet,
                    options
            ));
        }

        return new VocabDtos.StudyQueueResponse(
                bookDto,
                mode,
                pref.getSchedulerAlgo() != null ? pref.getSchedulerAlgo() : FixedEbbinghausLadderStrategy.ALGO_CODE,
                todayReviewed,
                todayNewLearned,
                dailyNewLimit,
                dueItems.size(),
                newItems.size(),
                outItems
        );
    }

    /**
     * 提交单词复习/默写/听写结果：按当前调度策略更新全局进度（user_id × word_id）并写入复习日志。
     */
    @Transactional
    public VocabDtos.SubmitReviewResponse submitReview(
            AuthenticatedUser currentUser,
            VocabDtos.SubmitReviewRequest req
    ) {
        Long wordId = parseRequiredId(req.wordId(), "无效的单词 ID");
        VocabWord word = wordMapper.selectById(wordId);
        if (word == null) {
            throw BusinessException.notFound(40491, "单词不存在");
        }
        String mode = normalizeMode(req.mode());
        String outcome = normalizeOutcome(req.outcome());
        Long bookId = parseOptionalId(req.bookId());

        VocabUserPreference pref = preferenceMapper.selectById(currentUser.userId());
        String algo = (pref != null && pref.getSchedulerAlgo() != null && scheduleStrategies.containsKey(pref.getSchedulerAlgo()))
                ? pref.getSchedulerAlgo()
                : FixedEbbinghausLadderStrategy.ALGO_CODE;
        VocabScheduleStrategy strategy = scheduleStrategies.getOrDefault(algo, new FixedEbbinghausLadderStrategy());

        VocabUserProgress existing = progressMapper.selectOne(
                new LambdaQueryWrapper<VocabUserProgress>()
                        .eq(VocabUserProgress::getUserId, currentUser.userId())
                        .eq(VocabUserProgress::getWordId, wordId)
                        .last("LIMIT 1")
        );

        int prevStage = existing != null && existing.getStage() != null ? existing.getStage() : 0;
        LocalDateTime now = LocalDateTime.now();
        VocabScheduleStrategy.ScheduleResult res = strategy.schedule(existing, outcome, now);

        if (existing == null) {
            VocabUserProgress created = new VocabUserProgress();
            created.setUserId(currentUser.userId());
            created.setWordId(wordId);
            created.setStatus(res.nextStatus());
            created.setStage(res.nextStage());
            created.setEaseFactor(res.nextEaseFactor());
            created.setIntervalMinutes(res.nextIntervalMinutes());
            created.setRepetitions(res.nextRepetitions());
            created.setLapses(res.nextLapses());
            created.setCorrectStreak(res.nextCorrectStreak());
            created.setLastMode(mode);
            created.setLastOutcome(outcome);
            created.setLastReviewedAt(now);
            created.setNextReviewAt(res.nextReviewAt());
            progressMapper.insert(created);
        } else {
            existing.setStatus(res.nextStatus());
            existing.setStage(res.nextStage());
            existing.setEaseFactor(res.nextEaseFactor());
            existing.setIntervalMinutes(res.nextIntervalMinutes());
            existing.setRepetitions(res.nextRepetitions());
            existing.setLapses(res.nextLapses());
            existing.setCorrectStreak(res.nextCorrectStreak());
            existing.setLastMode(mode);
            existing.setLastOutcome(outcome);
            existing.setLastReviewedAt(now);
            existing.setNextReviewAt(res.nextReviewAt());
            progressMapper.updateById(existing);
        }

        VocabReviewLog logRow = new VocabReviewLog();
        logRow.setUserId(currentUser.userId());
        logRow.setWordId(wordId);
        logRow.setBookId(bookId);
        logRow.setMode(mode);
        logRow.setOutcome(outcome);
        logRow.setTypedAnswer(req.typedAnswer() != null ? truncate(req.typedAnswer().trim(), 128) : null);
        logRow.setResponseMs(req.responseMs());
        logRow.setSchedulerAlgo(strategy.algorithmCode());
        logRow.setPrevStage(prevStage);
        logRow.setNextStage(res.nextStage());
        logRow.setReviewedAt(now);
        reviewLogMapper.insert(logRow);

        return new VocabDtos.SubmitReviewResponse(
                String.valueOf(wordId),
                word.getWord(),
                outcome,
                res.nextStatus(),
                res.nextStage(),
                res.nextEaseFactor().doubleValue(),
                res.nextIntervalMinutes(),
                res.intervalLabel(),
                res.nextReviewAt(),
                res.requeueInSession(),
                res.nextLapses(),
                res.nextCorrectStreak()
        );
    }

    // ---------- 内部辅助方法 ----------

    public VocabBook requireReadableBook(AuthenticatedUser user, Long bookId) {
        VocabBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw BusinessException.notFound(40490, "词库或单词本不存在");
        }
        if ("SYSTEM".equalsIgnoreCase(book.getScope())) {
            return book;
        }
        if ("USER".equalsIgnoreCase(book.getScope()) && user.userId().equals(book.getOwnerUserId())) {
            return book;
        }
        throw BusinessException.forbidden(40391, "无权访问该私有单词本");
    }

    private VocabBook requireOwnedUserBook(AuthenticatedUser user, Long bookId) {
        VocabBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw BusinessException.notFound(40490, "词库或单词本不存在");
        }
        if (!"USER".equalsIgnoreCase(book.getScope()) || !user.userId().equals(book.getOwnerUserId())) {
            throw BusinessException.forbidden(40392, "仅可编辑或删除本人创建的单词本，系统内置词库不可修改");
        }
        return book;
    }

    private VocabUserPreference ensurePreference(Long userId, List<VocabDtos.VocabBookDto> books) {
        VocabUserPreference pref = preferenceMapper.selectById(userId);
        if (pref == null) {
            pref = new VocabUserPreference();
            pref.setUserId(userId);
            pref.setActiveBookId(!books.isEmpty() ? Long.parseLong(books.get(0).id()) : null);
            pref.setDailyNewLimit(20);
            pref.setDailyReviewLimit(60);
            pref.setVoiceAccent("en-US");
            pref.setSpeechRate(new BigDecimal("1.00"));
            pref.setSchedulerAlgo(FixedEbbinghausLadderStrategy.ALGO_CODE);
            preferenceMapper.insert(pref);
        }
        return pref;
    }

    private VocabDtos.VocabBookDto resolveActiveBook(VocabUserPreference pref, List<VocabDtos.VocabBookDto> books) {
        if (books.isEmpty()) return null;
        if (pref.getActiveBookId() != null) {
            String target = String.valueOf(pref.getActiveBookId());
            for (VocabDtos.VocabBookDto b : books) {
                if (b.id().equals(target)) return b;
            }
        }
        return books.get(0);
    }

    private VocabDtos.OverviewStatsDto computeOverviewStats(Long userId, Long activeBookId) {
        int todayReviewed = countTodayReviewed(userId);
        int todayNew = countTodayNewLearned(userId);
        Integer mastered = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vocab_user_progress WHERE user_id = ? AND status = 'MASTERED'",
                Integer.class, userId);
        Integer learning = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vocab_user_progress WHERE user_id = ? AND status = 'LEARNING'",
                Integer.class, userId);
        Integer review = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vocab_user_progress WHERE user_id = ? AND status = 'REVIEW'",
                Integer.class, userId);
        Integer totalDict = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM vocab_word", Integer.class);
        int dueCount = 0;
        if (activeBookId != null) {
            Integer dc = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM vocab_book_word vbw
                    INNER JOIN vocab_user_progress vup ON vup.word_id = vbw.word_id AND vup.user_id = ?
                    WHERE vbw.book_id = ? AND vup.status <> 'NEW' AND vup.next_review_at <= NOW()
                    """, Integer.class, userId, activeBookId);
            dueCount = dc != null ? dc : 0;
        }
        return new VocabDtos.OverviewStatsDto(
                todayReviewed,
                todayNew,
                dueCount,
                mastered != null ? mastered : 0,
                learning != null ? learning : 0,
                review != null ? review : 0,
                totalDict != null ? totalDict : 0
        );
    }

    private int countTodayReviewed(Long userId) {
        LocalDateTime startOfDay = LocalDate.now().atStartOfDay();
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT word_id) FROM vocab_review_log WHERE user_id = ? AND reviewed_at >= ?",
                Integer.class, userId, startOfDay
        );
        return cnt != null ? cnt : 0;
    }

    private int countTodayNewLearned(Long userId) {
        LocalDateTime startOfDay = LocalDate.now().atStartOfDay();
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vocab_user_progress WHERE user_id = ? AND created_at >= ?",
                Integer.class, userId, startOfDay
        );
        return cnt != null ? cnt : 0;
    }

    private VocabDtos.AddWordsResultResponse addWordsToBookInternal(Long bookId, List<String> rawWords) {
        if (rawWords == null || rawWords.isEmpty()) {
            return new VocabDtos.AddWordsResultResponse(0, 0, List.of(), countBookWords(bookId));
        }
        Map<String, String> inflectionIdx = getOrBuildExchangeIndex();
        LinkedHashMap<String, String> normalizedInputs = new LinkedHashMap<>();
        Set<String> lookupKeys = new LinkedHashSet<>();
        for (String raw : rawWords) {
            if (raw == null) continue;
            for (String part : raw.split("[,，;；\\s\\r\\n]+")) {
                String clean = part.trim().toLowerCase(Locale.ROOT);
                if (clean.length() < 2 || clean.length() > 64) continue;
                String lemma = inflectionIdx.getOrDefault(clean, clean);
                normalizedInputs.putIfAbsent(clean, lemma);
                lookupKeys.add(clean);
                lookupKeys.add(lemma);
            }
        }
        if (normalizedInputs.isEmpty()) {
            return new VocabDtos.AddWordsResultResponse(0, 0, List.of(), countBookWords(bookId));
        }
        Map<String, VocabWord> dict = loadWordsByLowers(lookupKeys);
        Set<Long> existingWordIds = new HashSet<>(jdbcTemplate.queryForList(
                "SELECT word_id FROM vocab_book_word WHERE book_id = ?", Long.class, bookId));
        Integer maxSort = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(sort_order), 0) FROM vocab_book_word WHERE book_id = ?", Integer.class, bookId);
        int sort = maxSort != null ? maxSort : 0;

        int added = 0;
        int skipped = 0;
        List<String> unmatched = new ArrayList<>();
        for (Map.Entry<String, String> entry : normalizedInputs.entrySet()) {
            VocabWord found = dict.get(entry.getKey());
            if (found == null) found = dict.get(entry.getValue());
            if (found == null) {
                unmatched.add(entry.getKey());
                continue;
            }
            if (!existingWordIds.add(found.getId())) {
                skipped++;
                continue;
            }
            VocabBookWord link = new VocabBookWord();
            link.setBookId(bookId);
            link.setWordId(found.getId());
            link.setSortOrder(++sort);
            bookWordMapper.insert(link);
            added++;
        }
        return new VocabDtos.AddWordsResultResponse(added, skipped, unmatched, existingWordIds.size());
    }

    private void refreshBookWordCount(Long bookId) {
        jdbcTemplate.update(
                "UPDATE vocab_book SET word_count = (SELECT COUNT(*) FROM vocab_book_word WHERE book_id = ?) WHERE id = ?",
                bookId, bookId
        );
    }

    private int countBookWords(Long bookId) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vocab_book_word WHERE book_id = ?", Integer.class, bookId);
        return cnt != null ? cnt : 0;
    }

    private record QueueRawItem(
            long wordId,
            String word,
            String phonetic,
            String pos,
            String translation,
            String definition,
            List<String> tags,
            String queueKind,
            String status,
            int stage,
            double easeFactor,
            int repetitions,
            int lapses,
            String sourceFilename,
            Integer sourcePageNo,
            String sourceSnippet
    ) {}

    private List<VocabDtos.MeaningOptionDto> loadDistractorPool(Long bookId, int limit) {
        String sql = """
                SELECT vw.id, vw.translation
                FROM vocab_book_word vbw
                INNER JOIN vocab_word vw ON vw.id = vbw.word_id
                WHERE vbw.book_id = ?
                ORDER BY RAND()
                LIMIT ?
                """;
        List<VocabDtos.MeaningOptionDto> pool = jdbcTemplate.query(sql, (rs, rn) ->
                new VocabDtos.MeaningOptionDto(String.valueOf(rs.getLong("id")), compactTranslation(rs.getString("translation"))),
                bookId, limit
        );
        if (pool.size() < 8) {
            List<VocabDtos.MeaningOptionDto> extra = jdbcTemplate.query(
                    "SELECT id, translation FROM vocab_word ORDER BY RAND() LIMIT 24",
                    (rs, rn) -> new VocabDtos.MeaningOptionDto(String.valueOf(rs.getLong("id")), compactTranslation(rs.getString("translation")))
            );
            pool = new ArrayList<>(pool);
            pool.addAll(extra);
        }
        return pool;
    }

    private List<VocabDtos.MeaningOptionDto> buildMeaningOptions(
            QueueRawItem target,
            List<VocabDtos.MeaningOptionDto> pool
    ) {
        String targetId = String.valueOf(target.wordId);
        String targetLabel = compactTranslation(target.translation);
        List<VocabDtos.MeaningOptionDto> opts = new ArrayList<>(4);
        opts.add(new VocabDtos.MeaningOptionDto(targetId, targetLabel));
        Set<String> usedLabels = new HashSet<>();
        usedLabels.add(targetLabel);

        List<VocabDtos.MeaningOptionDto> shuffled = new ArrayList<>(pool);
        Collections.shuffle(shuffled);
        for (VocabDtos.MeaningOptionDto cand : shuffled) {
            if (opts.size() >= 4) break;
            if (!cand.wordId().equals(targetId) && !cand.label().isBlank() && usedLabels.add(cand.label())) {
                opts.add(cand);
            }
        }
        Collections.shuffle(opts);
        return opts;
    }

    private String compactTranslation(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String firstLine = raw.split("\\r?\\n")[0].trim();
        return firstLine.length() > 42 ? firstLine.substring(0, 42) + "…" : firstLine;
    }

    private static class RawCandidate {
        final String token;
        final List<String> lemmaCandidates;
        int frequency;
        final String sourceFilename;
        final Integer sourcePageNo;
        final String sourceSnippet;

        RawCandidate(String token, List<String> lemmaCandidates, int frequency,
                     String sourceFilename, Integer sourcePageNo, String sourceSnippet) {
            this.token = token;
            this.lemmaCandidates = lemmaCandidates;
            this.frequency = frequency;
            this.sourceFilename = sourceFilename;
            this.sourcePageNo = sourcePageNo;
            this.sourceSnippet = sourceSnippet;
        }
    }

    private List<RawCandidate> extractRawCandidatesViaPythonOrFallback(
            Long kbId,
            List<Map<String, Object>> passages,
            List<Map<String, Object>> fileMetas
    ) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("kb_id", String.valueOf(kbId));
            payload.put("passages", passages);
            payload.put("file_metas", fileMetas);
            payload.put("max_candidates", 600);
            JsonNode resp = aiPythonClient.postInternalJson(
                    "/internal/v1/vocab/extract-from-texts",
                    payload,
                    Duration.ofSeconds(45)
            );
            List<RawCandidate> list = new ArrayList<>();
            if (resp != null && resp.path("candidates").isArray()) {
                for (JsonNode n : resp.path("candidates")) {
                    String tok = n.path("token").asText("").toLowerCase(Locale.ROOT);
                    if (tok.isBlank()) continue;
                    List<String> lemmas = new ArrayList<>();
                    if (n.path("lemma_candidates").isArray()) {
                        for (JsonNode l : n.path("lemma_candidates")) {
                            if (l.isTextual()) lemmas.add(l.asText());
                        }
                    }
                    if (lemmas.isEmpty()) lemmas.add(tok);
                    Integer pageNo = n.has("source_page_no") && !n.get("source_page_no").isNull()
                            ? n.get("source_page_no").asInt()
                            : null;
                    list.add(new RawCandidate(
                            tok,
                            lemmas,
                            n.path("frequency").asInt(1),
                            n.path("source_filename").asText(null),
                            pageNo,
                            n.path("source_snippet").asText(null)
                    ));
                }
            }
            return list;
        } catch (Exception ex) {
            log.warn("Python vocab extraction unavailable, falling back to Java passage scan: {}", ex.getMessage());
            return extractRawCandidatesLocalFallback(passages);
        }
    }

    private List<RawCandidate> extractRawCandidatesLocalFallback(List<Map<String, Object>> passages) {
        Map<String, RawCandidate> map = new LinkedHashMap<>();
        for (Map<String, Object> p : passages) {
            String text = String.valueOf(p.getOrDefault("text", ""));
            String filename = String.valueOf(p.getOrDefault("filename", "知识库文档"));
            Matcher m = EN_TOKEN_PATTERN.matcher(text);
            while (m.find()) {
                String tok = m.group().toLowerCase(Locale.ROOT);
                RawCandidate cur = map.get(tok);
                if (cur == null) {
                    int start = Math.max(0, m.start() - 40);
                    int end = Math.min(text.length(), m.end() + 80);
                    String snippet = text.substring(start, end).replaceAll("\\s+", " ").trim();
                    map.put(tok, new RawCandidate(tok, List.of(tok), 1, filename, null, snippet));
                } else {
                    cur.frequency++;
                }
            }
        }
        return map.values().stream()
                .sorted((a, b) -> Integer.compare(b.frequency, a.frequency))
                .limit(500)
                .toList();
    }

    /**
     * 解析 ECDICT exchange 字段构建屈折词形 -> 词典原形映射（例如 studied -> study, algorithms -> algorithm）。
     */
    public Map<String, String> getOrBuildExchangeIndex() {
        Map<String, String> cached = this.exchangeInflectionIndex;
        if (cached != null) {
            return cached;
        }
        Map<String, String> idx = new HashMap<>(32000);
        jdbcTemplate.query("SELECT word_lower, exchange FROM vocab_word WHERE exchange IS NOT NULL AND exchange <> ''", rs -> {
            String base = rs.getString(1);
            String exchange = rs.getString(2);
            parseExchangeIntoIndex(base, exchange, idx);
        });
        this.exchangeInflectionIndex = idx;
        return idx;
    }

    public static void parseExchangeIntoIndex(String baseWordLower, String exchange, Map<String, String> target) {
        if (baseWordLower == null || exchange == null || exchange.isBlank()) return;
        for (String part : exchange.split("/")) {
            int colon = part.indexOf(':');
            if (colon <= 0 || colon >= part.length() - 1) continue;
            String code = part.substring(0, colon).trim();
            String val = part.substring(colon + 1).trim().toLowerCase(Locale.ROOT);
            if (val.isEmpty()) continue;
            // ECDICT: 0:lemma 表示 base 是 val 的屈折态；p/d/i/3/r/t/s 表示 val 是 base 的屈折态
            if ("0".equals(code)) {
                target.putIfAbsent(baseWordLower, val);
            } else {
                target.putIfAbsent(val, baseWordLower);
            }
        }
    }

    private String resolveLemmaViaExchange(String token, List<String> ruleCandidates, Map<String, String> inflectionIdx) {
        String direct = inflectionIdx.get(token);
        if (direct != null) return direct;
        for (String c : ruleCandidates) {
            String mapped = inflectionIdx.get(c);
            if (mapped != null) return mapped;
        }
        return token;
    }

    private Map<String, VocabWord> loadWordsByLowers(Set<String> lowers) {
        if (lowers == null || lowers.isEmpty()) return Map.of();
        List<String> list = new ArrayList<>(lowers);
        Map<String, VocabWord> map = new HashMap<>();
        for (int i = 0; i < list.size(); i += 400) {
            List<String> chunk = list.subList(i, Math.min(i + 400, list.size()));
            List<VocabWord> rows = wordMapper.selectList(
                    new LambdaQueryWrapper<VocabWord>().in(VocabWord::getWordLower, chunk)
            );
            for (VocabWord w : rows) {
                map.put(w.getWordLower(), w);
            }
        }
        return map;
    }

    private Map<Long, String> loadUserStatusMap(Long userId, List<Long> wordIds) {
        if (wordIds == null || wordIds.isEmpty()) return Map.of();
        Map<Long, String> map = new HashMap<>();
        for (int i = 0; i < wordIds.size(); i += 400) {
            List<Long> chunk = wordIds.subList(i, Math.min(i + 400, wordIds.size()));
            List<VocabUserProgress> rows = progressMapper.selectList(
                    new LambdaQueryWrapper<VocabUserProgress>()
                            .eq(VocabUserProgress::getUserId, userId)
                            .in(VocabUserProgress::getWordId, chunk)
            );
            for (VocabUserProgress p : rows) {
                map.put(p.getWordId(), p.getStatus());
            }
        }
        return map;
    }

    private VocabDtos.VocabBookDto toBookDto(AuthenticatedUser user, VocabBook b, int[] counts) {
        int total = b.getWordCount() != null ? b.getWordCount() : 0;
        int mastered = counts[0];
        int learning = counts[1];
        int review = counts[2];
        int due = counts[3];
        int newCnt = Math.max(0, total - mastered - learning - review);
        double pct = total > 0 ? Math.round(((mastered + review * 0.5) / total) * 1000.0) / 10.0 : 0.0;
        boolean isOwnerUserBook = "USER".equalsIgnoreCase(b.getScope()) && user.userId().equals(b.getOwnerUserId());
        return new VocabDtos.VocabBookDto(
                String.valueOf(b.getId()),
                b.getScope(),
                b.getCode(),
                b.getName(),
                b.getDescription(),
                b.getSourceType(),
                b.getSourceKbId() != null ? String.valueOf(b.getSourceKbId()) : null,
                b.getCoverColor(),
                total,
                mastered,
                learning,
                review,
                due,
                newCnt,
                Math.min(100.0, pct),
                isOwnerUserBook,
                isOwnerUserBook,
                b.getCreatedAt()
        );
    }

    private VocabDtos.VocabPreferenceDto toPreferenceDto(VocabUserPreference pref, String activeBookId) {
        return new VocabDtos.VocabPreferenceDto(
                activeBookId,
                pref.getDailyNewLimit() != null ? pref.getDailyNewLimit() : 20,
                pref.getDailyReviewLimit() != null ? pref.getDailyReviewLimit() : 60,
                pref.getVoiceAccent() != null ? pref.getVoiceAccent() : "en-US",
                pref.getSpeechRate() != null ? pref.getSpeechRate().doubleValue() : 1.0,
                pref.getSchedulerAlgo() != null ? pref.getSchedulerAlgo() : FixedEbbinghausLadderStrategy.ALGO_CODE
        );
    }

    private List<String> splitTags(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.trim().split("\\s+")).filter(s -> !s.isBlank()).toList();
    }

    private String normalizeMode(String raw) {
        if (raw == null || raw.isBlank()) return "CARD";
        String u = raw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_MODES.contains(u)) {
            throw BusinessException.badRequest(40095, "不支持的学习模式：" + raw);
        }
        return u;
    }

    private String normalizeOutcome(String raw) {
        if (raw == null || raw.isBlank()) {
            throw BusinessException.badRequest(40096, "缺少记忆判定结果");
        }
        String u = raw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_OUTCOMES.contains(u)) {
            throw BusinessException.badRequest(40096, "记忆判定仅支持 KNOW / FUZZY / FORGOT");
        }
        return u;
    }

    private Long parseRequiredId(String raw, String msg) {
        Long id = parseOptionalId(raw);
        if (id == null) throw BusinessException.badRequest(40090, msg);
        return id;
    }

    private Long parseOptionalId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String trimToNull(String val) {
        if (val == null) return null;
        String t = val.trim();
        return t.isEmpty() ? null : t;
    }

    private String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
