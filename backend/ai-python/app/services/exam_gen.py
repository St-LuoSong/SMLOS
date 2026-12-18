from __future__ import annotations

from dataclasses import dataclass
import json
import logging
import re
import time
from typing import Any

import httpx

from app.core.config import get_settings
from app.services.parser import ProviderRuntime
from app.services.rag_chat import ChatProviderRuntime, VALID_REASONING_EFFORTS
from app.services.vector_store import search_kb_chunks

logger = logging.getLogger(__name__)

QUESTION_TYPES = {
    "SINGLE_CHOICE": "单选题",
    "MULTI_CHOICE": "多选题",
    "TRUE_FALSE": "判断题",
    "FILL_BLANK": "填空题",
    "SHORT_ANSWER": "简答题",
    "CALCULATION": "计算题",
    "COMPREHENSIVE": "综合分析题",
    "PROGRAMMING": "编程题",
}

DIFFICULTIES = {
    "EASY": "简单",
    "MEDIUM": "普通",
    "HARD": "困难",
    "HELL": "地狱",
}

SUBJECTIVE_TYPES = {"SHORT_ANSWER", "CALCULATION", "COMPREHENSIVE", "PROGRAMMING"}
MAX_QUESTIONS_PER_BATCH = 10


@dataclass(frozen=True)
class SourceMaterial:
    index: int
    file_id: str
    filename: str
    page_no: int | None
    location_label: str
    section_title: str
    node_id: str | None
    text: str


def _extract_json_object(raw_text: str) -> dict[str, Any]:
    """从 LLM 输出中稳健提取 JSON 对象（兼容 ```json 代码块与前后多余文字）。"""
    text = (raw_text or "").strip()
    if not text:
        raise ValueError("模型未返回有效内容")

    fence = re.search(r"```(?:json)?\s*([\s\S]*?)```", text, flags=re.IGNORECASE)
    if fence:
        candidate = fence.group(1).strip()
        try:
            parsed = json.loads(candidate)
            if isinstance(parsed, dict):
                return parsed
            if isinstance(parsed, list):
                return {"questions": parsed}
        except json.JSONDecodeError:
            pass

    try:
        parsed = json.loads(text)
        if isinstance(parsed, dict):
            return parsed
        if isinstance(parsed, list):
            return {"questions": parsed}
    except json.JSONDecodeError:
        pass

    start = text.find("{")
    end = text.rfind("}")
    if start != -1 and end > start:
        parsed = json.loads(text[start : end + 1])
        if isinstance(parsed, dict):
            return parsed

    arr_start = text.find("[")
    arr_end = text.rfind("]")
    if arr_start != -1 and arr_end > arr_start:
        parsed = json.loads(text[arr_start : arr_end + 1])
        if isinstance(parsed, list):
            return {"questions": parsed}

    raise ValueError("无法从模型回复中解析合法的试题 JSON 结构")


def _normalize_options(raw_options: Any) -> list[dict[str, str]]:
    if not isinstance(raw_options, list):
        return []
    letters = ["A", "B", "C", "D", "E", "F"]
    normalized: list[dict[str, str]] = []
    for idx, item in enumerate(raw_options):
        if idx >= len(letters):
            break
        if isinstance(item, dict):
            key = str(item.get("key") or letters[idx]).strip().upper()[:1]
            if key not in letters:
                key = letters[idx]
            text = str(item.get("text") or item.get("content") or item.get("value") or "").strip()
            if text:
                normalized.append({"key": key, "text": text})
        elif isinstance(item, str):
            clean = item.strip()
            m = re.match(r"^([A-F])[.、:：\s]+(.+)$", clean, flags=re.IGNORECASE)
            if m:
                normalized.append({"key": m.group(1).upper(), "text": m.group(2).strip()})
            elif clean:
                normalized.append({"key": letters[idx], "text": clean})
    return normalized


