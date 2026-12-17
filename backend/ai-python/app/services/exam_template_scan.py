from __future__ import annotations

import logging
import re
import time
from typing import Any

from app.services.exam_gen import DIFFICULTIES, QUESTION_TYPES, _call_litellm_json
from app.services.parser import parse_document_bytes
from app.services.rag_chat import ChatProviderRuntime
from app.services.storage import download_object_bytes

logger = logging.getLogger(__name__)

CN_SECTION_NUMS = ["一", "二", "三", "四", "五", "六", "七", "八", "九", "十", "十一", "十二"]
MAX_SCAN_TEXT_CHARS = 14000
MAX_SECTIONS = 12

QUESTION_TYPE_KEYWORDS: list[tuple[str, tuple[str, ...]]] = [
    ("PROGRAMMING", ("编程", "程序设计", "算法实现", "代码实现", "写代码", "编码题", "机试题", "programming", "coding")),
    ("MULTI_CHOICE", ("多项选择", "多选题", "多选", "不定项", "multiple choice")),
    ("SINGLE_CHOICE", ("单项选择", "单选题", "单选", "选择题", "single choice")),
    ("TRUE_FALSE", ("判断题", "是非题", "正误判断", "判断对错", "判断", "true/false", "true or false")),
    ("FILL_BLANK", ("填空题", "填空", "fill in the blank", "fill-in")),
    ("CALCULATION", ("计算题", "推导题", "证明题", "计算与证明", "计算分析", "求解题", "calculation", "derivation")),
    ("COMPREHENSIVE", ("综合应用", "综合分析", "综合题", "案例分析", "论述题", "设计题", "系统设计", "应用题", "comprehensive", "case study")),
    ("SHORT_ANSWER", ("简答题", "名词解释", "概念解释", "问答题", "分析简答", "简答", "short answer")),
]

DEFAULT_CANDIDATE_FIELDS = ["学院", "专业班级", "姓名", "学号"]


def _infer_question_type(text: str) -> str:
    lower = (text or "").lower()
    for q_type, keywords in QUESTION_TYPE_KEYWORDS:
        if any(kw in lower for kw in keywords):
            return q_type
    return "SHORT_ANSWER"


def _normalize_question_type(raw: Any, fallback_title: str = "") -> str:
    val = str(raw or "").strip().upper()
    if val in QUESTION_TYPES:
        return val
    return _infer_question_type(f"{val} {fallback_title}")


def _normalize_difficulty(raw: Any) -> str:
    val = str(raw or "MEDIUM").strip().upper()
    if val in DIFFICULTIES:
        return val
    mapping = {
        "简单": "EASY",
        "基础": "EASY",
        "容易": "EASY",
        "普通": "MEDIUM",
        "中等": "MEDIUM",
        "标准": "MEDIUM",
        "困难": "HARD",
        "较难": "HARD",
        "拔高": "HARD",
        "地狱": "HELL",
        "极难": "HELL",
        "竞赛": "HELL",
    }
    for k, v in mapping.items():
        if k in val:
            return v
    return "MEDIUM"


def _round_score(val: float) -> float:
    clamped = max(0.5, min(float(val), 100.0))
    return round(clamped * 2.0) / 2.0


def _default_section_title(sec_no: int, q_type: str) -> str:
    cn = CN_SECTION_NUMS[sec_no - 1] if 1 <= sec_no <= len(CN_SECTION_NUMS) else str(sec_no)
    return f"{cn}、{QUESTION_TYPES.get(q_type, '综合题')}"


def _detect_exam_type(text: str, filename: str) -> str:
    sample = f"{filename}\n{text[:1500]}"
    if any(k in sample for k in ("考研", "研究生入学", "408", "硕士研究生")):
        return "考研模拟卷"
    if any(k in sample for k in ("机试", "上机", "编程测验", "程序设计竞赛")):
        return "机试编程卷"
    if any(k in sample for k in ("随堂", "小测", "单元测验", "章节测试", "期中")):
        return "章节随堂测验"
    if "开卷" in sample:
        return "期末开卷考试"
    return "期末闭卷考试"


def _detect_subject_tag(text: str, filename: str) -> str:
    sample = f"{filename} {text[:800]}"
    subjects = [
        "计算机网络", "数据结构", "操作系统", "计算机组成原理", "数据库", "软件工程",
        "机器学习", "深度学习", "人工智能", "高等数学", "线性代数", "概率论",
        "大学物理", "离散数学", "编译原理", "算法分析", "Python", "Java", "C++",
    ]
    for subj in subjects:
        if subj.lower() in sample.lower():
            return subj
    return "通用课程"


