from __future__ import annotations

import base64
import json
import logging
import re
import time
from typing import Any

import httpx

from app.core.config import get_settings
from app.services.exam_gen import _extract_json_object
from app.services.parser import ProviderRuntime
from app.services.rag_chat import ChatProviderRuntime, VALID_REASONING_EFFORTS
from app.services.storage import download_object_bytes

logger = logging.getLogger(__name__)

LOW_CONFIDENCE_THRESHOLD = 0.72


def _round_half(val: float) -> float:
    return round(val * 2.0) / 2.0


def _clamp_score(val: float, max_score: float) -> float:
    safe_max = max(0.0, float(max_score))
    return max(0.0, min(safe_max, _round_half(float(val))))


def _normalize_text_for_match(text: str) -> str:
    s = (text or "").strip().lower()
    s = re.sub(r"[\s`*_~^$()（）\[\]{}.,;:!?，。；：！？、\-+=/\\]+", " ", s)
    return s.strip()


def _format_answer_text(user_answer: Any) -> str:
    if user_answer is None:
        return ""
    if isinstance(user_answer, list):
        return " ; ".join(str(x or "").strip() for x in user_answer if str(x or "").strip())
    return str(user_answer).strip()


def _build_default_rubric(max_score: float, standard_answer: Any) -> list[dict[str, Any]]:
    std_str = _format_answer_text(standard_answer)
    return [
        {
            "point": f"核心要点与参考结论一致：{std_str[:120]}" if std_str else "作答完整、逻辑严谨且结论正确",
            "score": round(max_score, 1),
            "keywords": [],
        }
    ]


def _normalize_input_rubric(raw_rubric: list[dict[str, Any]] | None, max_score: float, standard_answer: Any) -> list[dict[str, Any]]:
    cleaned: list[dict[str, Any]] = []
    if isinstance(raw_rubric, list):
        for item in raw_rubric:
            if not isinstance(item, dict):
                continue
            pt = str(item.get("point") or "").strip()
            if not pt:
                continue
            try:
                sc = max(0.5, _round_half(float(item.get("score") or 0)))
            except (TypeError, ValueError):
                sc = 1.0
            kws = [str(k).strip() for k in (item.get("keywords") or []) if str(k).strip()]
            cleaned.append({"point": pt, "score": sc, "keywords": kws})
    if not cleaned:
        return _build_default_rubric(max_score, standard_answer)
    return cleaned


async def _transcribe_handwriting_via_vision(
    minio_bucket: str,
    image_key: str,
    vision_provider: ProviderRuntime,
) -> tuple[str | None, dict[str, int]]:
    settings = get_settings()
    raw_bytes = download_object_bytes(minio_bucket, image_key)
    ext = image_key.rsplit(".", 1)[-1].lower() if "." in image_key else "png"
    mime = "image/png" if ext == "png" else "image/webp" if ext == "webp" else "image/jpeg"
    b64 = base64.b64encode(raw_bytes).decode("ascii")

    body: dict[str, Any] = {
        "model": vision_provider.litellm_model,
        "messages": [
            {
                "role": "user",
                "content": [
                    {
                        "type": "text",
                        "text": "请准确识别这张学生手写答题/演算图片中的全部文字与数学推导公式（公式用 LaTeX 表示），只输出识别结果，不要评价或修改学生步骤。",
                    },
                    {"type": "image_url", "image_url": {"url": f"data:{mime};base64,{b64}"}},
                ],
            }
        ],
        "temperature": 0.1,
    }
    if vision_provider.api_base:
        body["api_base"] = vision_provider.api_base
    if vision_provider.api_key:
        body["api_key"] = vision_provider.api_key

    url = f"{settings.litellm_base_url.rstrip('/')}/v1/chat/completions"
    headers = {
        "Authorization": f"Bearer {settings.litellm_master_key}",
        "Content-Type": "application/json",
    }
    async with httpx.AsyncClient(timeout=45.0, trust_env=False) as client:
        resp = await client.post(url, headers=headers, json=body)
        resp.raise_for_status()
        data = resp.json()

    content = ""
    choices = data.get("choices") or []
    if choices:
        content = str((choices[0].get("message") or {}).get("content") or "").strip()
    usage = data.get("usage") or {}
    return (content or None), {
        "prompt_tokens": int(usage.get("prompt_tokens") or 0),
        "completion_tokens": int(usage.get("completion_tokens") or 0),
        "total_tokens": int(usage.get("total_tokens") or 0),
    }


