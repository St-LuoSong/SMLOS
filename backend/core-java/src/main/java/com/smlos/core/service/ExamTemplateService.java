package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.dto.ExamTemplateDtos;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.entity.ExamTemplate;
import com.smlos.core.mapper.ExamTemplateMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 试题模板库与样卷 AI 结构识别服务（TASK-024 / REQ-012 / ADR-019）。
 * 约束：样卷仅存放于 MinIO exam-templates/{userId}/ 前缀，不写入知识库与 Qdrant。
 */
@Service
public class ExamTemplateService {

    private static final Logger log = LoggerFactory.getLogger(ExamTemplateService.class);

    public static final Set<String> SUPPORTED_SAMPLE_EXTS = Set.of("pdf", "docx", "md");
    public static final long MAX_SAMPLE_SIZE_BYTES = 20L * 1024 * 1024; // 20MB
    public static final Set<String> VALID_DIFFICULTY_PREFS = Set.of(
            "TEMPLATE_DEFAULT", "FOUNDATION", "STANDARD", "CHALLENGE"
    );

    public record PreviewStreamPayload(InputStream stream, String filename, String mediaType) {}

    private final ExamTemplateMapper templateMapper;
    private final MinioStorageService minioStorageService;
    private final AiProviderService aiProviderService;
    private final AiPythonClient aiPythonClient;
    private final ExamService examService;
    private final ObjectMapper objectMapper;

    public ExamTemplateService(
            ExamTemplateMapper templateMapper,
            MinioStorageService minioStorageService,
            AiProviderService aiProviderService,
            AiPythonClient aiPythonClient,
            ExamService examService,
            ObjectMapper objectMapper
    ) {
        this.templateMapper = templateMapper;
        this.minioStorageService = minioStorageService;
        this.aiProviderService = aiProviderService;
        this.aiPythonClient = aiPythonClient;
        this.examService = examService;
        this.objectMapper = objectMapper;
    }

    public List<ExamTemplateDtos.ExamTemplateResponse> listTemplates(
            AuthenticatedUser currentUser,
            String scope,
            String examType,
            String subjectTag,
            String keyword
    ) {
        LambdaQueryWrapper<ExamTemplate> query = new LambdaQueryWrapper<ExamTemplate>()
                .and(w -> w.eq(ExamTemplate::getScope, "SYSTEM")
                        .or(u -> u.eq(ExamTemplate::getScope, "USER")
                                .eq(ExamTemplate::getOwnerUserId, currentUser.userId())))
                .orderByAsc(ExamTemplate::getSortOrder)
                .orderByDesc(ExamTemplate::getUpdatedAt)
                .orderByAsc(ExamTemplate::getId);

        if (scope != null && !scope.isBlank() && !"ALL".equalsIgnoreCase(scope.trim())) {
            String sc = scope.trim().toUpperCase(Locale.ROOT);
            if ("SYSTEM".equals(sc) || "USER".equals(sc)) {
                query.eq(ExamTemplate::getScope, sc);
            }
        }
        if (examType != null && !examType.isBlank() && !"ALL".equalsIgnoreCase(examType.trim())) {
            query.eq(ExamTemplate::getExamType, examType.trim());
        }
        if (subjectTag != null && !subjectTag.isBlank() && !"ALL".equalsIgnoreCase(subjectTag.trim())) {
            query.eq(ExamTemplate::getSubjectTag, subjectTag.trim());
        }

        List<ExamTemplate> rows = templateMapper.selectList(query);
        String kw = keyword != null ? keyword.trim().toLowerCase(Locale.ROOT) : "";
        return rows.stream()
                .filter(t -> kw.isEmpty() || matchesKeyword(t, kw))
                .map(t -> toResponse(currentUser, t))
                .toList();
    }

    public ExamTemplateDtos.ExamTemplateResponse getTemplateDetail(AuthenticatedUser currentUser, Long templateId) {
        ExamTemplate tpl = requireReadableTemplate(currentUser, templateId);
        return toResponse(currentUser, tpl);
    }

    public ExamTemplate requireReadableTemplate(AuthenticatedUser currentUser, Long templateId) {
        ExamTemplate tpl = templateMapper.selectById(templateId);
        if (tpl == null) {
            throw BusinessException.notFound(40480, "试题模板不存在");
        }
        if ("SYSTEM".equalsIgnoreCase(tpl.getScope())) {
            return tpl;
        }
        if ("USER".equalsIgnoreCase(tpl.getScope()) && currentUser.userId().equals(tpl.getOwnerUserId())) {
            return tpl;
        }
        throw BusinessException.forbidden(40381, "无权访问该私有试题模板");
    }

