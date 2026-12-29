from __future__ import annotations

from dataclasses import dataclass
import hashlib
import json
import re
from typing import Any

# 主流模型公开参考单价（USD / 1M tokens: input, output）；未命中型号一律返回 0.0 不编造
MODEL_PRICING_USD_PER_1M: dict[str, tuple[float, float]] = {
    "deepseek-chat": (0.27, 1.10),
    "deepseek-reasoner": (0.55, 2.19),
    "gpt-4o": (2.50, 10.00),
    "gpt-4o-mini": (0.15, 0.60),
    "gpt-4.1": (2.00, 8.00),
    "gpt-4.1-mini": (0.40, 1.60),
    "claude-3-5-sonnet": (3.00, 15.00),
    "claude-3-7-sonnet": (3.00, 15.00),
    "gemini-2.5-flash": (0.15, 0.60),
    "gemini-2.5-pro": (1.25, 10.00),
    "qwen-plus": (0.11, 0.28),
    "qwen-max": (0.33, 1.32),
    "qwen-turbo": (0.04, 0.08),
    "glm-4-plus": (0.70, 0.70),
}

CJK_RE = re.compile(r"[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]")


@dataclass(frozen=True)
class CompactionResult:
    compacted: bool
    messages: list[dict[str, Any]]
    tokens_before: int
    tokens_after: int
    tokens_saved: int
    summary: str


@dataclass(frozen=True)
class CycleCheckResult:
    status: str  # OK | WARN | BREAK
    repeat_count: int
    fingerprint: str
    hint: str = ""


def estimate_tokens(value: Any) -> int:
    """中英双语轻量 Token 估算（中文约 1.6 token/字，英文/符号约 1 token/3.8 字符）。"""
    if value is None:
        return 0
    if isinstance(value, str):
        text = value
    else:
        try:
            text = json.dumps(value, ensure_ascii=False)
        except Exception:
            text = str(value)
    if not text:
        return 0
    cjk_count = len(CJK_RE.findall(text))
    other_count = max(0, len(text) - cjk_count)
    return max(1, int(cjk_count * 1.6 + other_count / 3.8))


def estimate_messages_tokens(messages: list[dict[str, Any]]) -> int:
    total = 0
    for msg in messages:
        total += 6  # role / message framing overhead
        content = msg.get("content")
        if isinstance(content, list):
            for part in content:
                if isinstance(part, dict):
                    if part.get("type") == "text":
                        total += estimate_tokens(part.get("text") or "")
                    elif part.get("type") == "image_url":
                        total += 768  # conservative image tile estimate
        else:
            total += estimate_tokens(content)
        if msg.get("tool_calls"):
            total += estimate_tokens(msg.get("tool_calls"))
    return total


def estimate_cost_usd(litellm_model: str, prompt_tokens: int, completion_tokens: int) -> float:
    """按常见公开参考价估算单步费用（未收录或本地模型返回 0.0）。"""
    model_low = (litellm_model or "").lower()
    if "/" in model_low:
        model_low = model_low.split("/", 1)[1]
    for key, (in_price, out_price) in MODEL_PRICING_USD_PER_1M.items():
        if key in model_low:
            cost = (max(0, prompt_tokens) * in_price + max(0, completion_tokens) * out_price) / 1_000_000.0
            return round(cost, 6)
    return 0.0


def prune_tool_output(content: str, max_chars: int = 1800) -> tuple[str, int]:
    """结构化裁剪超长工具输出：保留核心 ID、引用页码与错误字段，截断冗长正文。"""
    raw = content or ""
    if len(raw) <= max_chars:
        return raw, 0
    before_tokens = estimate_tokens(raw)
    try:
        parsed = json.loads(raw)
        pruned_obj = _prune_json_value(parsed, depth=0)
        compact_str = json.dumps(pruned_obj, ensure_ascii=False)
        if len(compact_str) > max_chars:
            compact_str = compact_str[: max_chars - 24] + "...(pruned_for_budget)"
    except Exception:
        compact_str = raw[: max_chars - 24] + "...(pruned_for_budget)"
    saved = max(0, before_tokens - estimate_tokens(compact_str))
    return compact_str, saved


