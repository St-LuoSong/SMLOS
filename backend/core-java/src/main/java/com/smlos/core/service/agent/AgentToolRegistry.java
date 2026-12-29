package com.smlos.core.service.agent;

import com.smlos.core.dto.AgentDtos;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * SMLOS Agent 工具注册表、权限分级策略与人话审批提案生成器（TASK-028 / ADR-021）。
 * - Tier 1 (TIER1_READ): 只读业务检索工具，经 Java RBAC 校验后自动执行
 * - Tier 2 (TIER2_WRITE): 写入或高消耗工具，强制挂起 WAITING_APPROVAL 经用户 3 档授权
 * - Tier 3 (FORBIDDEN): 涉及考前答案泄露、原件改删、Shell 执行等高危操作，代码层硬拦截永不注册
 */
@Component
public class AgentToolRegistry {

    public static final String TIER1_READ = "TIER1_READ";
    public static final String TIER2_WRITE = "TIER2_WRITE";
    public static final String TIER_CLIENT = "CLIENT";
    public static final String TIER_MCP = "MCP";
    public static final String TIER3_FORBIDDEN = "FORBIDDEN";

    public static final String TARGET_SERVER = "SERVER";
    public static final String TARGET_CLIENT = "CLIENT";
    public static final String TARGET_MCP = "MCP";

    public record ApprovalProposal(
            String operationSummary,
            String targetResource,
            String impactSummary
    ) {}

    /**
     * 代码级硬禁止工具黑名单（含考前答案泄露、删库删原件、系统命令与凭证读取）。
     */
    private static final Set<String> FORBIDDEN_TOOL_NAMES = Set.of(
            "get_exam_answers",
            "read_exam_answer_key",
            "get_unsubmitted_attempt_answers",
            "reveal_paper_answers",
            "delete_source_file",
            "modify_source_file",
            "delete_knowledge_base",
            "bypass_workgroup_approval",
            "execute_shell",
            "run_command",
            "read_env",
            "read_secrets"
    );

    private final Map<String, AgentDtos.ToolDescriptorDto> builtInTools;