def _detect_duration(text: str) -> int:
    head = text[:2000]
    m = re.search(r"(?:考试时间|答题时长|时间|时长|时限)\s*[：:为]?\s*(\d{2,3})\s*(?:分钟|min)", head, re.I)
    if m:
        val = int(m.group(1))
        if 10 <= val <= 360:
            return val
    m2 = re.search(r"(?:考试时间|时间)\s*[：:为]?\s*(\d(?:\.\d)?)\s*(?:小时|h)", head, re.I)
    if m2:
        val = int(round(float(m2.group(1)) * 60))
        if 15 <= val <= 360:
            return val
    return 90


def _detect_declared_total_score(text: str) -> float | None:
    head = text[:2000]
    m = re.search(r"(?:满分|卷面总分|总分|合计)\s*[：:为]?\s*(\d{2,3}(?:\.\d)?)\s*分", head)
    if m:
        val = float(m.group(1))
        if 10 <= val <= 500:
            return round(val, 1)
    return None


def _detect_candidate_fields(text: str) -> list[str]:
    head = text[:1200]
    candidates = ["学院", "院系", "专业", "班级", "专业班级", "姓名", "学号", "考号", "座号", "日期"]
    found: list[str] = []
    for field in candidates:
        if re.search(rf"{re.escape(field)}\s*[：:_＿\s]", head):
            if field == "专业班级":
                found = [f for f in found if f not in ("专业", "班级")]
            if field not in found:
                found.append(field)
    return found[:6] if len(found) >= 2 else list(DEFAULT_CANDIDATE_FIELDS)


def _extract_section_numbers(line: str) -> tuple[int | None, float | None, float | None]:
    """从大题标题行解析 (题量, 单题分值, 大题总分)。"""
    count: int | None = None
    per_score: float | None = None
    sec_total: float | None = None

    m_count = re.search(r"(?:共\s*)?(\d{1,2})\s*(?:小?题|道题?|个小题)", line)
    if m_count:
        count = int(m_count.group(1))

    m_per = re.search(r"(?:每(?:小?题|空|道))\s*(\d+(?:\.\d)?)\s*分", line)
    if m_per:
        per_score = float(m_per.group(1))

    m_tot = re.search(r"(?:共(?:计)?|合计|满分)\s*(\d+(?:\.\d)?)\s*分", line)
    if m_tot:
        sec_total = float(m_tot.group(1))

    if count and per_score and not sec_total:
        sec_total = round(count * per_score, 1)
    elif count and sec_total and not per_score and count > 0:
        per_score = round(sec_total / count, 1)
    elif per_score and sec_total and not count and per_score > 0:
        inferred = int(round(sec_total / per_score))
        if 1 <= inferred <= 50:
            count = inferred

    return count, per_score, sec_total


def _extract_title_from_text(text: str, filename: str) -> str:
    for raw_line in text.splitlines()[:12]:
        line = re.sub(r"^#+\s*", "", raw_line).strip()
        if not line or len(line) < 4:
            continue
        if any(k in line for k in ("姓名", "学号", "满分", "考试时间", "注意事项")):
            continue
        if re.match(r"^[一二三四五六七八九十]+[、.．]", line):
            break
        return line[:120]
    base = re.sub(r"\.[^.]+$", "", filename or "").strip()
    return f"{base} · 试卷模板" if base else "导入试卷模板"


