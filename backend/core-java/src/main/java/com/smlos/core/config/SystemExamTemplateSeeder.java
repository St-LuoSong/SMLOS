package com.smlos.core.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.dto.ExamTemplateDtos;
import com.smlos.core.entity.ExamTemplate;
import com.smlos.core.mapper.ExamTemplateMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * 幂等初始化系统内置高校试卷模板（TASK-024 / REQ-012 / ADR-019）。
 * 使用确定性模板 ID（20001L ~ 20004L），重复启动不产生冗余记录。
 */
@Component
public class SystemExamTemplateSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SystemExamTemplateSeeder.class);

    private final ExamTemplateMapper templateMapper;
    private final ObjectMapper objectMapper;

    public SystemExamTemplateSeeder(ExamTemplateMapper templateMapper, ObjectMapper objectMapper) {
        this.templateMapper = templateMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            seedTemplates();
        } catch (Exception ex) {
            log.warn("SystemExamTemplateSeeder skipped or partially applied: {}", ex.getMessage());
        }
    }

    private void seedTemplates() {
        upsertSystemTemplate(
                20001L,
                "高校理工科期末闭卷标准卷（100分）",
                "理工科通用",
                "期末闭卷考试",
                "经典高校期末闭卷 5 大题配比（单选 + 填空 + 判断 + 简答 + 计算推导），覆盖概念辨析与公式推导。",
                120,
                100.0,
                10,
                new ExamTemplateDtos.HeaderConfigDto(
                        "",
                        "本科课程期末闭卷考试 · 满分 100 分 · 时长 120 分钟",
                        List.of("学院", "专业班级", "姓名", "学号"),
                        "请将所有答案工整书写在答题区域内；计算与推导题须写出关键步骤。"
                ),
                List.of(
                        new ExamTemplateDtos.TemplateSectionDto(1, "一、单项选择题", "SINGLE_CHOICE", "MEDIUM", 10, 2.0, 20.0,
                                "每题只有一个最符合题意的选项，侧重基础概念与定理条件辨析。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(2, "二、填空题", "FILL_BLANK", "EASY", 5, 2.0, 10.0,
                                "考查核心定义、公式系数与关键结论记忆。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(3, "三、判断题", "TRUE_FALSE", "EASY", 5, 2.0, 10.0,
                                "判断核心命题正误，识别常见易错陷阱。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(4, "四、简答题", "SHORT_ANSWER", "MEDIUM", 4, 7.5, 30.0,
                                "要点清晰、逻辑严谨，结合课程核心机制展开阐述。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(5, "五、计算与推导题", "CALCULATION", "HARD", 2, 15.0, 30.0,
                                "需展示完整推导或计算过程，标明关键公式与中间结果。", List.of())
                ),
                new ExamTemplateDtos.FormattingConfigDto(true, true, "HALF_ON_PARTIAL", "STANDARD_ACADEMIC")
        );

        upsertSystemTemplate(
                20002L,
                "计算机专业课机试 / 编程综合卷（100分）",
                "计算机科学",
                "机试编程卷",
                "面向数据结构、算法、操作系统与软件工程课程，包含客观基础 + 架构简答 + 2 道编程实现大题（AI 按评分点静态评审）。",
                120,
                100.0,
                20,
                new ExamTemplateDtos.HeaderConfigDto(
                        "",
                        "计算机专业综合与编程能力测评 · 满分 100 分 · 时长 120 分钟",
                        List.of("学院", "班级", "姓名", "学号"),
                        "编程题请使用清晰伪代码或主流语言（Python/Java/C++）规范作答，并注明时间与空间复杂度。"
                ),
                List.of(
                        new ExamTemplateDtos.TemplateSectionDto(1, "一、单项选择题", "SINGLE_CHOICE", "MEDIUM", 10, 2.0, 20.0,
                                "考查数据结构复杂度、协议机制与系统底层原理。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(2, "二、多项选择题", "MULTI_CHOICE", "MEDIUM", 5, 3.0, 15.0,
                                "综合辨析系统设计权衡与多条件约束。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(3, "三、核心原理简答题", "SHORT_ANSWER", "MEDIUM", 3, 5.0, 15.0,
                                "简明对比核心概念与典型应用场景。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(4, "四、算法与程序设计题", "PROGRAMMING", "HARD", 2, 25.0, 50.0,
                                "给出清晰算法思路、核心实现代码、边界条件处理与时空复杂度分析。", List.of())
                ),
                new ExamTemplateDtos.FormattingConfigDto(true, true, "HALF_ON_PARTIAL", "STANDARD_ACADEMIC")
        );

        upsertSystemTemplate(
                20003L,
                "考研专业课 408 风格模拟卷（150分）",
                "考研专业课",
                "考研模拟卷",
                "对标统考 150 分高强度结构：40 道高密度单选 + 综合应用 + 计算分析 + 算法编程，支持跨多课程知识库联合命题。",
                180,
                150.0,
                30,
                new ExamTemplateDtos.HeaderConfigDto(
                        "",
                        "硕士研究生入学考试专业课模拟卷 · 满分 150 分 · 时长 180 分钟",
                        List.of("报考专业", "姓名", "准考证号"),
                        "本卷题量较大，建议选择题控制在 60 分钟内完成，综合与编程大题注重步骤得分。"
                ),
                List.of(
                        new ExamTemplateDtos.TemplateSectionDto(1, "一、单项选择题", "SINGLE_CHOICE", "MEDIUM", 40, 2.0, 80.0,
                                "覆盖多学科高频考点与概念深度辨析。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(2, "二、综合应用分析题", "COMPREHENSIVE", "HARD", 2, 15.0, 30.0,
                                "结合真实系统场景考查综合建模与协议/体系结构分析。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(3, "三、计算与性能分析题", "CALCULATION", "HARD", 2, 10.0, 20.0,
                                "重点考查定量计算、调度/存储/网络拥塞量化分析。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(4, "四、算法设计与实现题", "PROGRAMMING", "HARD", 1, 20.0, 20.0,
                                "要求设计时间/空间尽量高效的算法并给出核心代码与复杂度证明。", List.of())
                ),
                new ExamTemplateDtos.FormattingConfigDto(true, true, "STRICT_ALL_ONLY", "COMPACT_PRINT")
        );

        upsertSystemTemplate(
                20004L,
                "章节随堂快测模板（50分）",
                "通用课程",
                "章节随堂测验",
                "轻量 12 题课堂/课后快速自测模板，25 分钟即可检验单章核心概念与易错点掌握情况。",
                25,
                50.0,
                40,
                new ExamTemplateDtos.HeaderConfigDto(
                        "",
                        "章节随堂自测卷 · 满分 50 分 · 建议时长 25 分钟",
                        List.of("班级", "姓名", "学号", "日期"),
                        "聚焦本章节重点与易错概念，完成后可一键查看错题诊断。"
                ),
                List.of(
                        new ExamTemplateDtos.TemplateSectionDto(1, "一、单项选择题", "SINGLE_CHOICE", "EASY", 5, 4.0, 20.0,
                                "检验本节核心概念与关键性质理解。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(2, "二、判断题", "TRUE_FALSE", "EASY", 5, 2.0, 10.0,
                                "排查章节常见误区。", List.of()),
                        new ExamTemplateDtos.TemplateSectionDto(3, "三、核心要点简答题", "SHORT_ANSWER", "MEDIUM", 2, 10.0, 20.0,
                                "用自己的语言归纳本节关键原理与应用场景。", List.of())
                ),
                new ExamTemplateDtos.FormattingConfigDto(true, true, "HALF_ON_PARTIAL", "STANDARD_ACADEMIC")
        );
    }

    private void upsertSystemTemplate(
            Long id,
            String name,
            String subjectTag,
            String examType,
            String description,
            int durationMinutes,
            double totalScore,
            int sortOrder,
            ExamTemplateDtos.HeaderConfigDto headerConfig,
            List<ExamTemplateDtos.TemplateSectionDto> sections,
            ExamTemplateDtos.FormattingConfigDto formatting
    ) {
        if (templateMapper.selectById(id) != null) {
            return;
        }
        ExamTemplate tpl = new ExamTemplate();
        tpl.setId(id);
        tpl.setScope("SYSTEM");
        tpl.setOwnerUserId(null);
        tpl.setName(name);
        tpl.setSubjectTag(subjectTag);
        tpl.setExamType(examType);
        tpl.setDescription(description);
        tpl.setDurationMinutes(durationMinutes);
        tpl.setTotalScore(BigDecimal.valueOf(totalScore));
        tpl.setHeaderConfigJson(toJson(headerConfig));
        tpl.setSectionsJson(toJson(sections));
        tpl.setFormattingJson(toJson(formatting));
        tpl.setUsageCount(0);
        tpl.setSortOrder(sortOrder);
        templateMapper.insert(tpl);
        log.info("Seeded system exam template id={} name={}", id, name);
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize system exam template JSON", ex);
        }
    }
}