    public AgentToolRegistry() {
        Map<String, AgentDtos.ToolDescriptorDto> map = new LinkedHashMap<>();

        // -------- Tier 1: 只读检索工具（7 个） --------
        register(map, new AgentDtos.ToolDescriptorDto(
                "list_user_kbs",
                "列出课程知识库",
                "获取当前用户自有及共享可读的全部课程知识库列表（含 ID、名称、分类、文件数、节点数与可编辑权限）。",
                TIER1_READ, TARGET_SERVER, false,
                schemaObj(Map.of(
                        "keyword", prop("string", "按名称或分类筛选关键词（可选）")
                ), List.of())
        ));

        register(map, new AgentDtos.ToolDescriptorDto(
                "search_kb_hybrid",
                "检索知识库（混合 RAG）",
                "在指定课程知识库中执行 Dense+Sparse 混合向量检索，返回带文件名、页码与章节标题的高置信知识片段。",
                TIER1_READ, TARGET_SERVER, false,
                schemaObj(Map.of(
                        "kb_id", prop("string", "目标知识库 ID（必填）"),
                        "query", prop("string", "检索问题或关键词（必填）"),
                        "top_k", prop("integer", "返回条数 1~10，默认 6")
                ), List.of("kb_id", "query"))
        ));

        register(map, new AgentDtos.ToolDescriptorDto(
                "get_kb_outline",
                "读取知识库目录大纲",
                "读取指定知识库的原生自建文档目录与已解析知识节点标题列表（轻量返回，不含长正文）。",
                TIER1_READ, TARGET_SERVER, false,
                schemaObj(Map.of(
                        "kb_id", prop("string", "目标知识库 ID（必填）"),
                        "limit", prop("integer", "最多返回节点数，默认 40")
                ), List.of("kb_id"))
        ));

        register(map, new AgentDtos.ToolDescriptorDto(
                "query_mistake_book",
                "查询错题本与薄弱点",
                "查询当前用户错题本统计（按题型、薄弱知识节点、错误次数）及近期未掌握错题摘要。",
                TIER1_READ, TARGET_SERVER, false,
                schemaObj(Map.of(
                        "kb_id", prop("string", "限定某个知识库 ID（可选）"),
                        "mastery_status", prop("string", "掌握状态：UNMASTERED | REVIEWING | MASTERED | ALL"),
                        "limit", prop("integer", "最多返回错题数 1~20，默认 10")
                ), List.of())
        ));

        register(map, new AgentDtos.ToolDescriptorDto(
                "get_learning_diagnosis",
                "获取学情诊断报告",
                "聚合查询近 N 天学习诊断数据：测验正确率趋势、答题总数、题型得分率与 Top 薄弱知识点。",
                TIER1_READ, TARGET_SERVER, false,
                schemaObj(Map.of(
                        "days", prop("integer", "统计天数 7~180，默认 30")
                ), List.of())
        ));

        register(map, new AgentDtos.ToolDescriptorDto(
                "get_vocab_due_summary",
                "查询英语到期词库",
                "获取英语学习中心当前激活词库、今日到期复习数、新学进度以及前若干个待复习生词清单。",
                TIER1_READ, TARGET_SERVER, false,
                schemaObj(Map.of(
                        "book_id", prop("string", "指定词库 ID（可选，默认当前激活词库）"),
                        "preview_limit", prop("integer", "预览到期单词条数 1~20，默认 12")
                ), List.of())
        ));

        register(map, new AgentDtos.ToolDescriptorDto(
                "list_exam_templates",
                "查询可用试卷模板",
                "列出当前用户可用的系统预置与个人试题模板（含模板 ID、大题结构、题量、总分与考试时长）。",
                TIER1_READ, TARGET_SERVER, false,
                schemaObj(Map.of(
                        "keyword", prop("string", "按模板名或学科标签筛选（可选）")
                ), List.of())
        ));

        // -------- Tier 2: 写操作与高消耗工具（5 个，默认触发 3 档 HITL 审批） --------
        register(map, new AgentDtos.ToolDescriptorDto(
                "create_kb_note",
                "新建课程复习笔记",
                "在有编辑权限的目标知识库中创建一篇原生 RICH_TEXT 复习笔记文档（不改动上传原件），并自动归档到工作成果中心。",
                TIER2_WRITE, TARGET_SERVER, true,
                schemaObj(Map.of(
                        "kb_id", prop("string", "目标知识库 ID（必填）"),
                        "title", prop("string", "笔记标题（必填，<= 120 字）"),
                        "summary", prop("string", "一句话摘要（可选）"),
                        "content_markdown", prop("string", "笔记 Markdown 正文，支持 LaTeX 与列表（必填）")
                ), List.of("kb_id", "title", "content_markdown"))
        ));

        register(map, new AgentDtos.ToolDescriptorDto(
                "create_kb_mindmap",
                "新建课程思维导图",
                "在有编辑权限的目标知识库中创建一张可编辑 MINDMAP 思维导图节点，并自动归档到工作成果中心。",
                TIER2_WRITE, TARGET_SERVER, true,
                schemaObj(Map.of(
                        "kb_id", prop("string", "目标知识库 ID（必填）"),
                        "title", prop("string", "导图文档标题（必填）"),
                        "root_topic", prop("string", "中心主题名称（必填）"),
                        "branches", Map.of(
                                "type", "array",
                                "description", "一级分支数组，每项含 topic(string) 与可选 children(string[] 或嵌套节点)",
                                "items", Map.of("type", "object")
                        )
                ), List.of("kb_id", "title", "root_topic", "branches"))
        ));

        register(map, new AgentDtos.ToolDescriptorDto(
                "generate_targeted_exam",
                "生成专项强化草稿卷",
                "基于指定知识库（可选关联试卷模板或薄弱节点）调用智能组卷引擎生成一份草稿试卷，并归档到工作成果中心。",
                TIER2_WRITE, TARGET_SERVER, true,
                schemaObj(Map.of(
                        "kb_id", prop("string", "主知识库 ID（必填）"),
                        "kb_ids", Map.of("type", "array", "items", Map.of("type", "string"), "description", "多知识库 ID 列表（可选）"),
                        "template_id", prop("string", "试卷模板 ID（可选；若提供则严格按模板大题结构出卷）"),
                        "title", prop("string", "试卷标题（必填）"),
                        "question_count", prop("integer", "无模板时的题目总数 3~30，默认 10"),
                        "difficulty", prop("string", "难度偏好：FOUNDATION | STANDARD | CHALLENGE | MEDIUM"),
                        "focus_topics", prop("string", "重点考察的薄弱知识点与出题说明（可选）"),
                        "kb_node_ids", Map.of("type", "array", "items", Map.of("type", "string"), "description", "重点知识节点 ID 列表（可选）")
                ), List.of("kb_id", "title"))
        ));

        register(map, new AgentDtos.ToolDescriptorDto(
                "add_words_to_vocab_book",
                "添加生词至个人单词本",
                "向指定个人单词本或新建个人单词本中批量添加英文单词（自动匹配内置 ECDICT 音标与释义）。",
                TIER2_WRITE, TARGET_SERVER, true,
                schemaObj(Map.of(
                        "book_id", prop("string", "已有个人单词本 ID（可选；不填则按 book_name 新建）"),
                        "book_name", prop("string", "新建单词本名称（无 book_id 时必填）"),
                        "description", prop("string", "单词本简介（可选）"),
                        "words", Map.of("type", "array", "items", Map.of("type", "string"), "description", "英文单词列表（1~50 个）")
                ), List.of("words"))
        ));

        register(map, new AgentDtos.ToolDescriptorDto(
                "save_learner_memory",
                "保存长期学习者记忆",
                "向用户的长期学习者记忆库写入一条薄弱点、学习目标、偏好或课程背景（支持后续跨会话自动生效及用户随时编辑/遗忘）。",
                TIER2_WRITE, TARGET_SERVER, true,
                schemaObj(Map.of(
                        "category", prop("string", "记忆分类：WEAK_POINT | LEARNING_GOAL | STYLE_PREF | COURSE_CONTEXT"),
                        "subject_tag", prop("string", "所属学科标签（可选）"),
                        "memory_key", prop("string", "去重键名（可选）"),
                        "content", prop("string", "清晰精炼的记忆内容（必填）")
                ), List.of("category", "content"))
        ));

        this.builtInTools = Collections.unmodifiableMap(map);
    }