def scan_exam_template_rule_based(text: str, filename: str = "") -> dict[str, Any]:
    """纯规则确定性样卷结构扫描器（用于 LLM 预分析提示及无模型时的可靠降级）。"""
    clean_text = (text or "").strip()
    lines = [ln.strip() for ln in clean_text.splitlines()]
    declared_total = _detect_declared_total_score(clean_text)
    duration = _detect_duration(clean_text)
    exam_type = _detect_exam_type(clean_text, filename)
    subject_tag = _detect_subject_tag(clean_text, filename)
    candidate_fields = _detect_candidate_fields(clean_text)
    title = _extract_title_from_text(clean_text, filename)

    section_pattern = re.compile(
        r"^(?:#{1,3}\s*)?(?:第?\s*([一二三四五六七八九十]{1,3}|[IVX]{1,4})\s*[部分大题、.．:：]|(Section\s+[IVX\d]+)[.:\s])(.+)$",
        re.I,
    )
    sub_question_pattern = re.compile(r"^(?:(\d{1,2})\s*[.、．)）]|[(（](\d{1,2})[)）])\s*(.+)$")

    raw_sections: list[dict[str, Any]] = []
    current_sec: dict[str, Any] | None = None

    for line in lines:
        if not line:
            continue
        m_sec = section_pattern.match(line)
        if m_sec:
            rest = (m_sec.group(3) or "").strip()
            # 过滤纯正文误匹配：大题行一般较短或含题型/分值关键词
            has_hint = (
                any(kw in rest.lower() for _, kws in QUESTION_TYPE_KEYWORDS for kw in kws)
                or ("分" in rest)
                or ("题" in rest)
            )
            if has_hint and len(rest) <= 100:
                if current_sec is not None:
                    raw_sections.append(current_sec)
                q_type = _infer_question_type(rest)
                cnt, per_sc, sec_tot = _extract_section_numbers(rest)
                # 清理标题中括号内的计分说明作为展示标题，同时把说明放入 instruction
                clean_head = re.sub(r"[（(][^（）()]*?(?:分|题)[^（）()]*[)）]", "", rest).strip(" ：:、.")
                sec_no = len(raw_sections) + 1
                cn = CN_SECTION_NUMS[sec_no - 1] if sec_no <= len(CN_SECTION_NUMS) else str(sec_no)
                sec_title = f"{cn}、{clean_head or QUESTION_TYPES.get(q_type, '综合题')}"
                paren_match = re.search(r"[（(]([^（）()]+)[)）]", rest)
                instruction = paren_match.group(1).strip() if paren_match else ""
                current_sec = {
                    "section_no": sec_no,
                    "title": sec_title[:120],
                    "question_type": q_type,
                    "difficulty": "HARD" if q_type in ("CALCULATION", "COMPREHENSIVE", "PROGRAMMING") else "MEDIUM",
                    "question_count": cnt,
                    "score_per_question": per_sc,
                    "section_total_score": sec_tot,
                    "instruction": instruction[:300],
                    "sample_questions": [],
                    "detected_item_count": 0,
                }
                continue

        if current_sec is not None:
            m_q = sub_question_pattern.match(line)
            if m_q:
                current_sec["detected_item_count"] += 1
                stem_preview = (m_q.group(3) or "").strip()
                if len(stem_preview) >= 6 and len(current_sec["sample_questions"]) < 2:
                    current_sec["sample_questions"].append(stem_preview[:240])

    if current_sec is not None:
        raw_sections.append(current_sec)

    sections: list[dict[str, Any]] = []
    for idx, sec in enumerate(raw_sections[:MAX_SECTIONS], start=1):
        q_type = sec["question_type"]
        default_cnt = 5 if q_type in ("SINGLE_CHOICE", "TRUE_FALSE", "FILL_BLANK") else 2
        default_sc = 2.0 if q_type in ("SINGLE_CHOICE", "TRUE_FALSE", "FILL_BLANK") else (15.0 if q_type == "PROGRAMMING" else 10.0)
        count = sec["question_count"] or (sec["detected_item_count"] if 1 <= sec["detected_item_count"] <= 50 else default_cnt)
        count = max(1, min(int(count), 50))
        per_score = sec["score_per_question"]
        if per_score is None and sec["section_total_score"] and count > 0:
            per_score = sec["section_total_score"] / count
        per_score = _round_score(per_score if per_score is not None else default_sc)
        sec_total = round(count * per_score, 1)
        sections.append(
            {
                "sectionNo": idx,
                "title": sec["title"],
                "questionType": q_type,
                "difficulty": sec["difficulty"],
                "questionCount": count,
                "scorePerQuestion": per_score,
                "sectionTotalScore": sec_total,
                "instruction": sec["instruction"],
                "sampleQuestions": sec["sample_questions"][:2],
            }
        )

    if not sections:
        sections = [
            {
                "sectionNo": 1,
                "title": "一、单项选择题",
                "questionType": "SINGLE_CHOICE",
                "difficulty": "MEDIUM",
                "questionCount": 10,
                "scorePerQuestion": 3.0,
                "sectionTotalScore": 30.0,
                "instruction": "未能从样卷自动切分大题，已生成默认结构供手工微调",
                "sampleQuestions": [],
            },
            {
                "sectionNo": 2,
                "title": "二、简答题",
                "questionType": "SHORT_ANSWER",
                "difficulty": "MEDIUM",
                "questionCount": 4,
                "scorePerQuestion": 10.0,
                "sectionTotalScore": 40.0,
                "instruction": "",
                "sampleQuestions": [],
            },
            {
                "sectionNo": 3,
                "title": "三、综合分析题",
                "questionType": "COMPREHENSIVE",
                "difficulty": "HARD",
                "questionCount": 2,
                "scorePerQuestion": 15.0,
                "sectionTotalScore": 30.0,
                "instruction": "",
                "sampleQuestions": [],
            },
        ]

    include_appendix = any(k in clean_text for k in ("参考答案", "评分标准", "答案解析", "得分点"))
    include_space = any(k in clean_text for k in ("答题区", "作答区", "答：", "解：")) or True

    return _finalize_template_payload(
        {
            "name": title,
            "subjectTag": subject_tag,
            "examType": exam_type,
            "description": f"由样卷「{filename}」结构化扫描生成" if filename else "由样卷结构化扫描生成",
            "durationMinutes": duration,
            "declaredTotalScore": declared_total,
            "headerConfig": {
                "institution": "",
                "subtitle": f"{exam_type} · 答题时长 {duration} 分钟",
                "candidateFields": candidate_fields,
                "notice": "请将答案工整书写在指定区域，保持卷面整洁。",
            },
            "sections": sections,
            "formatting": {
                "includeAnswerSpace": include_space,
                "includeAnalysisAppendix": include_appendix,
                "multiChoicePolicy": "HALF_ON_PARTIAL",
                "paperStyle": "STANDARD_ACADEMIC",
            },
        }
    )