def _heuristic_fallback_grade(
    question_id: str,
    question_type: str,
    max_score: float,
    rubric: list[dict[str, Any]],
    standard_answer: Any,
    student_text: str,
    fallback_note: str,
    handwriting_unparsed: bool,
) -> dict[str, Any]:
    norm_student = _normalize_text_for_match(student_text)
    rubric_results: list[dict[str, Any]] = []
    hit_points: list[str] = []
    missing_points: list[str] = []
    earned_total = 0.0

    for item in rubric:
        pt = item["point"]
        pt_max = float(item["score"])
        keywords = item.get("keywords") or []
        tokens = [k for k in keywords if k]
        if not tokens:
            # 从得分点或参考答案中抽取 2 字以上片段作为启发式锚点
            tokens = [t for t in re.findall(r"[\u4e00-\u9fff]{2,6}|[a-zA-Z0-9_]{2,}", pt) if len(t) >= 2][:5]

        matched = sum(1 for tok in tokens if _normalize_text_for_match(tok) in norm_student) if tokens else 0
        ratio = (matched / len(tokens)) if tokens else 0.0
        if ratio >= 0.65:
            earned = pt_max
            status = "HIT"
            hit_points.append(pt)
            comment = "规则降级检测命中关键要点（建议人工复核）"
        elif ratio >= 0.25:
            earned = _clamp_score(pt_max * 0.5, pt_max)
            status = "PARTIAL"
            hit_points.append(f"{pt}（部分命中）")
            missing_points.append(f"{pt}（要点不完整）")
            comment = "规则降级检测部分命中要点（建议人工复核）"
        else:
            earned = 0.0
            status = "MISS"
            missing_points.append(pt)
            comment = "未检测到对应关键词（建议人工复核）"

        earned_total += earned
        rubric_results.append(
            {
                "point": pt,
                "max_score": round(pt_max, 1),
                "earned_score": round(earned, 1),
                "status": status,
                "comment": comment,
            }
        )

    # 若文本完全匹配参考答案，给予满分但仍标注降级模式
    if norm_student and _normalize_text_for_match(_format_answer_text(standard_answer)) == norm_student:
        earned_total = max_score

    final_score = _clamp_score(earned_total, max_score)
    is_correct = 1 if final_score >= max_score - 1e-6 and max_score > 0 else (2 if final_score > 0 else 0)
    extra = "；该题含手写演算图片尚未经视觉识别" if handwriting_unparsed else ""
    return {
        "question_id": question_id,
        "question_type": question_type,
        "suggested_score": final_score,
        "max_score": round(max_score, 1),
        "is_correct": is_correct,
        "confidence": 0.45,
        "needs_manual_review": True,
        "grader_mode": "RULE_FALLBACK",
        "rubric_results": rubric_results,
        "hit_points": hit_points,
        "missing_points": missing_points,
        "deduction_reason": f"{fallback_note}{extra}，已按关键词启发式给出建议分，请人工复核确认。",
        "overall_feedback": "当前采用本地规则降级建议评分，建议结合标准答案与得分点手动核对最终得分。",
        "handwriting_transcript": None,
    }