def _prune_json_value(val: Any, depth: int) -> Any:
    if depth >= 4:
        return str(val)[:120]
    if isinstance(val, dict):
        out: dict[str, Any] = {}
        preserve_keys = {
            "kb_id", "kb_name", "node_id", "paper_id", "artifact_id", "book_id",
            "template_id", "target_route", "index", "filename", "page_no",
            "location_label", "section_title", "score", "status", "error", "total",
            "hit_count", "total_mistakes", "unmastered_count", "due_total",
        }
        for k, v in val.items():
            if k in preserve_keys:
                out[k] = v
            elif isinstance(v, str) and len(v) > 220:
                out[k] = v[:220] + "…"
            else:
                out[k] = _prune_json_value(v, depth + 1)
        return out
    if isinstance(val, list):
        capped = val[:6]
        return [_prune_json_value(item, depth + 1) for item in capped]
    return val


def compact_messages_if_needed(
    messages: list[dict[str, Any]],
    citations: list[dict[str, Any]] | None = None,
    *,
    budget_tokens: int = 12000,
    threshold_ratio: float = 0.65,
) -> CompactionResult:
    """
    当运行态上下文估算 Token 超过预算阈值（默认 65%）时触发自动压缩：
    1. 保留首条用户目标消息与最近 2 轮工具/助手交互；
    2. 将中间历史工具原始输出折叠为带实体 ID 与 [citation_index] 溯源锚点的事实摘要；
    3. 严禁丢弃引用索引或破坏 assistant(tool_calls) -> tool 配对。
    """
    tokens_before = estimate_messages_tokens(messages)
    threshold = int(budget_tokens * threshold_ratio)
    if tokens_before <= threshold or len(messages) <= 4:
        return CompactionResult(
            compacted=False,
            messages=messages,
            tokens_before=tokens_before,
            tokens_after=tokens_before,
            tokens_saved=0,
            summary="",
        )

    head = messages[:1]
    keep_tail_count = min(4, max(2, len(messages) - 2))
    # 确保 tail 不从裸 tool 消息开始（避免 OpenAI tools 协议校验报错）
    tail_start = len(messages) - keep_tail_count
    while tail_start > 1 and messages[tail_start].get("role") == "tool":
        tail_start -= 1
    middle = messages[1:tail_start]
    tail = messages[tail_start:]

    if not middle:
        # 若无可折叠中间段，退化为对现有 tool 输出做结构化裁剪
        pruned_msgs: list[dict[str, Any]] = []
        for m in messages:
            if m.get("role") == "tool" and isinstance(m.get("content"), str):
                pruned, _ = prune_tool_output(m["content"], max_chars=900)
                copied = dict(m)
                copied["content"] = pruned
                pruned_msgs.append(copied)
            else:
                pruned_msgs.append(m)
        tokens_after = estimate_messages_tokens(pruned_msgs)
        saved = max(0, tokens_before - tokens_after)
        return CompactionResult(
            compacted=saved > 0,
            messages=pruned_msgs,
            tokens_before=tokens_before,
            tokens_after=tokens_after,
            tokens_saved=saved,
            summary=f"已对工具输出执行结构化裁剪，节省约 {saved} Tokens" if saved > 0 else "",
        )

    digest_lines: list[str] = ["【历史执行摘要（上下文自动压缩，已保留关键实体 ID 与引用编号）】"]
    for idx, msg in enumerate(middle, start=1):
        role = str(msg.get("role") or "")
        if role == "tool":
            tool_name = str(msg.get("name") or "tool")
            pruned, _ = prune_tool_output(str(msg.get("content") or ""), max_chars=260)
            digest_lines.append(f"- 步骤记录 {idx} [{tool_name}]: {pruned}")
        elif role == "assistant":
            text = str(msg.get("content") or "").strip()
            if text:
                digest_lines.append(f"- 助手阶段结论: {text[:180]}")
        elif role == "user":
            text = str(msg.get("content") or "").strip()
            if text:
                digest_lines.append(f"- 用户补充: {text[:160]}")

    if citations:
        cit_refs = []
        for c in citations[:8]:
            c_idx = c.get("index")
            fname = c.get("filename") or "文档"
            loc = c.get("location_label") or (f"第{c.get('page_no')}页" if c.get("page_no") else "")
            cit_refs.append(f"[{c_idx}] {fname} {loc}".strip())
        if cit_refs:
            digest_lines.append("已保留引用锚点：" + "；".join(cit_refs))

    summary_msg = {"role": "user", "content": "\n".join(digest_lines)}
    # 同时对 tail 内超长工具报文做轻裁剪
    clean_tail: list[dict[str, Any]] = []
    for m in tail:
        if m.get("role") == "tool" and isinstance(m.get("content"), str) and len(m["content"]) > 1600:
            pruned, _ = prune_tool_output(m["content"], max_chars=1400)
            copied = dict(m)
            copied["content"] = pruned
            clean_tail.append(copied)
        else:
            clean_tail.append(m)

    compacted_messages = [*head, summary_msg, *clean_tail]
    tokens_after = estimate_messages_tokens(compacted_messages)
    saved = max(0, tokens_before - tokens_after)
    summary_text = (
        f"已折叠 {len(middle)} 条早期交互消息并保留全部引用锚点，"
        f"上下文由约 {tokens_before} Tokens 压缩至 {tokens_after} Tokens（节省 {saved} Tokens）。"
    )
    return CompactionResult(
        compacted=saved > 0,
        messages=compacted_messages,
        tokens_before=tokens_before,
        tokens_after=tokens_after,
        tokens_saved=saved,
        summary=summary_text,
    )