def _finalize_template_payload(raw: dict[str, Any]) -> dict[str, Any]:
    name = str(raw.get("name") or "未命名试卷模板").strip()[:200] or "未命名试卷模板"
    subject_tag = str(raw.get("subjectTag") or raw.get("subject_tag") or "通用课程").strip()[:64]
    exam_type = str(raw.get("examType") or raw.get("exam_type") or "期末闭卷考试").strip()[:64]
    description = str(raw.get("description") or "").strip()[:500]
    try:
        duration = int(raw.get("durationMinutes") or raw.get("duration_minutes") or 90)
    except Exception:
        duration = 90
    duration = max(5, min(duration, 360))

    raw_declared = raw.get("declaredTotalScore")
    if raw_declared is None:
        raw_declared = raw.get("declared_total_score")
    declared_total: float | None = None
    if raw_declared is not None:
        try:
            v = float(raw_declared)
            if 1.0 <= v <= 1000.0:
                declared_total = round(v, 1)
        except Exception:
            declared_total = None

    raw_sections = raw.get("sections") or []
    normalized_sections: list[dict[str, Any]] = []
    total_q = 0
    for idx, item in enumerate(raw_sections[:MAX_SECTIONS], start=1):
        if not isinstance(item, dict):
            continue
        sec_title = str(item.get("title") or "").strip()
        q_type = _normalize_question_type(item.get("questionType") or item.get("question_type"), sec_title)
        if not sec_title:
            sec_title = _default_section_title(idx, q_type)
        diff = _normalize_difficulty(item.get("difficulty"))
        try:
            q_cnt = int(item.get("questionCount") or item.get("question_count") or item.get("count") or 1)
        except Exception:
            q_cnt = 1
        q_cnt = max(1, min(q_cnt, 50))
        if total_q + q_cnt > 120:
            q_cnt = max(1, 120 - total_q)
        total_q += q_cnt

        raw_per = item.get("scorePerQuestion")
        if raw_per is None:
            raw_per = item.get("score_per_question")
        if raw_per is None:
            raw_per = item.get("score")
        try:
            per_sc = _round_score(float(raw_per)) if raw_per is not None else 5.0
        except Exception:
            per_sc = 5.0
        sec_total = round(q_cnt * per_sc, 1)

        samples_raw = item.get("sampleQuestions") or item.get("sample_questions") or []
        samples: list[str] = []
        if isinstance(samples_raw, list):
            for s in samples_raw[:2]:
                txt = str(s or "").strip()
                if txt:
                    samples.append(txt[:280])

        normalized_sections.append(
            {
                "sectionNo": len(normalized_sections) + 1,
                "title": sec_title[:120],
                "questionType": q_type,
                "difficulty": diff,
                "questionCount": q_cnt,
                "scorePerQuestion": per_sc,
                "sectionTotalScore": sec_total,
                "instruction": str(item.get("instruction") or item.get("description") or "").strip()[:300],
                "sampleQuestions": samples,
            }
        )
        if total_q >= 120:
            break

    if not normalized_sections:
        normalized_sections = [
            {
                "sectionNo": 1,
                "title": "一、单项选择题",
                "questionType": "SINGLE_CHOICE",
                "difficulty": "MEDIUM",
                "questionCount": 10,
                "scorePerQuestion": 5.0,
                "sectionTotalScore": 50.0,
                "instruction": "",
                "sampleQuestions": [],
            }
        ]

    computed_total = round(sum(s["sectionTotalScore"] for s in normalized_sections), 1)
    matched = declared_total is None or abs(declared_total - computed_total) < 0.05
    warning = ""
    if not matched and declared_total is not None:
        warning = (
            f"样卷卷面声明总分为 {declared_total:g} 分，但当前识别大题分值累加为 {computed_total:g} 分"
            f"（相差 {round(computed_total - declared_total, 1):+g} 分），请在右侧核对微调。"
        )

    header_raw = raw.get("headerConfig") or raw.get("header_config") or {}
    if not isinstance(header_raw, dict):
        header_raw = {}
    cand_raw = header_raw.get("candidateFields") or header_raw.get("candidate_fields") or DEFAULT_CANDIDATE_FIELDS
    cand_fields = [str(x).strip()[:24] for x in cand_raw if str(x).strip()][:8] if isinstance(cand_raw, list) else list(DEFAULT_CANDIDATE_FIELDS)
    if not cand_fields:
        cand_fields = list(DEFAULT_CANDIDATE_FIELDS)

    formatting_raw = raw.get("formatting") or {}
    if not isinstance(formatting_raw, dict):
        formatting_raw = {}
    multi_policy = str(formatting_raw.get("multiChoicePolicy") or formatting_raw.get("multi_choice_policy") or "HALF_ON_PARTIAL").upper()
    if multi_policy not in ("HALF_ON_PARTIAL", "STRICT_ALL_ONLY"):
        multi_policy = "HALF_ON_PARTIAL"

    return {
        "name": name,
        "subjectTag": subject_tag,
        "examType": exam_type,
        "description": description,
        "durationMinutes": duration,
        "totalScore": computed_total,
        "headerConfig": {
            "institution": str(header_raw.get("institution") or "").strip()[:120],
            "subtitle": str(header_raw.get("subtitle") or "").strip()[:200],
            "candidateFields": cand_fields,
            "notice": str(header_raw.get("notice") or "").strip()[:400],
        },
        "sections": normalized_sections,
        "formatting": {
            "includeAnswerSpace": bool(formatting_raw.get("includeAnswerSpace", formatting_raw.get("include_answer_space", True))),
            "includeAnalysisAppendix": bool(formatting_raw.get("includeAnalysisAppendix", formatting_raw.get("include_analysis_appendix", True))),
            "multiChoicePolicy": multi_policy,
            "paperStyle": str(formatting_raw.get("paperStyle") or formatting_raw.get("paper_style") or "STANDARD_ACADEMIC")[:32],
        },
        "scoreCheck": {
            "declaredTotalScore": declared_total,
            "computedTotalScore": computed_total,
            "matched": matched,
            "warning": warning,
        },
    }