    /**
     * 上传样卷（.pdf/.docx/.md）至 MinIO exam-templates/{userId}/ 隔离前缀并调用 Python 识别试卷结构。
     */
    public ExamTemplateDtos.TemplateScanResponse uploadAndScanSample(
            AuthenticatedUser currentUser,
            MultipartFile file,
            String providerIdRaw
    ) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.badRequest(40083, "请选择要上传的试卷样卷文件");
        }
        if (file.getSize() > MAX_SAMPLE_SIZE_BYTES) {
            throw BusinessException.badRequest(40084, "样卷文件大小不能超过 20MB");
        }
        String originalFilename = sanitizeFilename(file.getOriginalFilename());
        String ext = extractExt(originalFilename);
        if (!SUPPORTED_SAMPLE_EXTS.contains(ext)) {
            throw BusinessException.badRequest(40085, "样卷仅支持 .pdf、.docx、.md 格式");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception ex) {
            throw BusinessException.badRequest(40086, "读取上传样卷失败：" + ex.getMessage());
        }

        String bucket = minioStorageService.getRawBucket();
        String objectKey = "exam-templates/" + currentUser.userId() + "/" + UUID.randomUUID() + "." + ext;
        minioStorageService.uploadBytes(bucket, objectKey, bytes, mediaTypeForExt(ext));

        Long providerId = parseOptionalId(providerIdRaw);
        AiProviderService.ResolvedProviderRuntime chatRuntime = tryResolveChatProvider(currentUser, providerId);

        Map<String, Object> pyPayload = new LinkedHashMap<>();
        pyPayload.put("minio_bucket", bucket);
        pyPayload.put("minio_object_key", objectKey);
        pyPayload.put("filename", originalFilename);
        pyPayload.put("file_ext", ext);
        if (chatRuntime != null) {
            pyPayload.put("chat_provider", buildChatProviderMap(chatRuntime));
        }

        long startNanos = System.nanoTime();
        JsonNode pyResp;
        try {
            pyResp = aiPythonClient.postInternalJson(
                    "/internal/v1/exam/recognize-template",
                    pyPayload,
                    Duration.ofSeconds(120)
            );
            if (chatRuntime != null && "AI".equalsIgnoreCase(pyResp.path("recognizedBy").asText())) {
                JsonNode usage = pyResp.path("usage");
                int latencyMs = pyResp.path("latency_ms").asInt((int) ((System.nanoTime() - startNanos) / 1_000_000L));
                aiProviderService.recordCallLog(
                        currentUser.userId(),
                        chatRuntime.config(),
                        "EXAM_TEMPLATE_SCAN",
                        usage.path("prompt_tokens").asInt(0),
                        usage.path("completion_tokens").asInt(0),
                        usage.path("total_tokens").asInt(0),
                        latencyMs,
                        "SUCCESS",
                        null
                );
            }
        } catch (Exception ex) {
            if (chatRuntime != null) {
                int latencyMs = (int) ((System.nanoTime() - startNanos) / 1_000_000L);
                aiProviderService.recordCallLog(
                        currentUser.userId(),
                        chatRuntime.config(),
                        "EXAM_TEMPLATE_SCAN",
                        0, 0, 0,
                        latencyMs,
                        "FAILED",
                        ex.getMessage()
                );
            }
            minioStorageService.removeObjectQuietly(bucket, objectKey);
            throw ex;
        }

        ExamTemplateDtos.HeaderConfigDto header = parseHeaderNode(pyResp.path("headerConfig"));
        List<ExamTemplateDtos.TemplateSectionDto> sections = parseSectionsNode(pyResp.path("sections"));
        ExamTemplateDtos.FormattingConfigDto formatting = parseFormattingNode(pyResp.path("formatting"));
        JsonNode scNode = pyResp.path("scoreCheck");
        Double declared = scNode.has("declaredTotalScore") && !scNode.get("declaredTotalScore").isNull()
                ? scNode.get("declaredTotalScore").asDouble()
                : null;
        double computed = scNode.path("computedTotalScore").asDouble(pyResp.path("totalScore").asDouble(100.0));
        ExamTemplateDtos.ScoreCheckDto scoreCheck = new ExamTemplateDtos.ScoreCheckDto(
                declared,
                computed,
                scNode.path("matched").asBoolean(true),
                scNode.path("warning").asText("")
        );
        List<String> warnings = new ArrayList<>();
        if (pyResp.path("warnings").isArray()) {
            for (JsonNode w : pyResp.path("warnings")) {
                if (w.isTextual() && !w.asText().isBlank()) {
                    warnings.add(w.asText());
                }
            }
        }

        return new ExamTemplateDtos.TemplateScanResponse(
                objectKey,
                originalFilename,
                ext,
                pyResp.path("recognizedBy").asText("RULE_FALLBACK"),
                pyResp.path("name").asText(originalFilename),
                pyResp.path("subjectTag").asText("通用课程"),
                pyResp.path("examType").asText("期末闭卷考试"),
                pyResp.path("description").asText(""),
                pyResp.path("durationMinutes").asInt(90),
                computed,
                header,
                sections,
                formatting,
                scoreCheck,
                warnings
        );
    }

    public PreviewStreamPayload openDraftPreview(AuthenticatedUser currentUser, String draftKey, String filenameHint) {
        validateUserOwnedDraftKey(currentUser.userId(), draftKey);
        String ext = extractExt(draftKey);
        String filename = (filenameHint != null && !filenameHint.isBlank())
                ? sanitizeFilename(filenameHint)
                : ("sample." + ext);
        InputStream stream = minioStorageService.downloadStream(minioStorageService.getRawBucket(), draftKey);
        return new PreviewStreamPayload(stream, filename, mediaTypeForExt(ext));
    }

    public PreviewStreamPayload openTemplateSourcePreview(AuthenticatedUser currentUser, Long templateId) {
        ExamTemplate tpl = requireReadableTemplate(currentUser, templateId);
        if (tpl.getSourceMinioKey() == null || tpl.getSourceMinioKey().isBlank()) {
            throw BusinessException.notFound(40481, "该试题模板未关联原始样卷文件");
        }
        String bucket = (tpl.getSourceMinioBucket() != null && !tpl.getSourceMinioBucket().isBlank())
                ? tpl.getSourceMinioBucket()
                : minioStorageService.getRawBucket();
        String ext = tpl.getSourceFileExt() != null ? tpl.getSourceFileExt().toLowerCase(Locale.ROOT) : extractExt(tpl.getSourceMinioKey());
        String filename = tpl.getSourceFilename() != null && !tpl.getSourceFilename().isBlank()
                ? tpl.getSourceFilename()
                : (tpl.getName() + "." + ext);
        InputStream stream = minioStorageService.downloadStream(bucket, tpl.getSourceMinioKey());
        return new PreviewStreamPayload(stream, filename, mediaTypeForExt(ext));
    }

    @Transactional
    public ExamTemplateDtos.ExamTemplateResponse createTemplate(
            AuthenticatedUser currentUser,
            ExamTemplateDtos.SaveExamTemplateRequest req
    ) {
        NormalizedTemplateData normalized = normalizeSaveRequest(req);
        ExamTemplate entity = new ExamTemplate();
        entity.setScope("USER");
        entity.setOwnerUserId(currentUser.userId());
        applyNormalizedFields(entity, normalized);
        if (req.draftKey() != null && !req.draftKey().isBlank()) {
            validateUserOwnedDraftKey(currentUser.userId(), req.draftKey().trim());
            String key = req.draftKey().trim();
            String ext = req.sourceFileExt() != null && !req.sourceFileExt().isBlank()
                    ? req.sourceFileExt().trim().toLowerCase(Locale.ROOT)
                    : extractExt(key);
            entity.setSourceMinioBucket(minioStorageService.getRawBucket());
            entity.setSourceMinioKey(key);
            entity.setSourceFileExt(ext);
            entity.setSourceFilename(req.sourceFilename() != null && !req.sourceFilename().isBlank()
                    ? sanitizeFilename(req.sourceFilename())
                    : (normalized.name + "." + ext));
        }
        entity.setUsageCount(0);
        entity.setSortOrder(500);
        templateMapper.insert(entity);
        ExamTemplate saved = templateMapper.selectById(entity.getId());
        return toResponse(currentUser, saved != null ? saved : entity);
    }

    @Transactional
    public ExamTemplateDtos.ExamTemplateResponse updateTemplate(
            AuthenticatedUser currentUser,
            Long templateId,
            ExamTemplateDtos.SaveExamTemplateRequest req
    ) {
        ExamTemplate existing = requireOwnedUserTemplate(currentUser, templateId);
        NormalizedTemplateData normalized = normalizeSaveRequest(req);
        applyNormalizedFields(existing, normalized);
        templateMapper.updateById(existing);
        ExamTemplate saved = templateMapper.selectById(templateId);
        return toResponse(currentUser, saved != null ? saved : existing);
    }

    @Transactional
    public void deleteTemplate(AuthenticatedUser currentUser, Long templateId) {
        ExamTemplate existing = requireOwnedUserTemplate(currentUser, templateId);
        templateMapper.deleteById(templateId);
        if (existing.getSourceMinioKey() != null && !existing.getSourceMinioKey().isBlank()) {
            String bucket = existing.getSourceMinioBucket() != null && !existing.getSourceMinioBucket().isBlank()
                    ? existing.getSourceMinioBucket()
                    : minioStorageService.getRawBucket();
            minioStorageService.removeObjectQuietly(bucket, existing.getSourceMinioKey());
        }
    }

    /**
     * 「模板 + 多知识库 + AI」联合按模出卷：严格遵循模板大题顺序、题型、题量与单题分值映射为 GenerateExamRequest。
     */
    @Transactional
    public ExamDtos.PaperPreviewDetailResponse generatePaperFromTemplate(
            AuthenticatedUser currentUser,
            Long templateId,
            ExamTemplateDtos.GenerateFromTemplateRequest req
    ) {
        ExamTemplate tpl = requireReadableTemplate(currentUser, templateId);
        List<ExamTemplateDtos.TemplateSectionDto> tplSections = parseSectionsJson(tpl.getSectionsJson());
        if (tplSections.isEmpty()) {
            throw BusinessException.badRequest(40087, "该模板大题配置为空，请先编辑模板补充大题结构");
        }
        ExamTemplateDtos.FormattingConfigDto formatting = parseFormattingJson(tpl.getFormattingJson());
        String diffPref = normalizeDifficultyPreference(req.difficultyPreference());
        boolean includeSampleStyle = req.includeSampleStyle() == null || req.includeSampleStyle();

        List<ExamDtos.QuestionTypeSpecRequest> mappedSpecs = new ArrayList<>();
        List<ExamDtos.PaperSectionDto> mappedSections = new ArrayList<>();
        int secIndex = 0;
        for (ExamTemplateDtos.TemplateSectionDto sec : tplSections) {
            secIndex++;
            int secNo = sec.sectionNo() >= 1 ? sec.sectionNo() : secIndex;
            String mappedDifficulty = mapDifficultyByPreference(sec.difficulty(), diffPref);
            int qCount = sec.questionCount() != null ? sec.questionCount() : 1;
            double perScore = sec.scorePerQuestion() != null ? roundScore(sec.scorePerQuestion()) : 5.0;
            String title = sec.title() != null && !sec.title().isBlank()
                    ? sec.title().trim()
                    : ("第 " + secNo + " 大题");
            String desc = sec.instruction() != null ? sec.instruction().trim() : "";

            mappedSpecs.add(new ExamDtos.QuestionTypeSpecRequest(
                    sec.questionType(),
                    mappedDifficulty,
                    qCount,
                    perScore,
                    secNo,
                    title,
                    desc
            ));
            mappedSections.add(new ExamDtos.PaperSectionDto(
                    secNo,
                    title,
                    desc,
                    sec.questionType(),
                    roundScore(qCount * perScore),
                    qCount
            ));
        }

        String multiPolicy = (req.multiChoicePolicy() != null && !req.multiChoicePolicy().isBlank())
                ? req.multiChoicePolicy().trim()
                : (formatting != null && formatting.multiChoicePolicy() != null && !formatting.multiChoicePolicy().isBlank()
                        ? formatting.multiChoicePolicy()
                        : "HALF_ON_PARTIAL");

        int duration = req.durationMinutes() != null
                ? req.durationMinutes()
                : (tpl.getDurationMinutes() != null ? tpl.getDurationMinutes() : 90);

        String mergedInstruction = buildTemplateInstruction(tpl, tplSections, diffPref, includeSampleStyle, req.customInstruction());
        String paperTitle = (req.title() != null && !req.title().isBlank())
                ? req.title().trim()
                : (tpl.getName() + " · 智能组卷");
        String paperDesc = (req.description() != null && !req.description().isBlank())
                ? req.description().trim()
                : ("按模板「" + tpl.getName() + "」（" + tpl.getExamType() + "）生成");

        ExamDtos.GenerateExamRequest mappedReq = new ExamDtos.GenerateExamRequest(
                req.kbIds().get(0),
                req.kbIds(),
                String.valueOf(tpl.getId()),
                paperTitle.length() > 200 ? paperTitle.substring(0, 200) : paperTitle,
                paperDesc.length() > 1000 ? paperDesc.substring(0, 1000) : paperDesc,
                req.kbNodeIds(),
                req.generationMode() != null && !req.generationMode().isBlank() ? req.generationMode() : "HYBRID",
                multiPolicy,
                mappedSpecs,
                mappedSections,
                req.bankReuseRatio(),
                req.providerId(),
                req.reasoningEffort(),
                mergedInstruction,
                req.openAt(),
                req.deadlineAt(),
                duration
        );

        ExamDtos.PaperPreviewDetailResponse detail = examService.generatePaper(currentUser, mappedReq);

        tpl.setUsageCount((tpl.getUsageCount() != null ? tpl.getUsageCount() : 0) + 1);
        templateMapper.updateById(tpl);
        return detail;
    }

    private ExamTemplate requireOwnedUserTemplate(AuthenticatedUser currentUser, Long templateId) {
        ExamTemplate tpl = templateMapper.selectById(templateId);
        if (tpl == null) {
            throw BusinessException.notFound(40480, "试题模板不存在");
        }
        if (!"USER".equalsIgnoreCase(tpl.getScope()) || !currentUser.userId().equals(tpl.getOwnerUserId())) {
            throw BusinessException.forbidden(40382, "仅可修改或删除本人创建的个人试题模板，系统内置模板不可改动");
        }
        return tpl;
    }

    private record NormalizedTemplateData(
            String name,
            String subjectTag,
            String examType,
            String description,
            int durationMinutes,
            double totalScore,
            ExamTemplateDtos.HeaderConfigDto headerConfig,
            List<ExamTemplateDtos.TemplateSectionDto> sections,
            ExamTemplateDtos.FormattingConfigDto formatting
    ) {}

    private NormalizedTemplateData normalizeSaveRequest(ExamTemplateDtos.SaveExamTemplateRequest req) {
        if (req.sections() == null || req.sections().isEmpty()) {
            throw BusinessException.badRequest(40087, "请至少配置一个大题分区");
        }
        if (req.sections().size() > 12) {
            throw BusinessException.badRequest(40087, "单套试卷模板最多配置 12 个大题分区");
        }

        List<ExamTemplateDtos.TemplateSectionDto> normalizedSections = new ArrayList<>();
        int totalQ = 0;
        double totalScore = 0.0;
        int secNo = 0;
        for (ExamTemplateDtos.TemplateSectionDto raw : req.sections()) {
            secNo++;
            String qType = raw.questionType() != null ? raw.questionType().trim().toUpperCase(Locale.ROOT) : "";
            if (!ExamService.VALID_QUESTION_TYPES.contains(qType)) {
                throw BusinessException.badRequest(40088, "模板大题包含不支持的题型：" + raw.questionType());
            }
            String diff = raw.difficulty() != null && !raw.difficulty().isBlank()
                    ? raw.difficulty().trim().toUpperCase(Locale.ROOT)
                    : "MEDIUM";
            if (!ExamService.VALID_DIFFICULTIES.contains(diff)) {
                diff = "MEDIUM";
            }
            int cnt = raw.questionCount() != null ? raw.questionCount() : 1;
            if (cnt < 1 || cnt > ExamService.MAX_SPEC_COUNT) {
                throw BusinessException.badRequest(40089, "单个大题题量必须在 1 到 " + ExamService.MAX_SPEC_COUNT + " 之间");
            }
            totalQ += cnt;
            if (totalQ > ExamService.MAX_PAPER_QUESTIONS) {
                throw BusinessException.badRequest(40089, "模板总题量不能超过 " + ExamService.MAX_PAPER_QUESTIONS + " 题");
            }
            double perScore = roundScore(raw.scorePerQuestion());
            if (perScore < 0.5 || perScore > 100.0) {
                throw BusinessException.badRequest(40089, "单题分值必须在 0.5 到 100 之间");
            }
            double secTotal = roundScore(cnt * perScore);
            totalScore = roundScore(totalScore + secTotal);

            List<String> samples = new ArrayList<>();
            if (raw.sampleQuestions() != null) {
                for (String s : raw.sampleQuestions()) {
                    if (s != null && !s.isBlank() && samples.size() < 2) {
                        String trimmed = s.trim();
                        samples.add(trimmed.length() > 280 ? trimmed.substring(0, 280) : trimmed);
                    }
                }
            }

            normalizedSections.add(new ExamTemplateDtos.TemplateSectionDto(
                    secNo,
                    raw.title().trim(),
                    qType,
                    diff,
                    cnt,
                    perScore,
                    secTotal,
                    raw.instruction() != null ? raw.instruction().trim() : "",
                    samples
            ));
        }

        ExamTemplateDtos.HeaderConfigDto header = req.headerConfig() != null
                ? new ExamTemplateDtos.HeaderConfigDto(
                        trimToEmpty(req.headerConfig().institution()),
                        trimToEmpty(req.headerConfig().subtitle()),
                        req.headerConfig().candidateFields() != null && !req.headerConfig().candidateFields().isEmpty()
                                ? req.headerConfig().candidateFields().stream().filter(f -> f != null && !f.isBlank()).map(String::trim).limit(8).toList()
                                : List.of("学院", "专业班级", "姓名", "学号"),
                        trimToEmpty(req.headerConfig().notice())
                )
                : new ExamTemplateDtos.HeaderConfigDto("", "", List.of("学院", "专业班级", "姓名", "学号"), "");

        String multiPolicy = req.formatting() != null && req.formatting().multiChoicePolicy() != null
                && ExamService.VALID_MULTI_POLICIES.contains(req.formatting().multiChoicePolicy().trim().toUpperCase(Locale.ROOT))
                ? req.formatting().multiChoicePolicy().trim().toUpperCase(Locale.ROOT)
                : "HALF_ON_PARTIAL";

        ExamTemplateDtos.FormattingConfigDto formatting = new ExamTemplateDtos.FormattingConfigDto(
                req.formatting() == null || req.formatting().includeAnswerSpace() == null || req.formatting().includeAnswerSpace(),
                req.formatting() == null || req.formatting().includeAnalysisAppendix() == null || req.formatting().includeAnalysisAppendix(),
                multiPolicy,
                req.formatting() != null && req.formatting().paperStyle() != null && !req.formatting().paperStyle().isBlank()
                        ? req.formatting().paperStyle().trim()
                        : "STANDARD_ACADEMIC"
        );

        int duration = req.durationMinutes() != null ? req.durationMinutes() : 90;
        return new NormalizedTemplateData(
                req.name().trim(),
                req.subjectTag() != null && !req.subjectTag().isBlank() ? req.subjectTag().trim() : "通用课程",
                req.examType() != null && !req.examType().isBlank() ? req.examType().trim() : "期末闭卷考试",
                trimToNull(req.description()),
                duration,
                totalScore,
                header,
                normalizedSections,
                formatting
        );
    }

    private void applyNormalizedFields(ExamTemplate entity, NormalizedTemplateData data) {
        entity.setName(data.name);
        entity.setSubjectTag(data.subjectTag);
        entity.setExamType(data.examType);
        entity.setDescription(data.description);
        entity.setDurationMinutes(data.durationMinutes);
        entity.setTotalScore(BigDecimal.valueOf(data.totalScore).setScale(1, RoundingMode.HALF_UP));
        entity.setHeaderConfigJson(writeJson(data.headerConfig));
        entity.setSectionsJson(writeJson(data.sections));
        entity.setFormattingJson(writeJson(data.formatting));
    }

    public static String mapDifficultyByPreference(String sectionDifficulty, String preference) {
        String base = sectionDifficulty != null && ExamService.VALID_DIFFICULTIES.contains(sectionDifficulty.toUpperCase(Locale.ROOT))
                ? sectionDifficulty.toUpperCase(Locale.ROOT)
                : "MEDIUM";
        if ("FOUNDATION".equals(preference)) {
            return switch (base) {
                case "HELL" -> "HARD";
                case "HARD" -> "MEDIUM";
                default -> "EASY";
            };
        }
        if ("STANDARD".equals(preference)) {
            return "HELL".equals(base) ? "HARD" : base;
        }
        if ("CHALLENGE".equals(preference)) {
            return switch (base) {
                case "EASY" -> "MEDIUM";
                case "MEDIUM" -> "HARD";
                default -> "HELL";
            };
        }
        return base;
    }

    private String normalizeDifficultyPreference(String raw) {
        if (raw == null || raw.isBlank()) return "TEMPLATE_DEFAULT";
        String up = raw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_DIFFICULTY_PREFS.contains(up)) {
            throw BusinessException.badRequest(40088, "不支持的难度偏好：" + raw);
        }
        return up;
    }

    private String buildTemplateInstruction(
            ExamTemplate tpl,
            List<ExamTemplateDtos.TemplateSectionDto> sections,
            String diffPref,
            boolean includeSampleStyle,
            String userInstruction
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("严格遵循试卷模板「").append(tpl.getName()).append("」（").append(tpl.getExamType()).append("）风格命题。");
        if ("FOUNDATION".equals(diffPref)) {
            sb.append("整体偏向基础巩固与核心概念掌握。");
        } else if ("CHALLENGE".equals(diffPref)) {
            sb.append("整体偏向拔高挑战与综合深度思考。");
        }
        if (includeSampleStyle) {
            for (ExamTemplateDtos.TemplateSectionDto s : sections) {
                if (s.instruction() != null && !s.instruction().isBlank()) {
                    sb.append(s.title()).append("要求：").append(s.instruction()).append("；");
                }
                if (s.sampleQuestions() != null && !s.sampleQuestions().isEmpty()) {
                    sb.append(s.title()).append("参考样题风格：").append(s.sampleQuestions().get(0)).append("；");
                }
                if (sb.length() >= 360) break;
            }
        }
        if (userInstruction != null && !userInstruction.isBlank()) {
            sb.append("补充要求：").append(userInstruction.trim());
        }
        String res = sb.toString().trim();
        return res.length() > 500 ? res.substring(0, 500) : res;
    }

    private void validateUserOwnedDraftKey(Long userId, String key) {
        String expectedPrefix = "exam-templates/" + userId + "/";
        if (key == null || !key.startsWith(expectedPrefix) || key.contains("..") || key.contains("\\")) {
            throw BusinessException.forbidden(40383, "非法的样卷预览路径或无权访问他人样卷草稿");
        }
    }

    private AiProviderService.ResolvedProviderRuntime tryResolveChatProvider(AuthenticatedUser user, Long providerId) {
        try {
            return aiProviderService.resolveRuntimeProvider(user, "CHAT", providerId, "EXAM_TEMPLATE_SCAN");
        } catch (Exception ex) {
            log.info("No available chat provider for exam template scan, using rule fallback: {}", ex.getMessage());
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

    private ExamTemplateDtos.ExamTemplateResponse toResponse(AuthenticatedUser user, ExamTemplate tpl) {
        List<ExamTemplateDtos.TemplateSectionDto> sections = parseSectionsJson(tpl.getSectionsJson());
        int totalQuestions = sections.stream()
                .mapToInt(s -> s.questionCount() != null ? s.questionCount() : 0)
                .sum();
        boolean isOwnerUserTpl = "USER".equalsIgnoreCase(tpl.getScope())
                && user.userId().equals(tpl.getOwnerUserId());
        return new ExamTemplateDtos.ExamTemplateResponse(
                String.valueOf(tpl.getId()),
                tpl.getScope(),
                tpl.getOwnerUserId() != null ? String.valueOf(tpl.getOwnerUserId()) : null,
                tpl.getName(),
                tpl.getSubjectTag(),
                tpl.getExamType(),
                tpl.getDescription(),
                tpl.getDurationMinutes() != null ? tpl.getDurationMinutes() : 90,
                tpl.getTotalScore() != null ? tpl.getTotalScore().doubleValue() : 0.0,
                totalQuestions,
                parseHeaderJson(tpl.getHeaderConfigJson()),
                sections,
                parseFormattingJson(tpl.getFormattingJson()),
                tpl.getSourceFilename(),
                tpl.getSourceFileExt(),
                tpl.getSourceMinioKey() != null && !tpl.getSourceMinioKey().isBlank(),
                tpl.getUsageCount() != null ? tpl.getUsageCount() : 0,
                isOwnerUserTpl,
                isOwnerUserTpl,
                tpl.getCreatedAt(),
                tpl.getUpdatedAt()
        );
    }

    private boolean matchesKeyword(ExamTemplate t, String kw) {
        return contains(t.getName(), kw)
                || contains(t.getSubjectTag(), kw)
                || contains(t.getExamType(), kw)
                || contains(t.getDescription(), kw);
    }

    private boolean contains(String val, String kw) {
        return val != null && val.toLowerCase(Locale.ROOT).contains(kw);
    }

    private ExamTemplateDtos.HeaderConfigDto parseHeaderJson(String json) {
        if (json == null || json.isBlank()) {
            return new ExamTemplateDtos.HeaderConfigDto("", "", List.of("学院", "专业班级", "姓名", "学号"), "");
        }
        try {
            return objectMapper.readValue(json, ExamTemplateDtos.HeaderConfigDto.class);
        } catch (Exception ignored) {
            return new ExamTemplateDtos.HeaderConfigDto("", "", List.of("学院", "专业班级", "姓名", "学号"), "");
        }
    }

    private ExamTemplateDtos.HeaderConfigDto parseHeaderNode(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return new ExamTemplateDtos.HeaderConfigDto("", "", List.of("学院", "专业班级", "姓名", "学号"), "");
        }
        List<String> fields = new ArrayList<>();
        if (node.path("candidateFields").isArray()) {
            for (JsonNode n : node.path("candidateFields")) {
                if (n.isTextual() && !n.asText().isBlank()) fields.add(n.asText());
            }
        }
        if (fields.isEmpty()) fields = List.of("学院", "专业班级", "姓名", "学号");
        return new ExamTemplateDtos.HeaderConfigDto(
                node.path("institution").asText(""),
                node.path("subtitle").asText(""),
                fields,
                node.path("notice").asText("")
        );
    }

    private List<ExamTemplateDtos.TemplateSectionDto> parseSectionsJson(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private List<ExamTemplateDtos.TemplateSectionDto> parseSectionsNode(JsonNode node) {
        List<ExamTemplateDtos.TemplateSectionDto> out = new ArrayList<>();
        if (node != null && node.isArray()) {
            int idx = 0;
            for (JsonNode item : node) {
                idx++;
                List<String> samples = new ArrayList<>();
                if (item.path("sampleQuestions").isArray()) {
                    for (JsonNode s : item.path("sampleQuestions")) {
                        if (s.isTextual() && !s.asText().isBlank()) samples.add(s.asText());
                    }
                }
                int cnt = item.path("questionCount").asInt(1);
                double per = item.path("scorePerQuestion").asDouble(5.0);
                out.add(new ExamTemplateDtos.TemplateSectionDto(
                        item.path("sectionNo").asInt(idx),
                        item.path("title").asText("第 " + idx + " 大题"),
                        item.path("questionType").asText("SINGLE_CHOICE"),
                        item.path("difficulty").asText("MEDIUM"),
                        cnt,
                        per,
                        item.path("sectionTotalScore").asDouble(roundScore(cnt * per)),
                        item.path("instruction").asText(""),
                        samples
                ));
            }
        }
        return out;
    }

    private ExamTemplateDtos.FormattingConfigDto parseFormattingJson(String json) {
        if (json == null || json.isBlank()) {
            return new ExamTemplateDtos.FormattingConfigDto(true, true, "HALF_ON_PARTIAL", "STANDARD_ACADEMIC");
        }
        try {
            return objectMapper.readValue(json, ExamTemplateDtos.FormattingConfigDto.class);
        } catch (Exception ignored) {
            return new ExamTemplateDtos.FormattingConfigDto(true, true, "HALF_ON_PARTIAL", "STANDARD_ACADEMIC");
        }
    }

    private ExamTemplateDtos.FormattingConfigDto parseFormattingNode(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return new ExamTemplateDtos.FormattingConfigDto(true, true, "HALF_ON_PARTIAL", "STANDARD_ACADEMIC");
        }
        return new ExamTemplateDtos.FormattingConfigDto(
                node.path("includeAnswerSpace").asBoolean(true),
                node.path("includeAnalysisAppendix").asBoolean(true),
                node.path("multiChoicePolicy").asText("HALF_ON_PARTIAL"),
                node.path("paperStyle").asText("STANDARD_ACADEMIC")
        );
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new IllegalStateException("模板 JSON 序列化失败", ex);
        }
    }

    private double roundScore(Double val) {
        if (val == null || Double.isNaN(val) || Double.isInfinite(val)) return 0.0;
        return Math.round(val * 10.0) / 10.0;
    }

    private Long parseOptionalId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String sanitizeFilename(String raw) {
        if (raw == null || raw.isBlank()) return "sample.pdf";
        String cleaned = raw.replace("\\", "/");
        int slash = cleaned.lastIndexOf('/');
        if (slash >= 0) cleaned = cleaned.substring(slash + 1);
        cleaned = cleaned.replaceAll("[\\r\\n\\t]", "").trim();
        return cleaned.isEmpty() ? "sample.pdf" : (cleaned.length() > 200 ? cleaned.substring(0, 200) : cleaned);
    }

    private String extractExt(String filename) {
        if (filename == null) return "";
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) return "";
        return filename.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
    }

    private String mediaTypeForExt(String ext) {
        return switch (ext) {
            case "pdf" -> "application/pdf";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "md" -> "text/markdown; charset=UTF-8";
            default -> "application/octet-stream";
        };
    }

    private String trimToNull(String val) {
        if (val == null) return null;
        String t = val.trim();
        return t.isEmpty() ? null : t;
    }

    private String trimToEmpty(String val) {
        return val == null ? "" : val.trim();
    }
}
