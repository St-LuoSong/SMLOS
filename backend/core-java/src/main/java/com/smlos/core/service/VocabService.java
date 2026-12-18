package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.VocabDtos;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.VocabAiContent;
import com.smlos.core.entity.VocabBook;
import com.smlos.core.entity.VocabBookWord;
import com.smlos.core.entity.VocabReviewLog;
import com.smlos.core.entity.VocabUserPreference;
import com.smlos.core.entity.VocabUserProgress;
import com.smlos.core.entity.VocabWord;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.VocabAiContentMapper;
import com.smlos.core.mapper.VocabBookMapper;
import com.smlos.core.mapper.VocabBookWordMapper;
import com.smlos.core.mapper.VocabReviewLogMapper;
import com.smlos.core.mapper.VocabUserPreferenceMapper;
import com.smlos.core.mapper.VocabUserProgressMapper;
import com.smlos.core.mapper.VocabWordMapper;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.service.vocab.FixedEbbinghausLadderStrategy;
import com.smlos.core.service.vocab.Sm2DynamicStrategy;
import com.smlos.core.service.vocab.VocabScheduleStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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
    public static final Set<String> VALID_ALGOS = Set.of(FixedEbbinghausLadderStrategy.ALGO_CODE, Sm2DynamicStrategy.ALGO_CODE);
    private static final String[] WEEKDAY_LABELS = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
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

    @Autowired(required = false)
    private VocabAiContentMapper aiContentMapper;
    @Autowired(required = false)
    private AiProviderService aiProviderService;
    @Autowired(required = false)
    private ObjectMapper objectMapper;

    public void setAiDeps(
            VocabAiContentMapper aiContentMapper,
            AiProviderService aiProviderService,
            ObjectMapper objectMapper
    ) {
        this.aiContentMapper = aiContentMapper;
        this.aiProviderService = aiProviderService;
        this.objectMapper = objectMapper;
    }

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
        if (req.schedulerAlgo() != null && !req.schedulerAlgo().isBlank()) {
            String algo = req.schedulerAlgo().trim().toUpperCase(Locale.ROOT);
            if (!VALID_ALGOS.contains(algo)) {
                throw BusinessException.badRequest(40091, "调度算法仅支持 FIXED_LADDER（固定阶梯）或 SM2（动态算法）");
            }
            pref.setSchedulerAlgo(algo);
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

        // 一次聚合查询全部词库在本用户的全局互通掌握度与到期复习量（显式绑定当前时间，避免 JVM/MySQL 时区漂移）
        LocalDateTime now = LocalDateTime.now();
        Map<Long, int[]> progressMap = new HashMap<>();
        String sql = """
                SELECT vbw.book_id,
                       SUM(CASE WHEN vup.status = 'MASTERED' THEN 1 ELSE 0 END) AS mastered_cnt,
                       SUM(CASE WHEN vup.status = 'LEARNING' THEN 1 ELSE 0 END) AS learning_cnt,
                       SUM(CASE WHEN vup.status = 'REVIEW' THEN 1 ELSE 0 END) AS review_cnt,
                       SUM(CASE WHEN vup.status IS NOT NULL AND vup.status <> 'NEW'
                                     AND vup.next_review_at IS NOT NULL AND vup.next_review_at <= ?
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
        }, now, currentUser.userId());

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
            where.append(" AND vup.status IS NOT NULL AND vup.status <> 'NEW' AND vup.next_review_at <= ? ");
            args.add(LocalDateTime.now());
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

        // 1. 查询本词库所有到期复习词（与 submitReview 同源 LocalDateTime.now()，杜绝容器/数据库时区偏移）
        LocalDateTime queryNow = LocalDateTime.now();
        String dueSql = """
                SELECT vw.id, vw.word, vw.phonetic, vw.pos, vw.translation, vw.definition, vw.tags,
                       vup.status, vup.stage, vup.ease_factor, vup.interval_minutes, vup.repetitions, vup.lapses,
                       vbw.source_filename, vbw.source_page_no, vbw.source_snippet
                FROM vocab_book_word vbw
                INNER JOIN vocab_word vw ON vw.id = vbw.word_id
                INNER JOIN vocab_user_progress vup ON vup.word_id = vw.id AND vup.user_id = ?
                WHERE vbw.book_id = ?
                  AND vup.status <> 'NEW'
                  AND vup.next_review_at IS NOT NULL
                  AND vup.next_review_at <= ?
                ORDER BY vup.next_review_at ASC
                LIMIT ?
                """;
        List<QueueRawItem> dueItems = jdbcTemplate.query(dueSql, (rs, rn) -> new QueueRawItem(
                rs.getLong("id"), rs.getString("word"), rs.getString("phonetic"), rs.getString("pos"),
                rs.getString("translation"), rs.getString("definition"), splitTags(rs.getString("tags")),
                "DUE_REVIEW", rs.getString("status"), rs.getInt("stage"),
                rs.getBigDecimal("ease_factor").doubleValue(), rs.getInt("interval_minutes"),
                rs.getInt("repetitions"), rs.getInt("lapses"),
                rs.getString("source_filename"),
                rs.getObject("source_page_no") != null ? rs.getInt("source_page_no") : null,
                rs.getString("source_snippet")
        ), currentUser.userId(), resolvedBookId, queryNow, dailyReviewLimit);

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
                    "NEW_WORD", "NEW", 0, 2.50, 0, 0, 0,
                    rs.getString("source_filename"),
                    rs.getObject("source_page_no") != null ? rs.getInt("source_page_no") : null,
                    rs.getString("source_snippet")
            ), currentUser.userId(), resolvedBookId, remainingNewQuota);
        }

        List<QueueRawItem> combined = new ArrayList<>(dueItems.size() + newItems.size());
        combined.addAll(dueItems);
        combined.addAll(newItems);

        String activeAlgo = pref.getSchedulerAlgo() != null && scheduleStrategies.containsKey(pref.getSchedulerAlgo())
                ? pref.getSchedulerAlgo()
                : FixedEbbinghausLadderStrategy.ALGO_CODE;
        VocabScheduleStrategy activeStrategy = scheduleStrategies.getOrDefault(activeAlgo, new FixedEbbinghausLadderStrategy());
        LocalDateTime now = LocalDateTime.now();

        // 3. 为听写模式（及卡片速测）构造本地 4 选 1 释义选项池，并按真实调度策略计算三态预计复习间隔
        List<VocabDtos.MeaningOptionDto> distractorPool = loadDistractorPool(resolvedBookId, 60);
        List<VocabDtos.StudyQueueItemDto> outItems = new ArrayList<>(combined.size());
        for (QueueRawItem item : combined) {
            List<VocabDtos.MeaningOptionDto> options = buildMeaningOptions(item, distractorPool);
            Map<String, String> previewIntervals = computePreviewIntervals(item, activeStrategy, now);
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
                    options,
                    previewIntervals
            ));
        }

        return new VocabDtos.StudyQueueResponse(
                bookDto,
                mode,
                activeAlgo,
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

    // ---------- TASK-026：英语学习数据看板、全局缓存 AI 助学、串词微故事与知识库 RAG 造句 ----------

    public VocabDtos.VocabAnalyticsResponse getAnalytics(AuthenticatedUser currentUser, Long bookId) {
        List<VocabDtos.VocabBookDto> books = listBooksWithProgress(currentUser);
        VocabUserPreference pref = ensurePreference(currentUser.userId(), books);
        Long targetBookId = bookId != null ? bookId : pref.getActiveBookId();
        VocabDtos.VocabBookDto activeBook = null;
        if (targetBookId != null) {
            String tid = String.valueOf(targetBookId);
            activeBook = books.stream().filter(b -> b.id().equals(tid)).findFirst().orElse(null);
        }
        if (activeBook == null && !books.isEmpty()) {
            activeBook = books.get(0);
            targetBookId = Long.parseLong(activeBook.id());
        }

        VocabDtos.OverviewStatsDto ovStats = computeOverviewStats(currentUser.userId(), targetBookId);
        int dailyNewLimit = pref.getDailyNewLimit() != null ? pref.getDailyNewLimit() : 20;
        String algo = pref.getSchedulerAlgo() != null ? pref.getSchedulerAlgo() : FixedEbbinghausLadderStrategy.ALGO_CODE;

        // 1. 近 365 天真实打卡统计（保证连续打卡不被 30 天窗口封顶）与近 30 天热力图
        LocalDate today = LocalDate.now();
        LocalDate start30 = today.minusDays(29);
        LocalDate start365 = today.minusDays(364);
        Map<LocalDate, Integer> dailyCounts = new HashMap<>();
        jdbcTemplate.query(
                "SELECT DATE(reviewed_at) AS d, COUNT(DISTINCT word_id) AS cnt "
                        + "FROM vocab_review_log WHERE user_id = ? AND reviewed_at >= ? GROUP BY DATE(reviewed_at)",
                rs -> {
                    java.sql.Date dt = rs.getDate("d");
                    if (dt != null) {
                        dailyCounts.put(dt.toLocalDate(), rs.getInt("cnt"));
                    }
                },
                currentUser.userId(), start365.atStartOfDay()
        );

        List<VocabDtos.HeatmapDayDto> heatmap = new ArrayList<>(30);
        for (int i = 0; i < 30; i++) {
            LocalDate d = start30.plusDays(i);
            int cnt = dailyCounts.getOrDefault(d, 0);
            int dow = d.getDayOfWeek().getValue(); // 1=Mon..7=Sun
            int level = cnt == 0 ? 0 : (cnt < 5 ? 1 : (cnt < 15 ? 2 : (cnt < 30 ? 3 : 4)));
            heatmap.add(new VocabDtos.HeatmapDayDto(
                    d.toString(), dow, WEEKDAY_LABELS[dow - 1], cnt, level
            ));
        }

        // 连续打卡天数（今天有记录从今天倒推，否则从昨天倒推）
        int streak = 0;
        LocalDate cursor = dailyCounts.getOrDefault(today, 0) > 0 ? today : today.minusDays(1);
        while (dailyCounts.getOrDefault(cursor, 0) > 0) {
            streak++;
            cursor = cursor.minusDays(1);
        }

        // 2. 艾宾浩斯遗忘曲线保持率（按 stage 0..7 真实回忆成功率 + 理论基线）
        Map<Integer, int[]> stageStats = new HashMap<>();
        jdbcTemplate.query(
                "SELECT prev_stage, COUNT(*) AS total_cnt, "
                        + "SUM(CASE WHEN outcome <> 'FORGOT' THEN 1 ELSE 0 END) AS recalled_cnt "
                        + "FROM vocab_review_log WHERE user_id = ? GROUP BY prev_stage",
                rs -> {
                    stageStats.put(rs.getInt("prev_stage"), new int[]{rs.getInt("total_cnt"), rs.getInt("recalled_cnt")});
                },
                currentUser.userId()
        );

        int[] curveStages = {0, 1, 2, 3, 4, 5, 6, 7};
        String[] curveLabels = {"5m", "30m", "12h", "1d", "2d", "4d", "7d", "15d"};
        double[] theoretical = {96.0, 86.0, 74.0, 65.0, 58.0, 53.0, 49.0, 44.0};
        List<VocabDtos.RetentionPointDto> retentionCurve = new ArrayList<>(curveStages.length);
        for (int i = 0; i < curveStages.length; i++) {
            int st = curveStages[i];
            int[] pair = stageStats.get(st);
            int sample = pair != null ? pair[0] : 0;
            Double actual = sample > 0 ? Math.round((pair[1] * 1000.0) / sample) / 10.0 : null;
            double display = actual != null ? actual : theoretical[i];
            retentionCurve.add(new VocabDtos.RetentionPointDto(
                    st, curveLabels[i], sample, actual, display, theoretical[i]
            ));
        }

        VocabDtos.MasteryDistributionDto activeDist = activeBook != null
                ? new VocabDtos.MasteryDistributionDto(
                        activeBook.newCount(), activeBook.learningCount(), activeBook.reviewCount(), activeBook.masteredCount())
                : new VocabDtos.MasteryDistributionDto(0, 0, 0, 0);

        int globalNew = Math.max(0, ovStats.totalDictWords() - ovStats.totalMasteredCount() - ovStats.totalLearningCount() - ovStats.totalReviewCount());
        VocabDtos.MasteryDistributionDto globalDist = new VocabDtos.MasteryDistributionDto(
                globalNew, ovStats.totalLearningCount(), ovStats.totalReviewCount(), ovStats.totalMasteredCount()
        );

        return new VocabDtos.VocabAnalyticsResponse(
                streak,
                ovStats.todayReviewedCount(),
                ovStats.todayNewLearnedCount(),
                dailyNewLimit,
                ovStats.dueReviewCount(),
                ovStats.totalMasteredCount(),
                algo,
                activeDist,
                globalDist,
                heatmap,
                retentionCurve
        );
    }

    /**
     * 按单词全局缓存 AI 助记（词根词缀/辨析/联想）与通用双语例句：同一单词全站仅调用一次 LLM。
     * 注意：刻意不加外层 @Transactional，避免 90s 外部 LLM 阻塞占用 MySQL 事务连接。
     */
    public VocabDtos.WordAiAssistResponse getOrGenerateWordAiAssist(
            AuthenticatedUser currentUser,
            Long wordId,
            VocabDtos.WordAiAssistRequest req
    ) {
        VocabWord word = wordMapper.selectById(wordId);
        if (word == null) {
            throw BusinessException.notFound(40491, "单词不存在");
        }
        String contentType = (req != null && req.contentType() != null && !req.contentType().isBlank())
                ? req.contentType().trim().toUpperCase(Locale.ROOT)
                : "MNEMONIC";
        if (!"MNEMONIC".equals(contentType) && !"EXAMPLES".equals(contentType)) {
            throw BusinessException.badRequest(40097, "AI 助学类型仅支持 MNEMONIC 或 EXAMPLES");
        }
        boolean forceRefresh = req != null && Boolean.TRUE.equals(req.forceRefresh());

        // 1. 优先命中全局词条缓存（零 LLM 消耗）
        if (!forceRefresh && aiContentMapper != null) {
            VocabAiContent cached = aiContentMapper.selectOne(
                    new LambdaQueryWrapper<VocabAiContent>()
                            .eq(VocabAiContent::getWordId, wordId)
                            .eq(VocabAiContent::getContentType, contentType)
                            .last("LIMIT 1")
            );
            if (cached != null && cached.getPayloadJson() != null && !cached.getPayloadJson().isBlank()) {
                return new VocabDtos.WordAiAssistResponse(
                        String.valueOf(wordId),
                        word.getWord(),
                        contentType,
                        true,
                        cached.getModelName(),
                        parseJsonObjectSafe(cached.getPayloadJson())
                );
            }
        }

        // 2. 缓存未命中：解析用户/系统 CHAT 模型并调用 ai-python
        Long providerId = req != null ? parseOptionalId(req.providerId()) : null;
        AiProviderService.ResolvedProviderRuntime chatRt = requireChatProviderForVocab(currentUser, providerId, "VOCAB_AI_ASSIST");
        Map<String, Object> pyPayload = new LinkedHashMap<>();
        pyPayload.put("word", word.getWord());
        pyPayload.put("phonetic", word.getPhonetic() != null ? word.getPhonetic() : "");
        pyPayload.put("translation", word.getTranslation() != null ? word.getTranslation() : "");
        pyPayload.put("definition", word.getDefinition() != null ? word.getDefinition() : "");
        pyPayload.put("content_type", contentType);
        pyPayload.put("chat_provider", buildChatProviderMap(chatRt));

        long started = System.nanoTime();
        JsonNode pyResp;
        try {
            pyResp = aiPythonClient.postInternalJson("/internal/v1/vocab/ai-word-assist", pyPayload, Duration.ofSeconds(90));
            recordVocabAiLog(currentUser.userId(), chatRt, "VOCAB_AI_ASSIST", pyResp, started, null);
        } catch (Exception ex) {
            recordVocabAiLog(currentUser.userId(), chatRt, "VOCAB_AI_ASSIST", null, started, ex.getMessage());
            throw ex;
        }

        JsonNode payloadNode = pyResp.path("payload");
        String payloadJson = writeJsonSafe(payloadNode);
        String modelName = pyResp.path("modelName").asText(chatRt.litellmModel());

        // 3. 写入全局缓存表（幂等 upsert）
        if (aiContentMapper != null) {
            VocabAiContent existing = aiContentMapper.selectOne(
                    new LambdaQueryWrapper<VocabAiContent>()
                            .eq(VocabAiContent::getWordId, wordId)
                            .eq(VocabAiContent::getContentType, contentType)
                            .last("LIMIT 1")
            );
            if (existing == null) {
                VocabAiContent row = new VocabAiContent();
                row.setWordId(wordId);
                row.setContentType(contentType);
                row.setPayloadJson(payloadJson);
                row.setModelName(modelName);
                try {
                    aiContentMapper.insert(row);
                } catch (Exception dupEx) {
                    log.debug("Concurrent vocab_ai_content insert ignored for wordId={}: {}", wordId, dupEx.getMessage());
                }
            } else {
                existing.setPayloadJson(payloadJson);
                existing.setModelName(modelName);
                aiContentMapper.updateById(existing);
            }
        }

        return new VocabDtos.WordAiAssistResponse(
                String.valueOf(wordId),
                word.getWord(),
                contentType,
                false,
                modelName,
                parseJsonObjectSafe(payloadJson)
        );
    }

    /**
     * AI 串词微故事：将本组刚学或易错的 3~18 个单词串联成约 150 词趣味英文短文（附译文与词典释义用于前端悬停查词）。
     */
    public VocabDtos.MicroStoryResponse generateMicroStory(
            AuthenticatedUser currentUser,
            VocabDtos.MicroStoryRequest req
    ) {
        List<Long> targetWordIds = new ArrayList<>();
        if (req != null && req.wordIds() != null) {
            for (String raw : req.wordIds()) {
                Long id = parseOptionalId(raw);
                if (id != null && !targetWordIds.contains(id) && targetWordIds.size() < 18) {
                    targetWordIds.add(id);
                }
            }
        }
        // 未传词列表时，自动取用户最近学习的 12 个单词
        if (targetWordIds.isEmpty()) {
            targetWordIds = jdbcTemplate.queryForList(
                    "SELECT word_id FROM vocab_user_progress WHERE user_id = ? ORDER BY updated_at DESC LIMIT 12",
                    Long.class, currentUser.userId()
            );
        }
        if (targetWordIds.isEmpty()) {
            throw BusinessException.badRequest(40098, "请先在训练台学习几个单词，再生成串词微故事");
        }

        List<VocabWord> words = wordMapper.selectBatchIds(targetWordIds);
        if (words.isEmpty()) {
            throw BusinessException.badRequest(40098, "未找到有效目标单词");
        }

        Long providerId = req != null ? parseOptionalId(req.providerId()) : null;
        AiProviderService.ResolvedProviderRuntime chatRt = requireChatProviderForVocab(currentUser, providerId, "VOCAB_AI_STORY");

        List<Map<String, String>> pyWords = words.stream()
                .map(w -> Map.of(
                        "word", w.getWord(),
                        "translation", w.getTranslation() != null ? w.getTranslation() : ""
                ))
                .toList();
        Map<String, Object> pyPayload = new LinkedHashMap<>();
        pyPayload.put("words", pyWords);
        pyPayload.put("chat_provider", buildChatProviderMap(chatRt));

        long started = System.nanoTime();
        JsonNode pyResp;
        try {
            pyResp = aiPythonClient.postInternalJson("/internal/v1/vocab/ai-story", pyPayload, Duration.ofSeconds(110));
            recordVocabAiLog(currentUser.userId(), chatRt, "VOCAB_AI_STORY", pyResp, started, null);
        } catch (Exception ex) {
            recordVocabAiLog(currentUser.userId(), chatRt, "VOCAB_AI_STORY", null, started, ex.getMessage());
            throw ex;
        }

        List<VocabDtos.StoryTargetWordDto> targetDtos = words.stream()
                .map(w -> new VocabDtos.StoryTargetWordDto(
                        String.valueOf(w.getId()), w.getWord(), w.getPhonetic(), w.getTranslation()
                ))
                .toList();

        return new VocabDtos.MicroStoryResponse(
                pyResp.path("titleEn").asText("Vocabulary Micro-Story"),
                pyResp.path("titleZh").asText("情景串词微故事"),
                pyResp.path("storyEn").asText(""),
                pyResp.path("storyZh").asText(""),
                pyResp.path("modelName").asText(chatRt.litellmModel()),
                targetDtos
        );
    }

    /**
     * 结合课程知识库 RAG 造句（严守 ADR-018：先校验知识库读权限，不写入全局 vocab_ai_content 缓存）。
     */
    public VocabDtos.KbSentenceResponse generateKbSentences(
            AuthenticatedUser currentUser,
            VocabDtos.KbSentenceRequest req
    ) {
        Long wordId = parseRequiredId(req.wordId(), "无效的单词 ID");
        Long kbId = parseRequiredId(req.kbId(), "无效的知识库 ID");
        VocabWord word = wordMapper.selectById(wordId);
        if (word == null) {
            throw BusinessException.notFound(40491, "单词不存在");
        }
        // 严格鉴权：无权访问他人私有知识库直接返回 403
        KnowledgeBase kb = knowledgeBaseService.requireReadableKb(currentUser, kbId);

        Long providerId = parseOptionalId(req.providerId());
        AiProviderService.ResolvedProviderRuntime chatRt = requireChatProviderForVocab(currentUser, providerId, "VOCAB_AI_KB_SENTENCE");
        AiProviderService.ResolvedProviderRuntime embRt = tryResolveEmbeddingProviderForVocab(currentUser);

        List<KbNode> nodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getKbId, kbId)
                        .orderByAsc(KbNode::getSortOrder)
                        .last("LIMIT 6")
        );
        List<String> snippets = new ArrayList<>();
        for (KbNode n : nodes) {
            String body = (n.getContentMarkdown() != null && !n.getContentMarkdown().isBlank())
                    ? n.getContentMarkdown()
                    : (n.getSummary() != null ? n.getSummary() : "");
            if (!body.isBlank()) {
                String combined = (n.getTitle() != null ? n.getTitle() + "：" : "") + body;
                snippets.add(combined.length() > 600 ? combined.substring(0, 600) : combined);
            }
        }

        Map<String, Object> pyPayload = new LinkedHashMap<>();
        pyPayload.put("word", word.getWord());
        pyPayload.put("translation", word.getTranslation() != null ? word.getTranslation() : "");
        pyPayload.put("kb_id", String.valueOf(kbId));
        pyPayload.put("kb_name", kb.getName());
        pyPayload.put("node_snippets", snippets);
        pyPayload.put("chat_provider", buildChatProviderMap(chatRt));
        if (embRt != null) {
            Map<String, Object> embMap = new LinkedHashMap<>();
            embMap.put("litellm_model", embRt.litellmModel());
            embMap.put("api_base", embRt.config().getBaseUrl());
            embMap.put("api_key", embRt.decryptedApiKey());
            pyPayload.put("embedding_provider", embMap);
        }

        long started = System.nanoTime();
        JsonNode pyResp;
        try {
            pyResp = aiPythonClient.postInternalJson("/internal/v1/vocab/ai-kb-sentences", pyPayload, Duration.ofSeconds(110));
            recordVocabAiLog(currentUser.userId(), chatRt, "VOCAB_AI_KB_SENTENCE", pyResp, started, null);
        } catch (Exception ex) {
            recordVocabAiLog(currentUser.userId(), chatRt, "VOCAB_AI_KB_SENTENCE", null, started, ex.getMessage());
            throw ex;
        }

        List<VocabDtos.KbSentenceItemDto> sentences = new ArrayList<>();
        if (pyResp.path("sentences").isArray()) {
            for (JsonNode s : pyResp.path("sentences")) {
                sentences.add(new VocabDtos.KbSentenceItemDto(
                        s.path("en").asText(""),
                        s.path("zh").asText(""),
                        s.path("contextNote").asText("")
                ));
            }
        }
        List<VocabDtos.KbSentenceSourceDto> sources = new ArrayList<>();
        if (pyResp.path("sources").isArray()) {
            for (JsonNode src : pyResp.path("sources")) {
                Integer pno = src.has("pageNo") && !src.get("pageNo").isNull() ? src.get("pageNo").asInt() : null;
                sources.add(new VocabDtos.KbSentenceSourceDto(
                        src.path("filename").asText(kb.getName()),
                        pno,
                        src.path("snippet").asText("")
                ));
            }
        }

        return new VocabDtos.KbSentenceResponse(
                String.valueOf(wordId),
                word.getWord(),
                String.valueOf(kbId),
                kb.getName(),
                pyResp.path("modelName").asText(chatRt.litellmModel()),
                sentences,
                sources
        );
    }

    private Map<String, String> computePreviewIntervals(
            QueueRawItem item,
            VocabScheduleStrategy strategy,
            LocalDateTime now
    ) {
        VocabUserProgress snap = null;
        if (!"NEW".equalsIgnoreCase(item.status)) {
            snap = new VocabUserProgress();
            snap.setStatus(item.status);
            snap.setStage(item.stage);
            snap.setEaseFactor(BigDecimal.valueOf(item.easeFactor));
            snap.setIntervalMinutes(item.intervalMinutes);
            snap.setRepetitions(item.repetitions);
            snap.setLapses(item.lapses);
            snap.setLastReviewedAt(now.minusHours(1));
        }
        Map<String, String> map = new LinkedHashMap<>();
        map.put("KNOW", strategy.schedule(snap, "KNOW", now).intervalLabel());
        VocabScheduleStrategy.ScheduleResult fuzzy = strategy.schedule(snap, "FUZZY", now);
        map.put("FUZZY", fuzzy.requeueInSession() ? "本轮延后" : fuzzy.intervalLabel());
        map.put("FORGOT", strategy.schedule(snap, "FORGOT", now).intervalLabel());
        return map;
    }

    private AiProviderService.ResolvedProviderRuntime requireChatProviderForVocab(
            AuthenticatedUser user,
            Long providerId,
            String scene
    ) {
        if (aiProviderService == null) {
            throw BusinessException.badRequest(40099, "AI 模型服务未就绪，请检查配置");
        }
        return aiProviderService.resolveRuntimeProvider(user, "CHAT", providerId, scene);
    }

    private AiProviderService.ResolvedProviderRuntime tryResolveEmbeddingProviderForVocab(AuthenticatedUser user) {
        if (aiProviderService == null) return null;
        try {
            return aiProviderService.resolveRuntimeProvider(user, "EMBEDDING", null, "VOCAB_KB_EMBED");
        } catch (Exception ignored) {
            return null;
        }
    }

    private Map<String, Object> buildChatProviderMap(AiProviderService.ResolvedProviderRuntime rt) {
        AiProviderConfig cfg = rt.config();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("litellm_model", rt.litellmModel());
        map.put("api_base", cfg.getBaseUrl());
        map.put("api_key", rt.decryptedApiKey());
        map.put("supports_reasoning_effort", Integer.valueOf(1).equals(cfg.getSupportsReasoningEffort()));
        return map;
    }

    private void recordVocabAiLog(
            Long userId,
            AiProviderService.ResolvedProviderRuntime rt,
            String scene,
            JsonNode pyResp,
            long startedNanos,
            String errMsg
    ) {
        if (aiProviderService == null || rt == null) return;
        int latencyMs = pyResp != null
                ? pyResp.path("latency_ms").asInt((int) ((System.nanoTime() - startedNanos) / 1_000_000L))
                : (int) ((System.nanoTime() - startedNanos) / 1_000_000L);
        JsonNode usage = pyResp != null ? pyResp.path("usage") : null;
        aiProviderService.recordCallLog(
                userId,
                rt.config(),
                scene,
                usage != null ? usage.path("prompt_tokens").asInt(0) : 0,
                usage != null ? usage.path("completion_tokens").asInt(0) : 0,
                usage != null ? usage.path("total_tokens").asInt(0) : 0,
                latencyMs,
                errMsg == null ? "SUCCESS" : "FAILED",
                errMsg
        );
    }

    private String writeJsonSafe(Object obj) {
        try {
            ObjectMapper om = this.objectMapper != null ? this.objectMapper : new ObjectMapper();
            return om.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private Object parseJsonObjectSafe(String raw) {
        try {
            ObjectMapper om = this.objectMapper != null ? this.objectMapper : new ObjectMapper();
            return om.readValue(raw, Object.class);
        } catch (Exception ex) {
            return Map.of();
        }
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
            try {
                preferenceMapper.insert(pref);
            } catch (org.springframework.dao.DuplicateKeyException ignored) {
                VocabUserPreference existing = preferenceMapper.selectById(userId);
                if (existing != null) {
                    return existing;
                }
            }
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
                    WHERE vbw.book_id = ? AND vup.status <> 'NEW' AND vup.next_review_at <= ?
                    """, Integer.class, userId, activeBookId, LocalDateTime.now());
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
            int intervalMinutes,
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