def compute_tool_call_fingerprint(tool_name: str, arguments: dict[str, Any] | None) -> str:
    canonical_args = json.dumps(arguments or {}, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    raw = f"{(tool_name or '').strip().lower()}::{canonical_args}"
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:16]


def detect_tool_cycle(
    messages: list[dict[str, Any]],
    candidate_tool_name: str,
    candidate_args: dict[str, Any] | None,
) -> CycleCheckResult:
    """
    重复调用环路检测：
    - 相同 (tool_name, canonical_args) 历史已出现 1 次 -> WARN（仍放行但注入警告）
    - 历史已出现 >= 2 次 -> BREAK（熔断，禁止死循环并强制总结收口）
    """
    target_fp = compute_tool_call_fingerprint(candidate_tool_name, candidate_args)
    repeat_count = 0
    for msg in messages:
        if msg.get("role") != "assistant":
            continue
        tcs = msg.get("tool_calls")
        if not isinstance(tcs, list):
            continue
        for tc in tcs:
            fn = tc.get("function") if isinstance(tc, dict) else None
            if not isinstance(fn, dict):
                continue
            prev_name = str(fn.get("name") or "")
            raw_args = fn.get("arguments")
            if isinstance(raw_args, str):
                try:
                    prev_args = json.loads(raw_args)
                except Exception:
                    prev_args = {}
            elif isinstance(raw_args, dict):
                prev_args = raw_args
            else:
                prev_args = {}
            if compute_tool_call_fingerprint(prev_name, prev_args) == target_fp:
                repeat_count += 1

    if repeat_count >= 2:
        return CycleCheckResult(
            status="BREAK",
            repeat_count=repeat_count,
            fingerprint=target_fp,
            hint=f"检测到工具 {candidate_tool_name} 使用相同参数连续重复调用超过 2 次，已触发环路熔断。",
        )
    if repeat_count == 1:
        return CycleCheckResult(
            status="WARN",
            repeat_count=repeat_count,
            fingerprint=target_fp,
            hint=f"工具 {candidate_tool_name} 曾以相同参数调用过，请勿重复拉取相同数据。",
        )
    return CycleCheckResult(status="OK", repeat_count=0, fingerprint=target_fp)