    public List<AgentDtos.ToolDescriptorDto> listBuiltInTools() {
        return List.copyOf(builtInTools.values());
    }

    public Optional<AgentDtos.ToolDescriptorDto> findBuiltIn(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(builtInTools.get(toolName.trim()));
    }

    /**
     * 代码级危险工具判定：阻断任何试探获取考前答案、删除原件/知识库、执行 Shell 或读取环境变量的工具名。
     */
    public boolean isForbiddenToolName(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return true;
        }
        String norm = toolName.trim().toLowerCase(Locale.ROOT);
        if (FORBIDDEN_TOOL_NAMES.contains(norm)) {
            return true;
        }
        return norm.contains("answer_key")
                || norm.contains("exam_answer")
                || norm.contains("unsubmitted")
                || norm.contains("delete_source")
                || norm.contains("delete_kb")
                || norm.contains("shell")
                || norm.contains("exec_cmd")
                || norm.contains("secret")
                || norm.contains("password");
    }

    /**
     * 合并内置工具与桌面端/MCP 安全白名单工具，供 Python 推理引擎注册 Function Calling Schema。
     */
    public List<Map<String, Object>> buildCatalogPayloadForPython(List<AgentDtos.ClientToolSchemaDto> clientTools) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (AgentDtos.ToolDescriptorDto tool : builtInTools.values()) {
            out.add(toPythonToolSchema(tool.name(), tool.description(), tool.tier(), tool.target(), tool.parameters()));
        }
        if (clientTools != null) {
            for (AgentDtos.ClientToolSchemaDto ct : clientTools) {
                if (ct == null || ct.name() == null || ct.name().isBlank()) continue;
                String name = ct.name().trim();
                if (isForbiddenToolName(name) || builtInTools.containsKey(name)) {
                    continue;
                }
                String target = TARGET_MCP.equalsIgnoreCase(ct.target()) ? TARGET_MCP : TARGET_CLIENT;
                String tier = TIER2_WRITE.equalsIgnoreCase(ct.tier()) ? TIER2_WRITE : TIER_CLIENT;
                out.add(toPythonToolSchema(
                        name,
                        ct.description() != null ? ct.description() : "桌面端受控工具",
                        tier,
                        target,
                        ct.parameters() != null ? ct.parameters() : schemaObj(Map.of(), List.of())
                ));
            }
        }
        return out;
    }

    /**
     * 将 Tier-2 写工具调用翻译为自然语言「人话化审批卡片」文案（Calm UI 原则：默认不展示冷冰冰的裸 JSON）。
     */
    public ApprovalProposal buildApprovalProposal(String toolName, Map<String, Object> args, String resolvedKbName) {
        Map<String, Object> safeArgs = args != null ? args : Map.of();
        String kbLabel = (resolvedKbName != null && !resolvedKbName.isBlank())
                ? "《" + resolvedKbName + "》知识库"
                : ("知识库 #" + str(safeArgs.get("kb_id"), "默认"));

        return switch (toolName) {
            case "create_kb_note" -> new ApprovalProposal(
                    "将在" + kbLabel + "中新建复习笔记《" + str(safeArgs.get("title"), "未命名笔记") + "》",
                    kbLabel + " · 原生文档区",
                    "新增 1 篇可编辑富文本笔记并登记至「工作成果中心」，不改动任何已上传原件。"
            );
            case "create_kb_mindmap" -> new ApprovalProposal(
                    "将在" + kbLabel + "中新建思维导图《" + str(safeArgs.get("title"), str(safeArgs.get("root_topic"), "复习脑图")) + "》",
                    kbLabel + " · 思维导图",
                    "新增 1 份可交互思维导图并登记至「工作成果中心」，支持后续在导图画布中继续编辑。"
            );
            case "generate_targeted_exam" -> {
                String tplId = str(safeArgs.get("template_id"), "");
                String tplHint = tplId.isBlank()
                        ? ("约 " + str(safeArgs.get("question_count"), "10") + " 题专项练习")
                        : ("按模板 #" + tplId + " 结构组卷");
                yield new ApprovalProposal(
                        "将基于" + kbLabel + "生成草稿试卷《" + str(safeArgs.get("title"), "专项强化卷") + "》（" + tplHint + "）",
                        kbLabel + " · 智能组卷中心",
                        "调用 AI 组卷引擎生成 1 份草稿试卷（消耗模型 Token），生成后可先预览审核再决定是否发布。"
                );
            }
            case "add_words_to_vocab_book" -> {
                int count = (safeArgs.get("words") instanceof List<?> list) ? list.size() : 0;
                String targetBook = !str(safeArgs.get("book_name"), "").isBlank()
                        ? "个人单词本《" + str(safeArgs.get("book_name"), "") + "》"
                        : ("单词本 #" + str(safeArgs.get("book_id"), "新建"));
                yield new ApprovalProposal(
                        "将向" + targetBook + "批量加入 " + count + " 个英文生词",
                        "英语学习中心 · " + targetBook,
                        "自动匹配内置词典音标与释义并去重写入单词本，不影响已有遗忘曲线进度。"
                );
            }
            case "save_learner_memory" -> new ApprovalProposal(
                    "将把一条「" + categoryLabel(str(safeArgs.get("category"), "")) + "」记录保存至长期学习者记忆",
                    "个人长期记忆库",
                    "内容：“" + truncate(str(safeArgs.get("content"), ""), 80) + "”。后续对话将自动参考，你可随时编辑或一键遗忘。"
            );
            default -> new ApprovalProposal(
                    "准备执行受控写入工具：" + toolName,
                    "受控工具 · " + toolName,
                    "该操作会产生数据变更或外部调用，需你确认授权后继续执行。"
            );
        };
    }

    private static String categoryLabel(String category) {
        return switch (category.toUpperCase(Locale.ROOT)) {
            case "WEAK_POINT" -> "薄弱知识点";
            case "LEARNING_GOAL" -> "学习目标";
            case "STYLE_PREF" -> "偏好风格";
            case "COURSE_CONTEXT" -> "课程背景";
            default -> "学习记录";
        };
    }

    private static void register(Map<String, AgentDtos.ToolDescriptorDto> map, AgentDtos.ToolDescriptorDto dto) {
        map.put(dto.name(), dto);
    }

    private static Map<String, Object> toPythonToolSchema(
            String name,
            String description,
            String tier,
            String target,
            Map<String, Object> parameters
    ) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("description", description);
        m.put("tier", tier);
        m.put("target", target);
        m.put("parameters", parameters);
        return m;
    }

    private static Map<String, Object> prop(String type, String desc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("description", desc);
        return m;
    }

    private static Map<String, Object> schemaObj(Map<String, Object> properties, List<String> required) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", new LinkedHashMap<>(properties));
        s.put("required", required);
        return s;
    }

    private static String str(Object v, String fallback) {
        if (v == null) return fallback;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? fallback : s;
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) return s == null ? "" : s;
        return s.substring(0, max) + "…";
    }
}