async def recognize_exam_template_from_text(
    *,
    raw_text: str,
    filename: str,
    chat_provider: ChatProviderRuntime | None = None,
) -> dict[str, Any]:
    started = time.perf_counter()
    rule_result = scan_exam_template_rule_based(raw_text, filename)
    usage = {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0}
    warnings: list[str] = []

    if chat_provider is None:
        latency_ms = int((time.perf_counter() - started) * 1000)
        return {
            **rule_result,
            "recognizedBy": "RULE_FALLBACK",
            "warnings": warnings,
            "usage": usage,
            "latency_ms": latency_ms,
        }

    truncated = (raw_text or "").strip()[:MAX_SCAN_TEXT_CHARS]
    system_prompt = (
        "你是高校教务试卷结构分析专家。请仔细阅读用户上传的历年真题或空白样卷文本，"
        "提取出可直接复用于智能组卷的结构化试卷模板 JSON。\n"
        "严禁输出多余解释文字，必须输出合法 JSON 对象，字段规范如下：\n"
        "{\n"
        '  "name": "试卷模板名称（清晰可读）",\n'
        '  "subjectTag": "学科/课程名（如 数据结构、高等数学、计算机网络）",\n'
        '  "examType": "期末闭卷考试 | 期末开卷考试 | 章节随堂测验 | 考研模拟卷 | 机试编程卷",\n'
        '  "description": "一句话说明该试卷的考核定位与结构特点",\n'
        '  "durationMinutes": 120,\n'
        '  "declaredTotalScore": 100,\n'
        '  "headerConfig": {\n'
        '    "institution": "学校或院系名称（若无留空）",\n'
        '    "subtitle": "副标题/考试说明",\n'
        '    "candidateFields": ["学院", "专业班级", "姓名", "学号"],\n'
        '    "notice": "考生注意事项"\n'
        "  },\n"
        '  "sections": [\n'
        "    {\n"
        '      "sectionNo": 1,\n'
        '      "title": "一、单项选择题",\n'
        '      "questionType": "SINGLE_CHOICE | MULTI_CHOICE | TRUE_FALSE | FILL_BLANK | SHORT_ANSWER | CALCULATION | COMPREHENSIVE | PROGRAMMING",\n'
        '      "difficulty": "EASY | MEDIUM | HARD | HELL",\n'
        '      "questionCount": 10,\n'
        '      "scorePerQuestion": 2,\n'
        '      "instruction": "本大题答题说明或出题偏好",\n'
        '      "sampleQuestions": ["可选：摘录 1~2 道最具代表性的原题干（每题不超过180字）作为命题风格参考；若空白样卷无具体题干则留空数组"]\n'
        "    }\n"
        "  ],\n"
        '  "formatting": {\n'
        '    "includeAnswerSpace": true,\n'
        '    "includeAnalysisAppendix": true,\n'
        '    "multiChoicePolicy": "HALF_ON_PARTIAL"\n'
        "  }\n"
        "}\n"
        "要求：严格按照样卷中大题先后顺序提取；精准映射编程题为 PROGRAMMING、计算/推导/证明题为 CALCULATION、案例/论述/综合应用为 COMPREHENSIVE；"
        "仔细核对每大题题量与单题分值，尽量与卷面总分一致。"
    )
    user_prompt = (
        f"【样卷文件名】{filename}\n"
        f"【规则预分析参考】识别到 {len(rule_result['sections'])} 个大题，"
        f"声明总分={rule_result['scoreCheck']['declaredTotalScore']}，累加总分={rule_result['totalScore']}。\n\n"
        f"【样卷解析正文】\n{truncated}"
    )

    try:
        parsed, usage, llm_latency = await _call_litellm_json(
            messages=[
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": user_prompt},
            ],
            chat_provider=chat_provider,
            reasoning_effort=None,
        )
        finalized = _finalize_template_payload(parsed)
        return {
            **finalized,
            "recognizedBy": "AI",
            "warnings": warnings,
            "usage": usage,
            "latency_ms": llm_latency,
        }
    except Exception as exc:
        logger.warning("LLM exam template recognition failed, falling back to rule parser: %s", exc)
        warnings.append(f"AI 结构识别暂时不可用，已自动降级为规则扫描结果（{type(exc).__name__}）")
        latency_ms = int((time.perf_counter() - started) * 1000)
        return {
            **rule_result,
            "recognizedBy": "RULE_FALLBACK",
            "warnings": warnings,
            "usage": usage,
            "latency_ms": latency_ms,
        }