def _normalize_rubric(
    raw_rubric: Any,
    expected_score: float,
    question_type: str,
    standard_answer: Any,
) -> tuple[list[dict[str, Any]], bool, str | None]:
    """校验并归一化结构化得分点，确保总分与题目分值严格一致。"""
    rubric: list[dict[str, Any]] = []
    auto_fixed = False
    note: str | None = None

    if isinstance(raw_rubric, list):
        for item in raw_rubric:
            if isinstance(item, dict):
                point = str(item.get("point") or item.get("criterion") or item.get("desc") or "").strip()
                if not point:
                    continue
                try:
                    sc = round(float(item.get("score") or 0), 1)
                except (TypeError, ValueError):
                    sc = 0.0
                kws = item.get("keywords")
                kw_list = [str(k).strip() for k in kws if str(k).strip()] if isinstance(kws, list) else []
                rubric.append({"point": point, "score": max(0.0, sc), "keywords": kw_list})

    if not rubric:
        if question_type in SUBJECTIVE_TYPES:
            ans_preview = str(standard_answer or "关键要点")[:120]
            rubric = [
                {
                    "point": f"完整准确阐述核心要点：{ans_preview}",
                    "score": round(expected_score, 1),
                    "keywords": [],
                }
            ]
            auto_fixed = True
            note = "模型未提供得分点，已自动生成默认评分细则"
        else:
            rubric = [
                {
                    "point": "与标准答案一致得满分",
                    "score": round(expected_score, 1),
                    "keywords": [],
                }
            ]
        return rubric, auto_fixed, note

    total = round(sum(item["score"] for item in rubric), 1)
    if abs(total - expected_score) > 0.05:
        auto_fixed = True
        note = f"得分点总分({total})与题目分值({expected_score})不一致，已按比例自动归一化"
        if total <= 0:
            per = round(expected_score / len(rubric), 1)
            for item in rubric:
                item["score"] = per
        else:
            ratio = expected_score / total
            for item in rubric:
                item["score"] = round(item["score"] * ratio, 1)
        # 消除四舍五入尾差，保证总和严格等于 expected_score
        diff = round(expected_score - sum(item["score"] for item in rubric), 1)
        if abs(diff) > 0:
            rubric[-1]["score"] = round(max(0.5, rubric[-1]["score"] + diff), 1)

    return rubric, auto_fixed, note