def _normalize_ai_grade_response(
    raw_obj: dict[str, Any],
    question_id: str,
    question_type: str,
    max_score: float,
    rubric: list[dict[str, Any]],
    grader_mode: str,
    handwriting_unparsed: bool,
    handwriting_transcript: str | None,
) -> dict[str, Any]:
    raw_rubric_results = raw_obj.get("rubric_results")
    rubric_results: list[dict[str, Any]] = []
    hit_points: list[str] = []
    missing_points: list[str] = []
    rubric_sum = 0.0

    if isinstance(raw_rubric_results, list) and raw_rubric_results:
        for idx, rr in enumerate(raw_rubric_results):
            if not isinstance(rr, dict):
                continue
            ref_item = rubric[idx] if idx < len(rubric) else None
            pt_name = str(rr.get("point") or (ref_item["point"] if ref_item else f"得分点 {idx + 1}")).strip()
            pt_max = float(ref_item["score"]) if ref_item else max(0.5, float(rr.get("max_score") or 1.0))
            try:
                earned = _clamp_score(float(rr.get("earned_score") or 0.0), pt_max)
            except (TypeError, ValueError):
                earned = 0.0
            status = str(rr.get("status") or "").strip().upper()
            if status not in {"HIT", "PARTIAL", "MISS"}:
                status = "HIT" if earned >= pt_max - 1e-6 else ("PARTIAL" if earned > 0 else "MISS")
            comment = str(rr.get("comment") or "").strip()
            rubric_sum += earned
            rubric_results.append(
                {
                    "point": pt_name,
                    "max_score": round(pt_max, 1),
                    "earned_score": round(earned, 1),
                    "status": status,
                    "comment": comment,
                }
            )
            if status == "HIT":
                hit_points.append(pt_name)
            elif status == "PARTIAL":
                hit_points.append(f"{pt_name}（部分得分）")
                missing_points.append(f"{pt_name}（未完全命中）")
            else:
                missing_points.append(pt_name)

    try:
        raw_suggested = float(raw_obj.get("suggested_score"))
    except (TypeError, ValueError):
        raw_suggested = rubric_sum if rubric_results else 0.0

    reconcile_review = False
    if rubric_results:
        if abs(raw_suggested - rubric_sum) > 0.51:
            reconcile_review = True
        suggested_score = _clamp_score(rubric_sum, max_score)
    else:
        suggested_score = _clamp_score(raw_suggested, max_score)

    try:
        confidence = max(0.0, min(1.0, round(float(raw_obj.get("confidence", 0.8)), 2)))
    except (TypeError, ValueError):
        confidence = 0.65

    # 允许模型显式补充 hit_points / missing_points
    if not hit_points and isinstance(raw_obj.get("hit_points"), list):
        hit_points = [str(x).strip() for x in raw_obj["hit_points"] if str(x).strip()]
    if not missing_points and isinstance(raw_obj.get("missing_points"), list):
        missing_points = [str(x).strip() for x in raw_obj["missing_points"] if str(x).strip()]

    ai_flagged_review = bool(raw_obj.get("needs_manual_review", False))
    needs_manual_review = (
        ai_flagged_review
        or confidence < LOW_CONFIDENCE_THRESHOLD
        or reconcile_review
        or handwriting_unparsed
    )

    deduction_reason = str(raw_obj.get("deduction_reason") or "").strip()
    if suggested_score >= max_score - 1e-6 and not deduction_reason:
        deduction_reason = "无扣分，作答完整准确。"
    if handwriting_unparsed:
        warn = "该题包含手写演算图片，当前未启用 Vision 识别，建议人工核验图片步骤。"
        deduction_reason = f"{deduction_reason}；{warn}" if deduction_reason else warn

    overall_feedback = str(raw_obj.get("overall_feedback") or "").strip()
    if not overall_feedback:
        overall_feedback = "已完成结构化得分点评估，请结合解析巩固薄弱环节。"

    is_correct = 1 if suggested_score >= max_score - 1e-6 and max_score > 0 else (2 if suggested_score > 0 else 0)
    return {
        "question_id": question_id,
        "question_type": question_type,
        "suggested_score": suggested_score,
        "max_score": round(max_score, 1),
        "is_correct": is_correct,
        "confidence": confidence,
        "needs_manual_review": needs_manual_review,
        "grader_mode": grader_mode,
        "rubric_results": rubric_results,
        "hit_points": hit_points,
        "missing_points": missing_points,
        "deduction_reason": deduction_reason,
        "overall_feedback": overall_feedback,
        "handwriting_transcript": handwriting_transcript,
    }