async def recognize_exam_template_from_minio(
    *,
    minio_bucket: str,
    minio_object_key: str,
    filename: str,
    file_ext: str,
    chat_provider: ChatProviderRuntime | None = None,
) -> dict[str, Any]:
    raw_bytes = download_object_bytes(minio_bucket, minio_object_key)
    parsed_doc = await parse_document_bytes(raw_bytes, file_ext, vision_provider=None, asset_url_prefix=None)
    text_parts: list[str] = []
    for seg in parsed_doc.segments:
        if seg.section_title and seg.section_title not in seg.text[:120]:
            text_parts.append(seg.section_title)
        if seg.text:
            text_parts.append(seg.text)
    extracted_text = "\n\n".join(text_parts).strip()
    if not extracted_text:
        raise ValueError("样卷未能提取出有效文本（如为纯图片扫描件，请上传文字版 PDF / DOCX / Markdown 样卷）")
    result = await recognize_exam_template_from_text(
        raw_text=extracted_text,
        filename=filename,
        chat_provider=chat_provider,
    )
    if parsed_doc.warnings:
        result["warnings"] = list(dict.fromkeys([*result.get("warnings", []), *parsed_doc.warnings]))
    result["extractedPreviewChars"] = len(extracted_text)
    result["pageCount"] = parsed_doc.page_count
    return result