def validate_and_normalize_question(
    raw: dict[str, Any],
    expected_type: str,
    expected_difficulty: str,
    expected_score: float,
    materials: list[SourceMaterial],
) -> dict[str, Any]:
    """执行 REQ-004 2.7 要求的结构化 Schema 与答案一致性校验，必要时执行确定性自修复。"""
    notes: list[str] = []
    status = "PASSED"

    q_type = str(raw.get("question_type") or expected_type).strip().upper()
    if q_type not in QUESTION_TYPES:
        q_type = expected_type
        status = "AUTO_FIXED"
        notes.append(f"题型非法，已校正为 {expected_type}")

    difficulty = str(raw.get("difficulty") or expected_difficulty).strip().upper()
    if difficulty not in DIFFICULTIES:
        difficulty = expected_difficulty
        status = "AUTO_FIXED"

    score = round(float(expected_score), 1)
    stem = str(raw.get("stem") or "").strip()
    if not stem:
        stem = "（题干缺失，请在考前预览中编辑完善）"
        status = "WARNING"
        notes.append("模型输出缺少题干")

    analysis = str(raw.get("analysis") or "").strip()
    if not analysis:
        analysis = "请结合关联课程知识节点核对解析。"
        if status == "PASSED":
            status = "WARNING"
        notes.append("模型输出缺少解析")

    options = _normalize_options(raw.get("options"))
    raw_ans = raw.get("standard_answer")
    standard_answer: Any = raw_ans

    if q_type == "SINGLE_CHOICE":
        valid_keys = {opt["key"] for opt in options}
        if len(options) < 2:
            status = "WARNING"
            notes.append("单选题选项不足 2 个，请考前补全")
        if isinstance(raw_ans, list) and raw_ans:
            raw_ans = raw_ans[0]
            if status == "PASSED":
                status = "AUTO_FIXED"
            notes.append("单选题答案格式已从数组归一化为单选项")
        ans_str = str(raw_ans or "").strip()
        ans_upper = ans_str.upper()
        if ans_upper in valid_keys:
            standard_answer = ans_upper
        else:
            # 尝试提取首字母或按选项文本匹配
            m = re.match(r"^([A-F])\b", ans_upper)
            matched_key = m.group(1) if (m and m.group(1) in valid_keys) else None
            if not matched_key:
                for opt in options:
                    if ans_str and (ans_str == opt["text"] or ans_str in opt["text"]):
                        matched_key = opt["key"]
                        break
            if matched_key:
                standard_answer = matched_key
                if status == "PASSED":
                    status = "AUTO_FIXED"
                notes.append(f"单选答案已自动匹配校正为选项 {matched_key}")
            else:
                standard_answer = next(iter(sorted(valid_keys)), "A")
                status = "WARNING"
                notes.append("单选标准答案与选项不匹配，请人工复核")

    elif q_type == "MULTI_CHOICE":
        valid_keys = {opt["key"] for opt in options}
        if len(options) < 3:
            status = "WARNING"
            notes.append("多选题选项不足 3 个，请考前补全")
        if isinstance(raw_ans, list):
            tokens = [str(x).strip().upper() for x in raw_ans]
        else:
            tokens = re.findall(r"[A-F]", str(raw_ans or "").upper())
        clean_keys = sorted({t[:1] for t in tokens if t and t[:1] in valid_keys})
        if len(clean_keys) < 2:
            status = "WARNING"
            notes.append("多选题有效正确选项少于 2 个，请人工复核")
        standard_answer = clean_keys

    elif q_type == "TRUE_FALSE":
        options = [
            {"key": "TRUE", "text": "正确"},
            {"key": "FALSE", "text": "错误"},
        ]
        if isinstance(raw_ans, bool):
            standard_answer = "TRUE" if raw_ans else "FALSE"
        else:
            s = str(raw_ans or "").strip().lower()
            if s in {"true", "t", "1", "yes", "y", "正确", "对", "√"}:
                standard_answer = "TRUE"
            elif s in {"false", "f", "0", "no", "n", "错误", "错", "×"}:
                standard_answer = "FALSE"
            else:
                standard_answer = "TRUE"
                status = "WARNING"
                notes.append("判断题答案格式异常，请人工核对")

    elif q_type == "FILL_BLANK":
        options = []
        if isinstance(raw_ans, list):
            blanks = [str(x).strip() for x in raw_ans if str(x).strip()]
        else:
            raw_s = str(raw_ans or "").strip()
            blanks = [seg.strip() for seg in re.split(r"[;；\n]+", raw_s) if seg.strip()] if raw_s else []
        if not blanks:
            status = "WARNING"
            notes.append("填空题缺少标准答案，请人工补全")
        standard_answer = blanks

    else:
        options = []
        standard_answer = str(raw_ans or "").strip()
        if not standard_answer:
            status = "WARNING"
            notes.append("主观题缺少参考答案，请人工补全")

    rubric, rubric_fixed, rubric_note = _normalize_rubric(
        raw.get("scoring_rubric"), score, q_type, standard_answer
    )
    if rubric_fixed and status == "PASSED":
        status = "AUTO_FIXED"
    if rubric_note:
        notes.append(rubric_note)

    # 绑定真实原文来源锚点与关联知识节点
    src_indices = raw.get("source_indices")
    if not isinstance(src_indices, list):
        single_idx = raw.get("source_index")
        src_indices = [single_idx] if single_idx is not None else [1]

    mat_by_idx = {m.index: m for m in materials}
    anchors: list[dict[str, Any]] = []
    node_ids: list[str] = []
    seen_anchor_keys: set[str] = set()
    for si in src_indices:
        try:
            m = mat_by_idx.get(int(si))
        except (TypeError, ValueError):
            m = None
        if m is None:
            continue
        akey = f"{m.file_id}:{m.page_no}:{m.location_label}"
        if akey not in seen_anchor_keys:
            seen_anchor_keys.add(akey)
            anchors.append(
                {
                    "file_id": m.file_id,
                    "filename": m.filename,
                    "page_no": m.page_no,
                    "location_label": m.location_label,
                    "section_title": m.section_title,
                    "snippet": m.text[:220],
                }
            )
        if m.node_id and m.node_id not in node_ids:
            node_ids.append(m.node_id)

    if not anchors and materials:
        first_m = materials[0]
        anchors.append(
            {
                "file_id": first_m.file_id,
                "filename": first_m.filename,
                "page_no": first_m.page_no,
                "location_label": first_m.location_label,
                "section_title": first_m.section_title,
                "snippet": first_m.text[:220],
            }
        )
        if first_m.node_id:
            node_ids.append(first_m.node_id)

    return {
        "question_type": q_type,
        "difficulty": difficulty,
        "score": score,
        "stem": stem,
        "options": options,
        "standard_answer": standard_answer,
        "analysis": analysis,
        "scoring_rubric": rubric,
        "knowledge_node_ids": node_ids,
        "source_anchors": anchors,
        "consistency_status": status,
        "consistency_notes": "；".join(notes) if notes else "Schema 与答案一致性校验通过",
    }