async def _call_litellm_grade_single(
    item: dict[str, Any],
    rubric: list[dict[str, Any]],
    student_text: str,
    handwriting_transcript: str | None,
    chat_provider: ChatProviderRuntime,
    reasoning_effort: str | None,
) -> tuple[dict[str, Any], dict[str, int]]:
    settings = get_settings()
    q_type = str(item.get("question_type") or "SHORT_ANSWER").upper()
    max_score = float(item.get("max_score") or 5.0)
    is_fill_blank = q_type == "FILL_BLANK"
    is_programming = q_type == "PROGRAMMING"

    system_prompt = (
        "你是 SMLOS 智能课程平台的严谨阅卷专家。"
        "你必须严格依据题目分值与结构化得分点逐项给分，不得凭空加分或偏离标准答案。"
        + (
            "本题为编程题：你仅执行静态代码评审（不运行代码），请重点评估学生的算法思路正确性、核心代码逻辑、边界条件与异常处理、时间/空间复杂度以及关键语法语义；允许采用与参考代码不同但等价的编程语言或实现方式。"
            if is_programming
            else "若学生回答表述与标准答案语义等价（如规范同义词、等价数学表达式或步骤等价），应合理给分；"
        )
        + "若存在模糊边界或难以确信之处，请如实降低 confidence（<0.72）并置 needs_manual_review 为 true。"
        "请只输出严格合法的 JSON 对象，不要包含 Markdown 以外的多余解释。"
    )

    answer_section = student_text or "（无文本作答）"
    if handwriting_transcript:
        answer_section += f"\n\n【手写演算图片 Vision 识别内容】：\n{handwriting_transcript}"

    rubric_json = json.dumps(rubric, ensure_ascii=False)
    std_json = json.dumps(item.get("standard_answer"), ensure_ascii=False)
    kind_desc = "填空题（语义等价复核）" if is_fill_blank else ("编程题（静态代码按点评审，不执行代码）" if is_programming else "主观/计算/综合题")

    user_prompt = f"""请批改以下{kind_desc}，并严格返回 JSON：

- 题型：{q_type}
- 满分：{max_score}
- 题干：{item.get('stem') or ''}
- 标准答案：{std_json}
- 答案解析：{item.get('analysis') or ''}
- 结构化得分点：{rubric_json}
- 学生作答：{answer_section}

请严格按以下 JSON Schema 返回（分值保留 0.5 步长，rubric_results 长度与结构化得分点一一对应）：
{{
  "suggested_score": 0.0,
  "confidence": 0.85,
  "needs_manual_review": false,
  "rubric_results": [
    {{"point": "得分点名称", "max_score": 2.0, "earned_score": 2.0, "status": "HIT|PARTIAL|MISS", "comment": "简明评语"}}
  ],
  "hit_points": ["命中的要点"],
  "missing_points": ["缺失或错误要点"],
  "deduction_reason": "失分原因说明（满分则填无扣分）",
  "overall_feedback": "面向学生的学习改进建议"
}}"""

    body: dict[str, Any] = {
        "model": chat_provider.litellm_model,
        "messages": [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ],
        "temperature": 0.1,
    }
    if chat_provider.api_base:
        body["api_base"] = chat_provider.api_base
    if chat_provider.api_key:
        body["api_key"] = chat_provider.api_key
    if (
        chat_provider.supports_reasoning_effort
        and reasoning_effort
        and reasoning_effort.lower() in VALID_REASONING_EFFORTS
    ):
        body["reasoning_effort"] = reasoning_effort.lower()

    url = f"{settings.litellm_base_url.rstrip('/')}/v1/chat/completions"
    headers = {
        "Authorization": f"Bearer {settings.litellm_master_key}",
        "Content-Type": "application/json",
    }
    async with httpx.AsyncClient(timeout=60.0, trust_env=False) as client:
        resp = await client.post(url, headers=headers, json=body)
        resp.raise_for_status()
        data = resp.json()

    choices = data.get("choices") or []
    raw_content = str((choices[0].get("message") or {}).get("content") or "") if choices else ""
    parsed = _extract_json_object(raw_content)
    usage = data.get("usage") or {}
    return parsed, {
        "prompt_tokens": int(usage.get("prompt_tokens") or 0),
        "completion_tokens": int(usage.get("completion_tokens") or 0),
        "total_tokens": int(usage.get("total_tokens") or 0),
    }


