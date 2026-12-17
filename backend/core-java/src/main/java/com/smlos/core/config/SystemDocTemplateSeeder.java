package com.smlos.core.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.entity.KbDocTemplate;
import com.smlos.core.mapper.KbDocTemplateMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 幂等初始化系统内置学习场景文档模板（TASK-021 / REQ-009 / ADR-016）。
 * 使用确定性模板 ID，重复启动不产生冗余记录，且避免 SQL 中嵌套复杂 JSON 转义问题。
 */
@Component
public class SystemDocTemplateSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SystemDocTemplateSeeder.class);

    private final KbDocTemplateMapper templateMapper;
    private final ObjectMapper objectMapper;

    public SystemDocTemplateSeeder(KbDocTemplateMapper templateMapper, ObjectMapper objectMapper) {
        this.templateMapper = templateMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            seedRichTextTemplates();
            seedSpreadsheetTemplates();
            seedSlideDeckTemplates();
            seedMindmapTemplates();
            seedFlowchartTemplates();
        } catch (Exception ex) {
            log.warn("SystemDocTemplateSeeder skipped or partially applied: {}", ex.getMessage());
        }
    }

    private void seedRichTextTemplates() {
        upsertSystemTemplate(
                10001L, "RICH_TEXT", "笔记方法", "康奈尔学习笔记",
                "经典三区结构（线索提问栏 + 核心笔记区 + 底部复习总结），适合课堂听讲与考前主动回忆。",
                "notebook-pen", 10, null,
                """
                # 康奈尔学习笔记 · 【填写课程与章节主题】

                > [!NOTE]
                > **课程**：填写课程名称 ｜ **日期**：填写学习日期 ｜ **关联原件**：可从左侧预览窗划词摘录

                ## 一、核心线索与自测提问（Cue Column）
                - 本节试图解决的核心问题是什么？
                - 关键定理 / 公式成立的前提条件有哪些？
                - 与上一章概念最容易混淆的区别是什么？

                ## 二、详细笔记区（Notes Column）
                ### 1. 核心定义与直觉理解
                在此整理概念定义、结构图或公式推导：

                $$f(x) = \\sum_{n=0}^{\\infty} \\frac{f^{(n)}(x_0)}{n!}(x - x_0)^n$$

                ### 2. 关键要点拆解
                - **要点 1**：填写核心机制与关键步骤
                - **要点 2**：填写典型特例与边界条件

                ## 三、底部总结与一句话复述（Summary）
                > [!TIP]
                > 合上课件后，用 3 句话以自己的语言总结本页核心结论，检验是否真正掌握：
                > 1. ……
                > 2. ……
                """
        );

        upsertSystemTemplate(
                10002L, "RICH_TEXT", "期末备考", "课程章节期末复习提纲",
                "按「核心概念 → 必考公式 → 易错辨析 → 典型例题」四段结构整理章节考点，便于考前速览。",
                "book-open", 20, null,
                """
                # 第 X 章 期末复习提纲

                ## 1. 必背核心概念
                | 概念名称 | 核心定义 | 关键词 / 考点权重 |
                | :--- | :--- | :--- |
                | 概念 A | 用一句话概括本质特征 | ★★★ 高频选择/简答 |
                | 概念 B | 概括核心机制与适用范围 | ★★☆ 常考对比题 |

                ## 2. 必考公式与定理清单
                - **定理 1**：写出定理陈述与适用前提
                - **核心公式**：

                $$E = mc^2$$

                ## 3. 易错点与概念辨析
                > [!WARNING]
                > - **常见误区 1**：写出容易混淆的条件或符号正负号问题
                > - **避坑口诀**：写出快速检查思路

                ## 4. 典型例题与解题套路
                1. **题型特征**：识别题干信号词
                2. **标准步骤**：列已知 → 选公式 → 代数验算
                """
        );

        upsertSystemTemplate(
                10003L, "RICH_TEXT", "科研阅读", "学术论文精读笔记",
                "面向期刊/会议论文的结构化精读框架：研究动机、核心方法、实验结论与个人启发。",
                "file-search", 30, null,
                """
                # 论文精读：【填写论文标题】

                - **作者 / 会议期刊 / 年份**：
                - **一句话核心贡献**：

                ## 一、研究背景与痛点（Motivation）
                - 现有主流方法存在哪些瓶颈？
                - 本文试图突破的关键假设是什么？

                ## 二、核心方法与架构（Method）
                1. **问题建模**：输入、输出与优化目标函数
                2. **核心创新点**：
                   - 模块 1：
                   - 模块 2：

                ## 三、实验设计与关键结论（Experiments）
                - **数据集与基线对比**：
                - **消融实验（Ablation）证明了什么**：

                ## 四、局限性与个人启发（Takeaways）
                > [!TIP]
                > 可复用到自己课程设计 / 科研项目的思路：
                """
        );

        upsertSystemTemplate(
                10004L, "RICH_TEXT", "实验课程", "理工科实验报告",
                "标准高校实验报告骨架，涵盖实验目的、原理公式、步骤记录、数据分析与误差讨论。",
                "flask-conical", 40, null,
                """
                # 实验报告：【填写实验名称】

                **姓名 / 学号**：　　　　　　**实验日期**：　　　　　　**同组人**：

                ## 一、实验目的与要求
                1. 掌握……的基本原理与测量方法；
                2. 验证……定律/算法在给定条件下的表现。

                ## 二、实验原理与核心公式
                简述理论推导及计算公式：

                $$\\bar{x} = \\frac{1}{n}\\sum_{i=1}^{n} x_i$$

                ## 三、实验环境 / 仪器与步骤
                1. 环境 / 仪器清单：
                2. 关键操作步骤与参数配置：

                ## 四、实验数据与结果分析
                | 测量组次 | 输入参数 | 实测结果 | 理论值 | 相对误差 |
                | :--- | :--- | :--- | :--- | :--- |
                | 第 1 组 | | | | |
                | 第 2 组 | | | | |

                ## 五、误差分析与心得体会
                - 系统误差来源：
                - 改进建议与思考题回答：
                """
        );

        upsertSystemTemplate(
                10005L, "RICH_TEXT", "刷题复盘", "错题深度复盘单",
                "围绕典型错题剖析知识盲区、还原规范推导并总结举一反三的同类题型解法。",
                "alert-triangle", 50, null,
                """
                # 错题深度复盘单 · 【填写知识点标签】

                ## 1. 原题题干与来源
                > 粘贴题目内容或从错题本 / 原件预览中摘录。

                ## 2. 我的错误作答与错因归类
                - **错因类型**：`[ ] 概念模糊`　`[ ] 公式记错`　`[ ] 审题漏条件`　`[ ] 计算失误`
                - **卡壳点还原**：记录当时为什么选错/算错。

                ## 3. 规范正解与得分点拆解
                1. **第一步（审题建模）**：
                2. **第二步（核心推导）**：
                3. **第三步（结论验证）**：

                ## 4. 举一反三与防再错提醒
                > [!IMPORTANT]
                > 下次遇到「……」信号词时，第一时间检查「……」。
                """
        );
    }

    private void seedSpreadsheetTemplates() throws Exception {
        upsertSystemTemplate(
                10006L, "SPREADSHEET", "期末备考", "核心公式与定理速查表",
                "横向梳理公式名称、数学表达式、适用条件、易错点与教材页码，适合理工科考前集中背诵。",
                "sigma", 60,
                buildWorkbookJson("wb-formula", "公式速查表", "核心公式速查", List.of(
                        List.of("公式 / 定理名称", "表达式 / LaTeX", "适用条件与前提", "常见易错点", "教材页码 / 来源"),
                        List.of("泰勒展开（麦克劳林）", "e^x = 1 + x + x^2/2! + o(x^2)", "函数在 x=0 处 n 阶可导", "注意佩亚诺余项阶数与阶乘分母", "高数上 P142"),
                        List.of("贝叶斯定理", "P(A|B) = P(B|A)P(A) / P(B)", "P(B) > 0，事件完备划分", "分母需按全概率公式展开", "概率论 P24"),
                        List.of("香农极限公式", "C = W * log2(1 + S/N)", "高斯白噪声信道", "注意信噪比 dB 与比值 S/N 的换算", "计网 P45"),
                        List.of("", "", "", "", "")
                ), List.of(170, 220, 200, 210, 130)),
                """
                # 核心公式与定理速查表

                | 公式 / 定理名称 | 表达式 / LaTeX | 适用条件与前提 | 常见易错点 | 教材页码 / 来源 |
                | --- | --- | --- | --- | --- |
                | 泰勒展开（麦克劳林） | e^x = 1 + x + x^2/2! + o(x^2) | 函数在 x=0 处 n 阶可导 | 注意佩亚诺余项阶数与阶乘分母 | 高数上 P142 |
                | 贝叶斯定理 | P(A|B) = P(B|A)P(A) / P(B) | P(B) > 0，事件完备划分 | 分母需按全概率公式展开 | 概率论 P24 |
                | 香农极限公式 | C = W * log2(1 + S/N) | 高斯白噪声信道 | 注意信噪比 dB 与比值 S/N 的换算 | 计网 P45 |
                """
        );

        upsertSystemTemplate(
                10007L, "SPREADSHEET", "知识梳理", "概念异同对比矩阵",
                "多维度横向对比易混概念、算法复杂度或协议机制，一眼看清差异与适用场景。",
                "columns-3", 70,
                buildWorkbookJson("wb-compare", "概念对比矩阵", "概念对比矩阵", List.of(
                        List.of("对比维度", "对象 A（如：TCP）", "对象 B（如：UDP）", "对象 C（可选扩展）", "记忆关键词"),
                        List.of("核心定位", "面向连接的可靠字节流", "无连接尽力而为数据报", "", "可靠 vs 轻量"),
                        List.of("开销与延迟", "首部 20B+，三次握手开销", "首部仅 8B，零握手低延迟", "", "首部长度常考"),
                        List.of("拥塞/流量控制", "滑动窗口 + 慢开始/拥塞避免", "无内置拥塞控制", "", "确认机制"),
                        List.of("典型应用场景", "HTTP / FTP / 邮件传输", "DNS / 音视频直播 / QUIC", "", "实时性需求")
                ), List.of(140, 210, 210, 170, 140)),
                """
                # 概念异同对比矩阵

                | 对比维度 | 对象 A（如：TCP） | 对象 B（如：UDP） | 对象 C（可选扩展） | 记忆关键词 |
                | --- | --- | --- | --- | --- |
                | 核心定位 | 面向连接的可靠字节流 | 无连接尽力而为数据报 | | 可靠 vs 轻量 |
                | 开销与延迟 | 首部 20B+，三次握手开销 | 首部仅 8B，零握手低延迟 | | 首部长度常考 |
                | 拥塞/流量控制 | 滑动窗口 + 慢开始/拥塞避免 | 无内置拥塞控制 | | 确认机制 |
                | 典型应用场景 | HTTP / FTP / 邮件传输 | DNS / 音视频直播 / QUIC | | 实时性需求 |
                """
        );

        upsertSystemTemplate(
                10008L, "SPREADSHEET", "实验课程", "实验数据记录与统计表",
                "内置 AVERAGE / MAX / MIN 与绝对偏差自动计算公式，录入原始观测值即实时更新统计结果。",
                "calculator", 80,
                buildExperimentWorkbookJson(),
                """
                # 实验数据记录与统计表

                | 组次 | 实测值 X | 理论参考值 X0 | 绝对偏差 | 备注 |
                | --- | --- | --- | --- | --- |
                | 第 1 次 | 9.78 | 9.80 | =ABS(B2-C2) | 常规环境 |
                | 第 2 次 | 9.82 | 9.80 | =ABS(B3-C3) | 常规环境 |
                | 第 3 次 | 9.79 | 9.80 | =ABS(B4-C4) | 常规环境 |
                | 第 4 次 | 9.83 | 9.80 | =ABS(B5-C5) | 常规环境 |
                | 第 5 次 | 9.81 | 9.80 | =ABS(B6-C6) | 常规环境 |
                | 平均值 | =AVERAGE(B2:B6) | =AVERAGE(C2:C6) | =AVERAGE(D2:D6) | 自动统计 |
                """
        );

        upsertSystemTemplate(
                10009L, "SPREADSHEET", "复习规划", "艾宾浩斯复习打卡追踪表",
                "按第 1、2、4、7、15 天遗忘曲线节点追踪每章知识点掌握进度，自动统计已完成次数。",
                "calendar-check", 90,
                buildWorkbookJson("wb-ebbinghaus", "艾宾浩斯打卡表", "复习打卡追踪", List.of(
                        List.of("知识点 / 章节", "重要度", "第1天", "第2天", "第4天", "第7天", "第15天", "掌握状态"),
                        List.of("第 1 章 绪论与复杂度分析", "★★★", "✓", "✓", "✓", "", "", "巩固中"),
                        List.of("第 2 章 线性表与栈队列", "★★★", "✓", "✓", "", "", "", "学习中"),
                        List.of("第 3 章 树与二叉树遍历", "★★★", "✓", "", "", "", "", "待复习"),
                        List.of("第 4 章 图的最短路径算法", "★★☆", "", "", "", "", "", "未开始")
                ), List.of(220, 80, 72, 72, 72, 72, 78, 100)),
                """
                # 艾宾浩斯复习打卡追踪表

                | 知识点 / 章节 | 重要度 | 第1天 | 第2天 | 第4天 | 第7天 | 第15天 | 掌握状态 |
                | --- | --- | --- | --- | --- | --- | --- | --- |
                | 第 1 章 绪论与复杂度分析 | ★★★ | ✓ | ✓ | ✓ | | | 巩固中 |
                | 第 2 章 线性表与栈队列 | ★★★ | ✓ | ✓ | | | | 学习中 |
                | 第 3 章 树与二叉树遍历 | ★★★ | ✓ | | | | | 待复习 |
                | 第 4 章 图的最短路径算法 | ★★☆ | | | | | | 未开始 |
                """
        );
    }

    private void upsertSystemTemplate(
            Long id,
            String docFormat,
            String category,
            String name,
            String description,
            String coverIcon,
            int sortOrder,
            String contentJson,
            String contentMarkdown
    ) {
        if (templateMapper.selectById(id) != null) {
            return;
        }
        KbDocTemplate tpl = new KbDocTemplate();
        tpl.setId(id);
        tpl.setScope("SYSTEM");
        tpl.setOwnerUserId(null);
        tpl.setDocFormat(docFormat);
        tpl.setCategory(category);
        tpl.setName(name);
        tpl.setDescription(description);
        tpl.setCoverIcon(coverIcon);
        tpl.setContentJson(contentJson);
        tpl.setContentMarkdown(contentMarkdown);
        tpl.setSortOrder(sortOrder);
        templateMapper.insert(tpl);
        log.info("Seeded system doc template id={} format={} name={}", id, docFormat, name);
    }

    private String buildWorkbookJson(
            String wbId,
            String wbName,
            String sheetName,
            List<List<String>> rows,
            List<Integer> colWidths
    ) throws Exception {
        Map<String, Object> cellData = new LinkedHashMap<>();
        for (int r = 0; r < rows.size(); r++) {
            Map<String, Object> rowMap = new LinkedHashMap<>();
            List<String> cols = rows.get(r);
            for (int c = 0; c < cols.size(); c++) {
                String val = cols.get(c);
                if (val == null || val.isEmpty()) continue;
                Map<String, Object> cell = new LinkedHashMap<>();
                if (val.startsWith("=")) {
                    cell.put("f", val);
                } else {
                    cell.put("v", val);
                }
                if (r == 0) {
                    cell.put("s", "hdr");
                }
                rowMap.put(String.valueOf(c), cell);
            }
            if (!rowMap.isEmpty()) {
                cellData.put(String.valueOf(r), rowMap);
            }
        }
        return serializeWorkbook(wbId, wbName, sheetName, cellData, colWidths);
    }

    private String buildExperimentWorkbookJson() throws Exception {
        Map<String, Object> cellData = new LinkedHashMap<>();
        String[] headers = {"组次", "实测值 X", "理论参考值 X0", "绝对偏差 |X-X0|", "备注"};
        Map<String, Object> hdrRow = new LinkedHashMap<>();
        for (int c = 0; c < headers.length; c++) {
            hdrRow.put(String.valueOf(c), Map.of("v", headers[c], "s", "hdr"));
        }
        cellData.put("0", hdrRow);

        double[] measured = {9.78, 9.82, 9.79, 9.83, 9.81};
        for (int i = 0; i < measured.length; i++) {
            int r = i + 1;
            int excelRow = r + 1;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("0", Map.of("v", "第 " + r + " 次"));
            row.put("1", Map.of("v", measured[i], "t", 2));
            row.put("2", Map.of("v", 9.80, "t", 2));
            row.put("3", Map.of("f", "=ABS(B" + excelRow + "-C" + excelRow + ")"));
            row.put("4", Map.of("v", "常规环境"));
            cellData.put(String.valueOf(r), row);
        }

        Map<String, Object> avgRow = new LinkedHashMap<>();
        avgRow.put("0", Map.of("v", "平均值 (AVERAGE)", "s", "summary"));
        avgRow.put("1", Map.of("f", "=AVERAGE(B2:B6)", "s", "summary"));
        avgRow.put("2", Map.of("f", "=AVERAGE(C2:C6)", "s", "summary"));
        avgRow.put("3", Map.of("f", "=AVERAGE(D2:D6)", "s", "summary"));
        avgRow.put("4", Map.of("v", "自动公式计算", "s", "summary"));
        cellData.put("6", avgRow);

        Map<String, Object> maxRow = new LinkedHashMap<>();
        maxRow.put("0", Map.of("v", "最大值 (MAX)", "s", "summary"));
        maxRow.put("1", Map.of("f", "=MAX(B2:B6)", "s", "summary"));
        maxRow.put("2", Map.of("f", "=MAX(C2:C6)", "s", "summary"));
        maxRow.put("3", Map.of("f", "=MAX(D2:D6)", "s", "summary"));
        maxRow.put("4", Map.of("v", "极值监测", "s", "summary"));
        cellData.put("7", maxRow);

        return serializeWorkbook("wb-experiment", "实验数据记录与统计表", "实验数据", cellData, List.of(150, 120, 130, 145, 160));
    }

    private String serializeWorkbook(
            String wbId,
            String wbName,
            String sheetName,
            Map<String, Object> cellData,
            List<Integer> colWidths
    ) throws Exception {
        Map<String, Object> columnData = new LinkedHashMap<>();
        for (int c = 0; c < colWidths.size(); c++) {
            columnData.put(String.valueOf(c), Map.of("w", colWidths.get(c)));
        }
        Map<String, Object> sheet = new LinkedHashMap<>();
        sheet.put("id", "sheet-01");
        sheet.put("name", sheetName);
        sheet.put("rowCount", 40);
        sheet.put("columnCount", Math.max(12, colWidths.size() + 4));
        sheet.put("defaultColumnWidth", 120);
        sheet.put("defaultRowHeight", 28);
        sheet.put("cellData", cellData);
        sheet.put("columnData", columnData);
        sheet.put("freeze", Map.of("xSplit", 0, "ySplit", 1, "startRow", 1, "startColumn", 0));

        Map<String, Object> styles = new LinkedHashMap<>();
        styles.put("hdr", Map.of(
                "bl", 1,
                "bg", Map.of("rgb", "#eef2ff"),
                "cl", Map.of("rgb", "#312e81")
        ));
        styles.put("summary", Map.of(
                "bl", 1,
                "bg", Map.of("rgb", "#ecfdf5"),
                "cl", Map.of("rgb", "#065f46")
        ));

        Map<String, Object> workbook = new LinkedHashMap<>();
        workbook.put("id", wbId);
        workbook.put("name", wbName);
        workbook.put("appVersion", "0.5.0");
        workbook.put("locale", "zhCN");
        workbook.put("styles", styles);
        workbook.put("sheetOrder", List.of("sheet-01"));
        workbook.put("sheets", Map.of("sheet-01", sheet));
        return objectMapper.writeValueAsString(workbook);
    }

    public static String createBlankWorkbookJson(ObjectMapper mapper, String title) {
        Map<String, Object> sheet = new LinkedHashMap<>();
        sheet.put("id", "sheet-01");
        sheet.put("name", "Sheet1");
        sheet.put("rowCount", 40);
        sheet.put("columnCount", 14);
        sheet.put("defaultColumnWidth", 120);
        sheet.put("defaultRowHeight", 28);
        sheet.put("cellData", Map.of());

        Map<String, Object> workbook = new LinkedHashMap<>();
        workbook.put("id", "wb-blank");
        workbook.put("name", title != null && !title.isBlank() ? title : "未命名数据表");
        workbook.put("appVersion", "0.5.0");
        workbook.put("locale", "zhCN");
        workbook.put("styles", Map.of());
        workbook.put("sheetOrder", List.of("sheet-01"));
        workbook.put("sheets", Map.of("sheet-01", sheet));
        try {
            return mapper.writeValueAsString(workbook);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private void seedSlideDeckTemplates() throws Exception {
        upsertSystemTemplate(
                10010L, "SLIDE_DECK", "课程汇报", "课程汇报 / 专题答辩 PPT",
                "标准 6 页 16:9 答辩卡片骨架：封面、研究背景、核心方案、双栏优劣对比、关键公式与总结 Q&A，支持一键导出真 .pptx。",
                "presentation", 100,
                buildSlideDeckJson("academic_handout", List.of(
                        slideCard("s-1", "cover", "课程专题汇报：【填写项目/课程标题】", "汇报人：姓名 ｜ 课程名称 ｜ 日期",
                                List.of("核心主题一句话概括", "汇报结构：背景 → 方案 → 实验 → 总结"), "", "", "", List.of(), "", List.of(), "开场问好并简述本汇报的核心目标。"),
                        slideCard("s-2", "bullets", "一、研究背景与核心痛点", "为什么要做这个课题？",
                                List.of("现有方法面临的效率或精度瓶颈", "真实课程/工程场景中的关键约束条件", "本课题预期达成的核心指标与创新点"), "", "", "", List.of(), "", List.of(), "用 1 分钟讲清问题定义，引出后续方法。"),
                        slideCard("s-3", "two_column", "二、方案对比与架构选型", "传统方法 vs 改进方案核心差异",
                                List.of(), "", "",
                                "传统基线方案", List.of("依赖人工规则，泛化能力受限", "复杂度较高，难以适应多变场景", "缺少可解释的中间指标"),
                                "本方案核心设计", List.of("端到端模块化架构，职责清晰", "引入关键优化，吞吐与精度双提升", "保留可追踪日志与可视化验证"),
                                "重点突出右侧相比左侧的实质改进。"),
                        slideCard("s-4", "formula", "三、核心原理与数学建模", "目标函数与收敛条件推导",
                                List.of("输入特征向量经变换后最小化正则化损失", "通过梯度迭代在有限步内逼近最优解"),
                                "\\mathcal{L}(\\theta) = \\frac{1}{N}\\sum_{i=1}^{N} \\ell(f_\\theta(x_i), y_i) + \\lambda \\|\\theta\\|_2^2",
                                "", "", List.of(), "", List.of(), "口头解释正则项 lambda 的物理意义。"),
                        slideCard("s-5", "summary", "四、实验结论与后续展望", "关键发现与 Q&A 环节",
                                List.of("核心结论 1：实测指标达到预期目标，边界表现稳定", "核心结论 2：消融实验验证关键模块带来显著增益", "下一步计划：补充更大规模数据与工程化落地", "感谢聆听，欢迎老师与同学提问交流！"),
                                "", "", "", List.of(), "", List.of(), "总结收尾，准备回答现场提问。")
                )),
                "# 课程汇报 / 专题答辩 PPT\n\n## 一、研究背景与核心痛点\n- 现有方法瓶颈与核心指标\n\n## 二、方案对比与架构选型\n- 传统基线方案 vs 本方案核心设计\n\n## 三、核心原理与数学建模\n- 目标函数与正则化损失推导\n\n## 四、实验结论与后续展望\n- 核心结论与 Q&A"
        );

        upsertSystemTemplate(
                10011L, "SLIDE_DECK", "期末备考", "章节知识复习卡片课件",
                "按「章节导览 → 核心概念 → 必考公式 → 易错辨析 → 考前速记」编排的复习卡片，适合小组讲题与考前轮播。",
                "presentation", 110,
                buildSlideDeckJson("fresh_study", List.of(
                        slideCard("s-1", "cover", "第 X 章 核心考点复习课件", "期末冲刺讲义 ｜ 知识精讲与题型归纳",
                                List.of("涵盖本章全部高频选择、简答与计算大题", "建议配合错题本进行二次抽检"), "", "", "", List.of(), "", List.of(), "快速过一遍章节在整门课程中的占比。"),
                        slideCard("s-2", "bullets", "必背核心概念清单", "概念定义与适用边界一页掌握",
                                List.of("核心概念 A：本质特征 + 判别条件", "核心概念 B：与概念 A 的因果/包含关系", "核心概念 C：常见应用场景与反例"), "", "", "", List.of(), "", List.of(), "重点提醒容易在判断题中偷换概念的字眼。"),
                        slideCard("s-3", "formula", "高频计算公式与推导套路", "熟记符号含义、量纲与成立前提",
                                List.of("步骤 1：列出题目已知量并统一单位", "步骤 2：检验定理前提条件是否满足", "步骤 3：代入公式求解并用极限情况验算"),
                                "P(A \\mid B) = \\frac{P(B \\mid A)\\,P(A)}{P(B)}",
                                "", "", List.of(), "", List.of(), "演示一个典型计算题的代入顺序。"),
                        slideCard("s-4", "two_column", "高频易错点正误对比", "考场避坑指南",
                                List.of(), "", "",
                                "常见错误理解", List.of("忽略前提条件直接套用结论", "混淆必要条件与充分条件", "边界值/空集情况漏讨论"),
                                "正确审题思路", List.of("先核对定义域与假设条件", "画图或举特例快速验证方向", "写出完整条件分支并复查单位"),
                                "结合平时作业错题逐条强调。")
                )),
                "# 章节知识复习卡片课件\n\n## 必背核心概念清单\n- 核心概念与适用边界\n\n## 高频计算公式与推导套路\n- 条件概率与三步解题法\n\n## 高频易错点正误对比\n- 常见错误理解 vs 正确审题思路"
        );

        upsertSystemTemplate(
                10012L, "SLIDE_DECK", "科研阅读", "文献阅读组会分享（Paper Reading）",
                "面向学术组会与研究生研讨课的 5 页论文精读卡片：论文定位、动机、方法架构、实验结果与个人评述。",
                "presentation", 120,
                buildSlideDeckJson("modern_tech", List.of(
                        slideCard("s-1", "cover", "Paper Reading：【填写论文题目】", "Authors · Venue / Year · 分享人",
                                List.of("一句话概括本文核心贡献", "开源代码与复现状态"), "", "", "", List.of(), "", List.of(), "先抛出论文解决的最核心问题。"),
                        slideCard("s-2", "bullets", "Motivation：研究动机与前人局限", "为什么现有 SOTA 还不够好？",
                                List.of("痛点 1：前人方法在特定场景下失效的原因", "痛点 2：计算开销或数据依赖瓶颈", "核心洞察（Key Insight）：作者发现的新规律"), "", "", "", List.of(), "", List.of(), "用直观例子说明痛点。"),
                        slideCard("s-3", "bullets", "Method：核心方法与关键模块", "端到端流水线拆解",
                                List.of("输入表征与预处理策略", "核心模块设计与训练目标", "推理阶段加速或稳定性技巧"), "", "", "", List.of(), "", List.of(), "结合论文 Figure 2 讲解数据流向。"),
                        slideCard("s-4", "summary", "Experiments & Takeaways", "主实验、消融实验与批判性思考",
                                List.of("主实验结论：相比最强基线提升幅度", "消融实验：哪一个组件贡献最大", "局限性与可改进方向（对我们课题的启发）"), "", "", "", List.of(), "", List.of(), "引导组会讨论后续复现或改进思路。")
                )),
                "# 文献阅读组会分享（Paper Reading）\n\n## Motivation\n- 研究动机与前人局限\n\n## Method\n- 核心方法与关键模块\n\n## Experiments & Takeaways\n- 实验结论与批判性思考"
        );
    }

    private void seedMindmapTemplates() throws Exception {
        upsertSystemTemplate(
                10013L, "MINDMAP", "知识梳理", "课程知识体系思维导图",
                "经典中心发散型课程总览导图：按「基础概念 → 核心原理 → 经典算法/公式 → 综合应用」四条主干梳理全课脉络。",
                "git-branch", 130,
                buildMindmapJson("logicalStructure", mindNode("课程知识体系总览", List.of(
                        mindNode("一、基础概念与定义", List.of(
                                mindNode("核心术语与符号约定", List.of()),
                                mindNode("基本假设与适用边界", List.of()),
                                mindNode("与前置课程的关联", List.of())
                        )),
                        mindNode("二、核心原理与机制", List.of(
                                mindNode("关键定理 / 核心架构", List.of()),
                                mindNode("运行流程与状态演化", List.of()),
                                mindNode("核心公式推导主线", List.of())
                        )),
                        mindNode("三、典型方法与对比", List.of(
                                mindNode("经典方案 A（优点 / 局限）", List.of()),
                                mindNode("改进方案 B（适用场景）", List.of())
                        )),
                        mindNode("四、高频考点与实战", List.of(
                                mindNode("易混淆概念辨析", List.of()),
                                mindNode("历年真题常见设问角度", List.of())
                        ))
                ))),
                "# 课程知识体系总览\n\n- 一、基础概念与定义\n  - 核心术语与符号约定\n  - 基本假设与适用边界\n  - 与前置课程的关联\n- 二、核心原理与机制\n  - 关键定理 / 核心架构\n  - 运行流程与状态演化\n  - 核心公式推导主线\n- 三、典型方法与对比\n  - 经典方案 A（优点 / 局限）\n  - 改进方案 B（适用场景）\n- 四、高频考点与实战\n  - 易混淆概念辨析\n  - 历年真题常见设问角度"
        );

        upsertSystemTemplate(
                10014L, "MINDMAP", "笔记方法", "费曼复述与问题拆解导图",
                "围绕单一晦涩概念展开费曼学习法四维拆解：一句话通俗定义、底层机制、生活类比与常见误区反例。",
                "git-branch", 140,
                buildMindmapJson("mindMap", mindNode("核心概念：【填写概念名称】", List.of(
                        mindNode("1. 一句话大白话定义", List.of(
                                mindNode("它到底解决了什么痛点？", List.of()),
                                mindNode("输入是什么，输出是什么？", List.of())
                        )),
                        mindNode("2. 底层运作机制", List.of(
                                mindNode("最关键的 3 个步骤", List.of()),
                                mindNode("为什么这样设计有效？", List.of())
                        )),
                        mindNode("3. 直观生活类比", List.of(
                                mindNode("类比对象与对应关系", List.of()),
                                mindNode("类比失效的边界在哪？", List.of())
                        )),
                        mindNode("4. 常见误区与反例", List.of(
                                mindNode("初学者最容易踩的坑", List.of()),
                                mindNode("如果不满足前提会怎样？", List.of())
                        ))
                ))),
                "# 核心概念：费曼复述与问题拆解\n\n- 1. 一句话大白话定义\n  - 它到底解决了什么痛点？\n  - 输入是什么，输出是什么？\n- 2. 底层运作机制\n  - 最关键的 3 个步骤\n- 3. 直观生活类比\n  - 类比对象与对应关系\n- 4. 常见误区与反例\n  - 初学者最容易踩的坑"
        );

        upsertSystemTemplate(
                10015L, "MINDMAP", "期末备考", "期末冲刺考点与题型映射图",
                "以题型和得分权重为导向组织冲刺导图，快速串联选择题、计算推导题、综合应用题与考场检查清单。",
                "git-branch", 150,
                buildMindmapJson("organizationStructure", mindNode("期末冲刺复习作战图", List.of(
                        mindNode("客观题高频概念（选择/判断）", List.of(
                                mindNode("概念边界与关键词", List.of()),
                                mindNode("典型反例速记", List.of())
                        )),
                        mindNode("计算与证明大题", List.of(
                                mindNode("必背公式与推导链", List.of()),
                                mindNode("标准步骤得分点", List.of())
                        )),
                        mindNode("综合应用与设计题", List.of(
                                mindNode("多章节联动模型", List.of()),
                                mindNode("案例分析答题模板", List.of())
                        )),
                        mindNode("考前 10 分钟检查清单", List.of(
                                mindNode("量纲单位 / 正负号", List.of()),
                                mindNode("边界条件 / 空值讨论", List.of())
                        ))
                ))),
                "# 期末冲刺复习作战图\n\n- 客观题高频概念（选择/判断）\n- 计算与证明大题\n- 综合应用与设计题\n- 考前 10 分钟检查清单"
        );
    }

    private void seedFlowchartTemplates() throws Exception {
        upsertSystemTemplate(
                10016L, "FLOWCHART", "算法与逻辑", "算法执行流程图",
                "标准算法控制流拓扑：输入初始化、循环/条件分支判定、状态更新与终止输出，支持自由拖拽节点与连线。",
                "workflow", 160,
                buildFlowchartJson(
                        List.of(
                                flowNode("n-start", "start", "开始 / 读取输入", "输入数据规模 n 与目标参数", 260, 40, "indigo"),
                                flowNode("n-init", "process", "初始化状态与边界", "设置指针、累积变量或 DP 初值", 260, 150, "sky"),
                                flowNode("n-cond", "decision", "是否满足终止条件？", "检查循环边界或收敛阈值", 260, 270, "amber"),
                                flowNode("n-step", "process", "执行核心迭代转移", "更新当前状态并推进下一轮", 60, 395, "emerald"),
                                flowNode("n-end", "end", "返回最终结果", "输出最优解并释放资源", 460, 395, "rose")
                        ),
                        List.of(
                                flowEdge("e-1", "n-start", "n-init", ""),
                                flowEdge("e-2", "n-init", "n-cond", ""),
                                flowEdge("e-3", "n-cond", "n-step", "否 · 继续迭代"),
                                flowEdge("e-4", "n-step", "n-init", "回到判定"),
                                flowEdge("e-5", "n-cond", "n-end", "是 · 结束")
                        )
                ),
                "# 算法执行流程图\n\n## 节点清单\n- 开始 / 读取输入：输入数据规模 n 与目标参数\n- 初始化状态与边界：设置指针、累积变量或 DP 初值\n- 是否满足终止条件？：检查循环边界或收敛阈值\n- 执行核心迭代转移：更新当前状态并推进下一轮\n- 返回最终结果：输出最优解并释放资源\n\n## 流向关系\n- 开始 / 读取输入 -> 初始化状态与边界\n- 初始化状态与边界 -> 是否满足终止条件？\n- 是否满足终止条件？ --[否 · 继续迭代]--> 执行核心迭代转移\n- 是否满足终止条件？ --[是 · 结束]--> 返回最终结果"
        );

        upsertSystemTemplate(
                10017L, "FLOWCHART", "系统架构", "系统架构 / 网络分层拓扑图",
                "自上而下的经典分层系统拓扑：接入端、网关鉴权、业务服务层、数据持久与缓存层，适合计算机网络与软件工程课设。",
                "workflow", 170,
                buildFlowchartJson(
                        List.of(
                                flowNode("n-client", "start", "客户端 / 浏览器", "Vue 3 SPA / 移动端请求发起", 260, 35, "indigo"),
                                flowNode("n-gw", "process", "反向代理与鉴权网关", "HTTPS 卸载、路由分发、JWT 校验", 260, 145, "sky"),
                                flowNode("n-core", "process", "主业务服务层", "权限控制、事务编排、状态机", 110, 265, "emerald"),
                                flowNode("n-ai", "process", "异步智能计算层", "文档解析、向量检索、LLM 推理", 410, 265, "violet"),
                                flowNode("n-db", "data", "关系库 + 缓存 + 对象存储", "MySQL / Valkey / MinIO / Qdrant", 260, 390, "amber")
                        ),
                        List.of(
                                flowEdge("e-1", "n-client", "n-gw", "REST / SSE"),
                                flowEdge("e-2", "n-gw", "n-core", "业务请求"),
                                flowEdge("e-3", "n-core", "n-ai", "内部异步任务"),
                                flowEdge("e-4", "n-core", "n-db", "读写持久化"),
                                flowEdge("e-5", "n-ai", "n-db", "向量与对象读取")
                        )
                ),
                "# 系统架构 / 网络分层拓扑图\n\n- 客户端 / 浏览器 -> 反向代理与鉴权网关（REST / SSE）\n- 反向代理与鉴权网关 -> 主业务服务层（业务请求）\n- 主业务服务层 -> 异步智能计算层（内部异步任务）\n- 主业务服务层 -> 关系库 + 缓存 + 对象存储（读写持久化）"
        );

        upsertSystemTemplate(
                10018L, "FLOWCHART", "期末备考", "理工科解题思路决策树",
                "针对高数、物理、线代等高频大题的审题决策流程图：提取已知条件 → 判定题型分支 → 套用对应公式 → 量纲与边界验算。",
                "workflow", 180,
                buildFlowchartJson(
                        List.of(
                                flowNode("n-read", "start", "1. 审题提取已知量", "标出已知条件、未知目标与隐含假设", 260, 35, "indigo"),
                                flowNode("n-type", "decision", "2. 判定题目特征分支", "检查是否满足对称性 / 线性 / 守恒条件", 260, 150, "amber"),
                                flowNode("n-m1", "process", "分支 A：直接定理法", "应用守恒定律或标准闭式公式", 70, 275, "sky"),
                                flowNode("n-m2", "process", "分支 B：等价化归法", "换元 / 分部 / 拆解子问题求解", 450, 275, "violet"),
                                flowNode("n-check", "end", "3. 边界与量纲验算", "代入特例核对符号、单位与合理性", 260, 395, "emerald")
                        ),
                        List.of(
                                flowEdge("e-1", "n-read", "n-type", ""),
                                flowEdge("e-2", "n-type", "n-m1", "满足直接条件"),
                                flowEdge("e-3", "n-type", "n-m2", "需先化简变形"),
                                flowEdge("e-4", "n-m1", "n-check", ""),
                                flowEdge("e-5", "n-m2", "n-check", "")
                        )
                ),
                "# 理工科解题思路决策树\n\n- 1. 审题提取已知量 -> 2. 判定题目特征分支\n- 分支 A：直接定理法（满足直接条件）\n- 分支 B：等价化归法（需先化简变形）\n- 3. 边界与量纲验算"
        );
    }

    private static Map<String, Object> slideCard(
            String id,
            String layout,
            String title,
            String subtitle,
            List<String> bullets,
            String formula,
            String imageUrl,
            String leftTitle,
            List<String> leftBullets,
            String rightTitle,
            List<String> rightBullets,
            String speakerNotes
    ) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("id", id);
        card.put("layout", layout);
        card.put("title", title);
        card.put("subtitle", subtitle);
        card.put("bullets", bullets);
        card.put("formula", formula);
        card.put("imageUrl", imageUrl);
        card.put("leftTitle", leftTitle);
        card.put("leftBullets", leftBullets);
        card.put("rightTitle", rightTitle);
        card.put("rightBullets", rightBullets);
        card.put("speakerNotes", speakerNotes);
        return card;
    }

    private String buildSlideDeckJson(String theme, List<Map<String, Object>> slides) throws Exception {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("theme", theme);
        doc.put("aspectRatio", "16:9");
        doc.put("slides", slides);
        return objectMapper.writeValueAsString(doc);
    }

    private static Map<String, Object> mindNode(String text, List<Map<String, Object>> children) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("data", Map.of("text", text));
        node.put("children", children);
        return node;
    }

    private String buildMindmapJson(String layout, Map<String, Object> root) throws Exception {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("layout", layout);
        doc.put("theme", "default");
        doc.put("root", root);
        return objectMapper.writeValueAsString(doc);
    }

    private static Map<String, Object> flowNode(
            String id,
            String kind,
            String label,
            String desc,
            int x,
            int y,
            String color
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("label", label);
        data.put("description", desc);
        data.put("kind", kind);
        data.put("color", color);
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("type", "smlos");
        node.put("position", Map.of("x", x, "y", y));
        node.put("data", data);
        return node;
    }

    private static Map<String, Object> flowEdge(String id, String source, String target, String label) {
        Map<String, Object> edge = new LinkedHashMap<>();
        edge.put("id", id);
        edge.put("source", source);
        edge.put("target", target);
        edge.put("label", label);
        edge.put("animated", false);
        return edge;
    }

    private String buildFlowchartJson(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) throws Exception {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("nodes", nodes);
        doc.put("edges", edges);
        doc.put("viewport", Map.of("x", 0, "y", 0, "zoom", 1));
        return objectMapper.writeValueAsString(doc);
    }

    public static String createBlankSlideDeckJson(ObjectMapper mapper, String title) {
        String safeTitle = title != null && !title.isBlank() ? title : "未命名演示文稿";
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("theme", "academic_handout");
        doc.put("aspectRatio", "16:9");
        doc.put("slides", List.of(
                slideCard("s-1", "cover", safeTitle, "课程汇报 · 点击编辑副标题与要点",
                        List.of("要点 1：核心主题概览", "要点 2：关键结论与亮点"), "", "", "", List.of(), "", List.of(), ""),
                slideCard("s-2", "bullets", "核心内容展开", "补充本页小标题",
                        List.of("第一条核心要点", "第二条核心要点", "第三条核心要点"), "", "", "", List.of(), "", List.of(), "")
        ));
        try {
            return mapper.writeValueAsString(doc);
        } catch (Exception ex) {
            return "{}";
        }
    }

    public static String createBlankMindmapJson(ObjectMapper mapper, String title) {
        String safeTitle = title != null && !title.isBlank() ? title : "中心主题";
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("layout", "logicalStructure");
        doc.put("theme", "default");
        doc.put("root", mindNode(safeTitle, List.of(
                mindNode("分支主题 1", List.of(mindNode("子节点 1.1", List.of()))),
                mindNode("分支主题 2", List.of(mindNode("子节点 2.1", List.of()))),
                mindNode("分支主题 3", List.of())
        )));
        try {
            return mapper.writeValueAsString(doc);
        } catch (Exception ex) {
            return "{}";
        }
    }

    public static String createBlankFlowchartJson(ObjectMapper mapper, String title) {
        String safeTitle = title != null && !title.isBlank() ? title : "开始节点";
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("nodes", List.of(
                flowNode("n-1", "start", safeTitle, "点击右侧面板编辑节点名称与类型", 240, 60, "indigo"),
                flowNode("n-2", "process", "核心处理步骤", "拖拽手柄即可连接新节点", 240, 200, "sky"),
                flowNode("n-3", "end", "输出结果", "完成流程闭环", 240, 340, "emerald")
        ));
        doc.put("edges", List.of(
                flowEdge("e-1", "n-1", "n-2", "下一步"),
                flowEdge("e-2", "n-2", "n-3", "完成")
        ));
        doc.put("viewport", Map.of("x", 0, "y", 0, "zoom", 1));
        try {
            return mapper.writeValueAsString(doc);
        } catch (Exception ex) {
            return "{}";
        }
    }
}