async def _collect_source_materials(
    kb_id: str,
    kb_name: str,
    node_contexts: list[dict[str, Any]],
    embedding_provider: ProviderRuntime | None,
    kb_ids: list[str] | None = None,
) -> list[SourceMaterial]:
    materials: list[SourceMaterial] = []
    seen_texts: set[str] = set()

    for node in node_contexts[:24]:
        title = str(node.get("title") or "").strip()
        body = str(node.get("content_markdown") or node.get("summary") or "").strip()
        if not body and not title:
            continue
        anchors = node.get("source_anchors") or []
        first_anchor = anchors[0] if anchors else {}
        text = f"{title}\n{body}"[:1200]
        sig = text[:80]
        if sig in seen_texts:
            continue
        seen_texts.add(sig)
        materials.append(
            SourceMaterial(
                index=len(materials) + 1,
                file_id=str(first_anchor.get("file_id") or ""),
                filename=str(first_anchor.get("filename") or title or kb_name),
                page_no=first_anchor.get("page_no") or 1,
                location_label=str(first_anchor.get("location_label") or "知识节点"),
                section_title=title,
                node_id=str(node.get("node_id") or "") or None,
                text=text,
            )
        )

    # 跨多知识库均衡召回 Qdrant 原文细节片段（保证多库联合命题全部覆盖且准确溯源）
    target_kb_ids: list[str] = []
    for raw_id in (kb_ids or []) + [kb_id]:
        sid = str(raw_id or "").strip()
        if sid and sid not in target_kb_ids:
            target_kb_ids.append(sid)

    query_seed = " ".join(
        str(n.get("title") or "") for n in node_contexts[:6] if n.get("title")
    ).strip() or kb_name or "核心概念 原理 算法 公式"

    per_kb_k = max(4, min(10, 18 // max(1, len(target_kb_ids))))
    max_materials = 24 if len(target_kb_ids) > 1 else 18

    for kid in target_kb_ids:
        try:
            hits = await search_kb_chunks(
                kb_id=kid,
                query=query_seed,
                top_k=per_kb_k,
                embedding_provider=embedding_provider,
            )
        except Exception as exc:
            logger.warning("Qdrant lookup during exam generation failed for kb=%s: %s", kid, exc)
            hits = []

        for h in hits:
            text = str(h.get("text") or "").strip()[:1200]
            if not text:
                continue
            sig = text[:80]
            if sig in seen_texts:
                continue
            seen_texts.add(sig)
            materials.append(
                SourceMaterial(
                    index=len(materials) + 1,
                    file_id=str(h.get("file_id") or ""),
                    filename=str(h.get("filename") or kb_name),
                    page_no=h.get("page_no"),
                    location_label=str(h.get("location_label") or (f"第 {h.get('page_no')} 页" if h.get("page_no") else "正文")),
                    section_title=str(h.get("section_title") or ""),
                    node_id=None,
                    text=text,
                )
            )
            if len(materials) >= max_materials:
                break
        if len(materials) >= max_materials:
            break

    return materials


async def _call_litellm_json(
    messages: list[dict[str, str]],
    chat_provider: ChatProviderRuntime,
    reasoning_effort: str | None = None,
) -> tuple[dict[str, Any], dict[str, int], int]:
    settings = get_settings()
    url = f"{settings.litellm_base_url.rstrip('/')}/v1/chat/completions"
    headers = {
        "Authorization": f"Bearer {settings.litellm_master_key}",
        "Content-Type": "application/json",
    }
    payload: dict[str, Any] = {
        "model": chat_provider.litellm_model,
        "messages": messages,
        "temperature": 0.4,
    }
    if chat_provider.api_base:
        payload["api_base"] = chat_provider.api_base
    if chat_provider.api_key:
        payload["api_key"] = chat_provider.api_key

    norm_effort = (reasoning_effort or "").strip().lower()
    if chat_provider.supports_reasoning_effort and norm_effort in VALID_REASONING_EFFORTS:
        payload["reasoning_effort"] = norm_effort

    started = time.perf_counter()
    async with httpx.AsyncClient(timeout=120.0, trust_env=False) as client:
        resp = await client.post(url, headers=headers, json=payload)
        if resp.status_code >= 400:
            raise RuntimeError(f"LiteLLM HTTP {resp.status_code}: {resp.text[:360]}")
        data = resp.json()

    latency_ms = int((time.perf_counter() - started) * 1000)
    choices = data.get("choices") or []
    content = ""
    if choices:
        content = str((choices[0].get("message") or {}).get("content") or "")

    u = data.get("usage") or {}
    pt = int(u.get("prompt_tokens") or 0)
    ct = int(u.get("completion_tokens") or 0)
    usage = {
        "prompt_tokens": pt,
        "completion_tokens": ct,
        "total_tokens": int(u.get("total_tokens") or (pt + ct)),
    }
    parsed = _extract_json_object(content)
    return parsed, usage, latency_ms


def _format_materials_prompt(materials: list[SourceMaterial]) -> str:
    lines: list[str] = []
    for m in materials:
        loc = m.location_label or (f"第 {m.page_no} 页" if m.page_no else "正文")
        sec = f" · 章节：{m.section_title}" if m.section_title else ""
        lines.append(f"[{m.index}] 《{m.filename}》（{loc}{sec}）\n{m.text}")
    return "\n\n".join(lines)


def _partition_slot_batches(slot_plan: list[dict[str, Any]], batch_size: int = MAX_QUESTIONS_PER_BATCH) -> list[list[dict[str, Any]]]:
    """按大题分区与每批上限拆分出题任务，防止 30~50 题大卷单次 JSON 截断。"""
    batches: list[list[dict[str, Any]]] = []
    cur: list[dict[str, Any]] = []
    cur_sec: int | None = None
    for slot in slot_plan:
        sec = int(slot.get("section_no") or 1)
        if cur and (len(cur) >= batch_size or (cur_sec is not None and sec != cur_sec and len(cur) >= max(4, batch_size // 2))):
            batches.append(cur)
            cur = []
        cur.append(slot)
        cur_sec = sec
    if cur:
        batches.append(cur)
    return batches


async def generate_exam_questions(
    *,
    kb_id: str,
    kb_ids: list[str] | None = None,
    kb_name: str,
    node_contexts: list[dict[str, Any]],
    question_specs: list[dict[str, Any]],
    custom_instruction: str | None,
    reasoning_effort: str | None,
    chat_provider: ChatProviderRuntime,
    embedding_provider: ProviderRuntime | None,
) -> dict[str, Any]:
    materials = await _collect_source_materials(kb_id, kb_name, node_contexts, embedding_provider, kb_ids=kb_ids)
    if not materials:
        raise ValueError("所选知识库或节点暂无已解析文本内容，请先上传课程资料并等待阶段 1 解析完成")

    slot_plan: list[dict[str, Any]] = []
    for idx_spec, spec in enumerate(question_specs, start=1):
        q_type = str(spec["question_type"]).upper()
        difficulty = str(spec.get("difficulty") or "MEDIUM").upper()
        score = round(float(spec.get("score") or 5.0), 1)
        count = max(1, min(int(spec.get("count") or 1), 50))
        section_no = max(1, int(spec.get("section_no") or idx_spec))
        for _ in range(count):
            slot_plan.append(
                {
                    "slot": len(slot_plan) + 1,
                    "section_no": section_no,
                    "question_type": q_type,
                    "difficulty": difficulty,
                    "score": score,
                }
            )

    if not slot_plan:
        raise ValueError("出题规格为空，请至少选择一种题型")

    system_prompt = (
        "你是资深高校课程命题专家，请严格基于提供的【课程参考素材】命制高质量、无歧义的结构化考试题目。\n"
        "必须严格输出合法 JSON 对象，格式为 {\"questions\": [ ... ]}，严禁输出任何多余解释文本。\n"
        "每道题对象必须包含以下字段：\n"
        "- question_type: SINGLE_CHOICE | MULTI_CHOICE | TRUE_FALSE | FILL_BLANK | SHORT_ANSWER | CALCULATION | COMPREHENSIVE | PROGRAMMING\n"
        "- difficulty: EASY | MEDIUM | HARD | HELL\n"
        "- score: 数字分值（与计划严格一致）\n"
        "- stem: 清晰完整的题干（支持 Markdown 与 LaTeX；PROGRAMMING 编程题须写明功能需求、输入输出格式、示例与复杂度要求）\n"
        "- options: 单选/多选题提供 4 个对象 [{\"key\":\"A\",\"text\":\"...\"},...]；判断题/填空题/主观题/编程题为空数组 []\n"
        "- standard_answer: 单选为单个字母如 \"A\"；多选为字母数组如 [\"A\",\"C\"]；判断为 \"TRUE\" 或 \"FALSE\"；填空为答案字符串数组如 [\"三次握手\"]；主观题为完整参考解答文本；PROGRAMMING 编程题为带注释的标准参考实现代码（Markdown 代码块）与核心思路说明\n"
        "- analysis: 严谨详细的答案解析（编程题需分析时间与空间复杂度）\n"
        "- scoring_rubric: 结构化得分点数组 [{\"point\":\"得分要点描述\",\"score\":分值,\"keywords\":[\"关键词\"]}]，且所有得分点 score 之和必须严格等于本题 score（编程题按算法思路、核心代码逻辑、边界处理与复杂度拆分得分点）\n"
        "- source_indices: 整数数组，引用下方素材编号，如 [1] 或 [1, 2]\n"
        "出题质量要求：选项具备迷惑性且唯一正确；答案与解析逻辑完全自洽；避免脱离课程素材编造事实；严禁与已出题干重复。"
    )

    materials_prompt = _format_materials_prompt(materials)
    batches = _partition_slot_batches(slot_plan, MAX_QUESTIONS_PER_BATCH)

    validated_questions: list[dict[str, Any]] = []
    total_usage = {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0}
    total_latency_ms = 0
    generated_stems: list[str] = []

    for batch_idx, batch in enumerate(batches, start=1):
        plan_desc = "\n".join(
            f"- 第 {s['slot']} 题（第 {s['section_no']} 大题）：{QUESTION_TYPES.get(s['question_type'], s['question_type'])} "
            f"(question_type=\"{s['question_type']}\")，难度={DIFFICULTIES.get(s['difficulty'], s['difficulty'])} "
            f"(difficulty=\"{s['difficulty']}\")，分值={s['score']} 分"
            for s in batch
        )
        dedup_hint = ""
        if generated_stems:
            recent_stems = "\n".join(f"  {i}. {st[:90]}" for i, st in enumerate(generated_stems[-20:], start=1))
            dedup_hint = f"\n【已命制题干摘要（本批次严禁重复考查相同考点或雷同题干）】\n{recent_stems}\n"

        user_prompt = (
            f"课程知识库：《{kb_name}》（第 {batch_idx}/{len(batches)} 批）\n"
            + (f"额外出题要求：{custom_instruction.strip()}\n" if custom_instruction and custom_instruction.strip() else "")
            + f"\n【本批次出题数量与规格计划（严格生成 {len(batch)} 题）】\n{plan_desc}\n"
            + dedup_hint
            + f"\n【课程参考素材】\n{materials_prompt}"
        )

        parsed, usage, latency_ms = await _call_litellm_json(
            [
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": user_prompt},
            ],
            chat_provider=chat_provider,
            reasoning_effort=reasoning_effort,
        )
        total_usage["prompt_tokens"] += int(usage.get("prompt_tokens") or 0)
        total_usage["completion_tokens"] += int(usage.get("completion_tokens") or 0)
        total_usage["total_tokens"] += int(usage.get("total_tokens") or 0)
        total_latency_ms += latency_ms

        raw_questions = parsed.get("questions")
        if not isinstance(raw_questions, list) or len(raw_questions) == 0:
            if not validated_questions:
                raise ValueError("AI 未返回任何结构化试题，请重试或切换更强的模型")
            continue

        for idx, slot in enumerate(batch):
            if idx >= len(raw_questions):
                break
            rq = raw_questions[idx] if isinstance(raw_questions[idx], dict) else {}
            norm_q = validate_and_normalize_question(
                rq,
                expected_type=slot["question_type"],
                expected_difficulty=slot["difficulty"],
                expected_score=slot["score"],
                materials=materials,
            )
            norm_q["section_no"] = slot["section_no"]
            validated_questions.append(norm_q)
            if norm_q.get("stem"):
                generated_stems.append(str(norm_q["stem"]))

    if not validated_questions:
        raise ValueError("AI 未返回任何结构化试题，请重试或切换更强的模型")

    return {
        "questions": validated_questions,
        "usage": total_usage,
        "latency_ms": total_latency_ms,
        "material_count": len(materials),
        "batch_count": len(batches),
    }


async def regenerate_single_question(
    *,
    kb_id: str,
    kb_name: str,
    node_contexts: list[dict[str, Any]],
    question_type: str,
    difficulty: str,
    score: float,
    previous_stem: str | None,
    custom_instruction: str | None,
    reasoning_effort: str | None,
    chat_provider: ChatProviderRuntime,
    embedding_provider: ProviderRuntime | None,
) -> dict[str, Any]:
    extra_parts: list[str] = []
    if previous_stem:
        extra_parts.append(f"请重新命制一道与原题干不同的全新题目（原题干：{previous_stem[:200]}）")
    if custom_instruction and custom_instruction.strip():
        extra_parts.append(custom_instruction.strip())
    merged_instruction = "；".join(extra_parts) if extra_parts else "请重新命制一道高质量新题"

    res = await generate_exam_questions(
        kb_id=kb_id,
        kb_name=kb_name,
        node_contexts=node_contexts,
        question_specs=[
            {
                "question_type": question_type,
                "difficulty": difficulty,
                "score": score,
                "count": 1,
            }
        ],
        custom_instruction=merged_instruction,
        reasoning_effort=reasoning_effort,
        chat_provider=chat_provider,
        embedding_provider=embedding_provider,
    )
    return {
        "question": res["questions"][0],
        "usage": res["usage"],
        "latency_ms": res["latency_ms"],
    }