async def grade_exam_items(
    items: list[dict[str, Any]],
    chat_provider: ChatProviderRuntime | None = None,
    vision_provider: ProviderRuntime | None = None,
    reasoning_effort: str | None = None,
) -> dict[str, Any]:
    """批量批改主观题与可选填空语义复核题（无状态工具函数，ADR-010）。"""
    start = time.perf_counter()
    results: list[dict[str, Any]] = []
    total_usage = {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0}

    for item in items:
        qid = str(item.get("question_id") or "")
        q_type = str(item.get("question_type") or "SHORT_ANSWER").upper()
        max_score = float(item.get("max_score") or 5.0)
        std_answer = item.get("standard_answer")
        rubric = _normalize_input_rubric(item.get("scoring_rubric"), max_score, std_answer)
        student_text = _format_answer_text(item.get("user_answer"))
        hw_key = str(item.get("handwriting_image_key") or "").strip()
        hw_bucket = str(item.get("minio_bucket") or "smlos-raw-files").strip()

        # 1. 完全未作答直接 0 分（不浪费模型 Token）
        if not student_text and not hw_key:
            results.append(
                {
                    "question_id": qid,
                    "question_type": q_type,
                    "suggested_score": 0.0,
                    "max_score": round(max_score, 1),
                    "is_correct": 0,
                    "confidence": 1.0,
                    "needs_manual_review": False,
                    "grader_mode": "EMPTY_ANSWER",
                    "rubric_results": [
                        {
                            "point": r["point"],
                            "max_score": round(float(r["score"]), 1),
                            "earned_score": 0.0,
                            "status": "MISS",
                            "comment": "未作答",
                        }
                        for r in rubric
                    ],
                    "hit_points": [],
                    "missing_points": [r["point"] for r in rubric],
                    "deduction_reason": "该题未填写作答内容，得 0 分。",
                    "overall_feedback": "建议回顾参考答案与对应知识点，重新完整作答。",
                    "handwriting_transcript": None,
                }
            )
            continue

        # 2. 若含手写演算图片，优先尝试 Vision 识别
        handwriting_transcript: str | None = None
        handwriting_unparsed = False
        grader_mode = "AI_RUBRIC"
        if hw_key:
            if vision_provider is not None:
                try:
                    handwriting_transcript, v_usage = await _transcribe_handwriting_via_vision(
                        hw_bucket, hw_key, vision_provider
                    )
                    for k in total_usage:
                        total_usage[k] += v_usage.get(k, 0)
                    if handwriting_transcript:
                        grader_mode = "AI_VISION_RUBRIC"
                    else:
                        handwriting_unparsed = True
                except Exception as exc:
                    logger.warning("Handwriting vision OCR failed for q=%s: %s", qid, exc)
                    handwriting_unparsed = True
            else:
                handwriting_unparsed = True

        # 3. 调用 Chat 模型执行结构化按点批改，异常或无模型时安全降级
        if chat_provider is None:
            results.append(
                _heuristic_fallback_grade(
                    qid,
                    q_type,
                    max_score,
                    rubric,
                    std_answer,
                    student_text + (" " + handwriting_transcript if handwriting_transcript else ""),
                    "尚未配置可用 AI 批改模型",
                    handwriting_unparsed,
                )
            )
            continue

        try:
            raw_obj, c_usage = await _call_litellm_grade_single(
                item=item,
                rubric=rubric,
                student_text=student_text,
                handwriting_transcript=handwriting_transcript,
                chat_provider=chat_provider,
                reasoning_effort=reasoning_effort,
            )
            for k in total_usage:
                total_usage[k] += c_usage.get(k, 0)
            results.append(
                _normalize_ai_grade_response(
                    raw_obj=raw_obj,
                    question_id=qid,
                    question_type=q_type,
                    max_score=max_score,
                    rubric=rubric,
                    grader_mode=grader_mode,
                    handwriting_unparsed=handwriting_unparsed,
                    handwriting_transcript=handwriting_transcript,
                )
            )
        except Exception as exc:
            logger.warning("AI grading failed for q=%s, falling back to heuristic: %s", qid, exc)
            results.append(
                _heuristic_fallback_grade(
                    qid,
                    q_type,
                    max_score,
                    rubric,
                    std_answer,
                    student_text + (" " + handwriting_transcript if handwriting_transcript else ""),
                    f"AI 批改模型调用异常（{str(exc)[:80]}）",
                    handwriting_unparsed,
                )
            )

    latency_ms = int((time.perf_counter() - start) * 1000)
    return {
        "results": results,
        "usage": total_usage,
        "latency_ms": latency_ms,
    }
