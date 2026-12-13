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
}
