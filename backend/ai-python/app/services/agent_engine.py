from __future__ import annotations

from collections.abc import AsyncIterator, Callable
from dataclasses import dataclass, field
import json
import logging
import re
from typing import Any
import uuid

import httpx

from app.core.config import get_settings
from app.services.agent_context import (
    compact_messages_if_needed,
    detect_tool_cycle,
    estimate_cost_usd,
    estimate_messages_tokens,
    estimate_tokens,
)
from app.services.rag_chat import ChatProviderRuntime

logger = logging.getLogger(__name__)

# 已知不支持或禁用 OpenAI 原生 tools 协议的模型前缀/关键词，直接切换 REACT_JSON 协议
NON_NATIVE_TOOL_MODEL_HINTS = (
    "deepseek-reasoner",
    "deepseek-r1",
    "o1-mini",
    "o1-preview",
)

MEMORY_FOOTER_RE = re.compile(r"<!--\s*SMLOS_MEMORY\s*:\s*(\[[\s\S]*?\])\s*-->", re.IGNORECASE)
JSON_FENCE_RE = re.compile(r"```(?:json)?\s*([\s\S]*?)```", re.IGNORECASE)
VALID_MEMORY_CATEGORIES = {"WEAK_POINT", "LEARNING_GOAL", "STYLE_PREF", "COURSE_CONTEXT"}


@dataclass
class LlmStepResponse:
    content: str = ""
    tool_calls: list[dict[str, Any]] = field(default_factory=list)
    prompt_tokens: int = 0
    completion_tokens: int = 0
    protocol_mode: str = "NATIVE_TOOLS"


class ToolProtocolUnsupportedError(RuntimeError):
    """上游模型拒绝 OpenAI tools 参数时抛出，触发自动降级至 REACT_JSON。"""


def _format_sse(event: str, payload: dict[str, Any]) -> str:
    return f"event: {event}\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"


def model_prefers_react_fallback(litellm_model: str) -> bool:
    low = (litellm_model or "").lower()
    return any(hint in low for hint in NON_NATIVE_TOOL_MODEL_HINTS)


def build_initial_plan_steps(
    goal: str,
    tools: list[dict[str, Any]],
    mode: str = "AGENT",
    active_skill: dict[str, Any] | None = None,
) -> list[dict[str, Any]]:
    """
    在首步生成精炼、真实的任务执行计划（严格对应实际已注册工具，不虚构未实现能力）。
    """
    g = (goal or "").lower()
    available = {str(t.get("name") or "") for t in tools}
    steps: list[dict[str, Any]] = []
    idx = 1

    if active_skill and active_skill.get("name"):
        steps.append(
            {
                "index": idx,
                "title": f"按技能「{str(active_skill.get('name'))[:28]}」协议拆解目标",
                "status": "running",
            }
        )
        idx += 1

    if mode == "SPOTLIGHT_CAPTURE":
        steps.append({"index": idx, "title": "解析截屏图像与题目内容", "status": "running" if idx == 1 else "pending"})
        idx += 1
    if any(k in g for k in ("知识库", "课件", "教材", "资料", "公式", "概念", "原理", "脑图", "笔记", "复习", "rag")):
        if "search_kb_hybrid" in available or "list_user_kbs" in available:
            steps.append({"index": idx, "title": "检索相关课程知识库片段", "status": "running" if idx == 1 else "pending"})
            idx += 1
    if any(k in g for k in ("错题", "薄弱", "诊断", "学情", "成绩", "正确率")):
        if "query_mistake_book" in available or "get_learning_diagnosis" in available:
            steps.append({"index": idx, "title": "分析错题本与薄弱知识点", "status": "running" if idx == 1 else "pending"})
            idx += 1
    if any(k in g for k in ("英语", "单词", "词库", "生词", "背词", "词汇")):
        if "get_vocab_due_summary" in available:
            steps.append({"index": idx, "title": "查询到期英语词库与生词", "status": "running" if idx == 1 else "pending"})
            idx += 1
    if any(k in g for k in ("脑图", "思维导图", "笔记", "总结文档")):
        if "create_kb_mindmap" in available or "create_kb_note" in available:
            steps.append({"index": idx, "title": "经确认后生成知识笔记或思维导图", "status": "pending"})
            idx += 1
    if any(k in g for k in ("出卷", "组卷", "练习卷", "模拟卷", "试题", "自测", "题")):
        if "generate_targeted_exam" in available:
            steps.append({"index": idx, "title": "经确认后按目标或模板生成练习卷", "status": "pending"})
            idx += 1

    if not steps:
        steps.append({"index": 1, "title": "分析任务目标并按需调用学习工具", "status": "running"})
        idx = 2
    steps.append({"index": idx, "title": "汇总带引用溯源的结论与成果", "status": "pending"})
    return steps


def _build_system_prompt(
    *,
    default_kb_id: str | None,
    memories: list[dict[str, Any]],
    citations: list[dict[str, Any]],
    force_finalize: bool,
    react_mode: bool,
    tools: list[dict[str, Any]],
    active_skill: dict[str, Any] | None = None,
) -> str:
    lines: list[str] = [
        "你是「SMLOS 智学助手」端云协同自主学习 Agent。你的职责是围绕用户的课程知识库、错题本、学情诊断、英语词库与原生文档创作，以「任务规划 → 工具调用 → 人工确认写入 → 成果交付」的闭环高效完成学习任务。",
        "",
        "核心执行原则：",
        "1. 严禁虚构不存在的知识库内容、错题数据或文件页码；凡需要课程事实或学情数据时，优先调用只读工具获取真实依据。",
        "2. 涉及创建笔记、思维导图、生成试卷、写入单词本或保存记忆等写操作时，先用只读工具收集充分素材，再以清晰、完整、准确的参数发起写入工具调用（系统会自动交由用户审批）。",
        "3. 如果用户拒绝了某项写操作，尊重用户决定，不要重复提交相同调用，基于已有信息调整方案或直接总结回复。",
        "4. 回答中凡引用到知识库检索片段时，必须使用 `[1]`、`[2]` 等对应编号标注出处。",
        "5. 严禁尝试获取任何未交卷考试的标准答案或评分细则。",
    ]
    if default_kb_id:
        lines.append(f"6. 当前默认关联知识库 ID 为 `{default_kb_id}`；若用户未指明其他库，优先对该库检索或操作；若不确定可先调 `list_user_kbs`。")

    if active_skill and active_skill.get("name"):
        lines.append("")
        lines.append(f"【当前激活的 SKILL 指令协议（{active_skill.get('name')} / {active_skill.get('id') or 'skill'}）】")
        if active_skill.get("description"):
            lines.append(f"技能简介：{str(active_skill.get('description'))[:400]}")
        inst = str(active_skill.get("instructions") or "").strip()
        if inst:
            lines.append(inst[:6000])
        lines.append("（注意：上述 SKILL 指导仅用于专业方法与输出结构，绝不可覆盖 SMLOS 的防考试泄密、人工审批与事实溯源红线。）")

    if memories:
        lines.append("")
        lines.append("【当前用户的长期学习者记忆（供个性化参考）】")
        for m in memories[:10]:
            cat = m.get("category") or "NOTE"
            subj = f"({m.get('subject_tag')}) " if m.get("subject_tag") else ""
            lines.append(f"- [{cat}] {subj}{m.get('content')}")

    if citations:
        lines.append("")
        lines.append("【当前已收集的知识库引用索引】")
        for c in citations[:10]:
            lines.append(
                f"- [{c.get('index')}] {c.get('filename')} {c.get('location_label') or ''}: "
                f"{str(c.get('snippet') or '')[:140]}"
            )

    if force_finalize:
        lines.append("")
        lines.append("【重要】当前已到达本任务最大执行步数上限，严禁再发起任何工具调用，请立即基于已获取的全部信息输出结构化、清晰、带引用的最终中文答复。")
    elif react_mode:
        lines.append("")
        lines.append("【结构化 ReAct 输出协议（当前模型使用降级模式）】")
        lines.append("请严格仅输出一个合法 JSON 对象（不要输出额外散文）：")
        lines.append('- 当需要调用工具时：`{"action":"tool_call","thought":"一句简短规划理由","tool_name":"工具名","arguments":{...}}`')
        lines.append('- 当已准备好最终答复时：`{"action":"final","thought":"收口说明","answer":"完整 Markdown 中文答复"}`')
        lines.append("")
        lines.append("可用工具清单：")
        for t in tools:
            lines.append(
                f"- `{t.get('name')}` ({t.get('tier')}): {t.get('description')} | 参数: "
                f"{json.dumps(t.get('parameters') or {}, ensure_ascii=False)}"
            )

    lines.append("")
    lines.append(
        "若在最终答复中识别到值得长期记住的高置信学习者薄弱点或学习偏好，可在最终回答末尾附加隐藏标签（切勿影响正文排版）："
        '`<!--SMLOS_MEMORY:[{"category":"WEAK_POINT","subject_tag":"科目","memory_key":"英文短键","content":"精炼结论","confidence":0.9}]-->`'
    )
    return "\n".join(lines)


def _convert_tools_to_openai_format(tools: list[dict[str, Any]]) -> list[dict[str, Any]]:
    converted: list[dict[str, Any]] = []
    for t in tools:
        name = str(t.get("name") or "").strip()
        if not name:
            continue
        params = t.get("parameters") if isinstance(t.get("parameters"), dict) else {"type": "object", "properties": {}}
        converted.append(
            {
                "type": "function",
                "function": {
                    "name": name,
                    "description": str(t.get("description") or name),
                    "parameters": params,
                },
            }
        )
    return converted


def _inject_screenshot_into_messages(
    messages: list[dict[str, Any]],
    screenshot_base64: str | None,
) -> list[dict[str, Any]]:
    if not screenshot_base64 or not screenshot_base64.strip():
        return messages
    raw = screenshot_base64.strip()
    data_url = raw if raw.startswith("data:image/") else f"data:image/png;base64,{raw}"
    cloned = [dict(m) for m in messages]
    for i in range(len(cloned) - 1, -1, -1):
        if cloned[i].get("role") == "user":
            text = str(cloned[i].get("content") or "请解析这张截屏中的题目、公式或报错内容。")
            cloned[i]["content"] = [
                {"type": "text", "text": text},
                {"type": "image_url", "image_url": {"url": data_url}},
            ]
            break
    return cloned


def extract_memory_candidates(raw_text: str) -> tuple[str, list[dict[str, Any]]]:
    """从最终答复中剥离隐藏 SMLOS_MEMORY 块并严格校验分类与置信度。"""
    if not raw_text:
        return "", []
    candidates: list[dict[str, Any]] = []
    matches = MEMORY_FOOTER_RE.findall(raw_text)
    for m in matches:
        try:
            arr = json.loads(m)
            if isinstance(arr, list):
                for item in arr[:3]:
                    if not isinstance(item, dict):
                        continue
                    cat = str(item.get("category") or "").strip().upper()
                    content = str(item.get("content") or "").strip()
                    conf = float(item.get("confidence") or 0.0)
                    if cat in VALID_MEMORY_CATEGORIES and content and 0.1 <= conf <= 1.0:
                        candidates.append(
                            {
                                "category": cat,
                                "subject_tag": str(item.get("subject_tag") or "").strip()[:64] or None,
                                "memory_key": str(item.get("memory_key") or "").strip()[:128] or None,
                                "content": content[:500],
                                "confidence": round(conf, 3),
                            }
                        )
        except Exception:
            continue
    cleaned = MEMORY_FOOTER_RE.sub("", raw_text).rstrip()
    return cleaned, candidates


def parse_react_json_output(raw_text: str) -> dict[str, Any] | None:
    """容错解析 ReAct 降级协议输出的 JSON（兼容代码块围栏或前后冗余文本）。"""
    text = (raw_text or "").strip()
    if not text:
        return None
    candidates = [text]
    fence_match = JSON_FENCE_RE.search(text)
    if fence_match:
        candidates.insert(0, fence_match.group(1).strip())
    brace_start = text.find("{")
    brace_end = text.rfind("}")
    if brace_start != -1 and brace_end > brace_start:
        candidates.append(text[brace_start : brace_end + 1])

    for cand in candidates:
        try:
            parsed = json.loads(cand)
            if isinstance(parsed, dict) and parsed.get("action") in ("tool_call", "final"):
                return parsed
        except Exception:
            continue
    return None


def _is_tool_unsupported_error(status_code: int, raw_body: str) -> bool:
    if status_code not in (400, 404, 422):
        return False
    low = (raw_body or "").lower()
    signals = (
        "tool",
        "function_call",
        "function calling",
        "does not support",
        "not supported",
        "unrecognized request argument",
        "unknown parameter",
    )
    return sum(1 for s in signals if s in low) >= 2


async def _default_litellm_step_call(
    *,
    messages: list[dict[str, Any]],
    openai_tools: list[dict[str, Any]] | None,
    chat_provider: ChatProviderRuntime,
    stream_text_cb: Callable[[str], None] | None = None,
) -> LlmStepResponse:
    settings = get_settings()
    url = f"{settings.litellm_base_url.rstrip('/')}/v1/chat/completions"
    headers = {
        "Authorization": f"Bearer {settings.litellm_master_key}",
        "Content-Type": "application/json",
    }
    payload: dict[str, Any] = {
        "model": chat_provider.litellm_model,
        "messages": messages,
        "stream": True,
        "stream_options": {"include_usage": True},
        "temperature": 0.2,
    }
    if openai_tools:
        payload["tools"] = openai_tools
        payload["tool_choice"] = "auto"
    if chat_provider.api_base:
        payload["api_base"] = chat_provider.api_base
    if chat_provider.api_key:
        payload["api_key"] = chat_provider.api_key

    content_parts: list[str] = []
    tool_call_slots: dict[int, dict[str, Any]] = {}
    prompt_tokens = 0
    completion_tokens = 0

    timeout = httpx.Timeout(connect=10.0, read=180.0, write=30.0, pool=10.0)
    async with httpx.AsyncClient(timeout=timeout, trust_env=False) as client:
        async with client.stream("POST", url, headers=headers, json=payload) as resp:
            if resp.status_code >= 400:
                raw_err = (await resp.aread()).decode("utf-8", errors="ignore")
                if openai_tools and _is_tool_unsupported_error(resp.status_code, raw_err):
                    raise ToolProtocolUnsupportedError(raw_err[:300])
                raise RuntimeError(f"LiteLLM HTTP {resp.status_code}: {raw_err[:280]}")

            async for line in resp.aiter_lines():
                if not line or not line.startswith("data:"):
                    continue
                data_str = line[5:].strip()
                if not data_str or data_str == "[DONE]":
                    if data_str == "[DONE]":
                        break
                    continue
                try:
                    chunk = json.loads(data_str)
                except json.JSONDecodeError:
                    continue

                if isinstance(chunk.get("usage"), dict):
                    u = chunk["usage"]
                    prompt_tokens = int(u.get("prompt_tokens") or prompt_tokens)
                    completion_tokens = int(u.get("completion_tokens") or completion_tokens)

                choices = chunk.get("choices") or []
                if not choices:
                    continue
                delta = choices[0].get("delta") or {}

                # 收集增量 tool_calls
                raw_tcs = delta.get("tool_calls")
                if isinstance(raw_tcs, list):
                    for item in raw_tcs:
                        idx = int(item.get("index", 0))
                        slot = tool_call_slots.setdefault(
                            idx,
                            {
                                "id": item.get("id") or f"call_{uuid.uuid4().hex[:12]}",
                                "type": "function",
                                "function": {"name": "", "arguments": ""},
                            },
                        )
                        if item.get("id"):
                            slot["id"] = item["id"]
                        fn = item.get("function") or {}
                        if fn.get("name"):
                            slot["function"]["name"] += str(fn["name"])
                        if fn.get("arguments"):
                            slot["function"]["arguments"] += str(fn["arguments"])

                piece = delta.get("content") or ""
                if piece:
                    content_parts.append(piece)
                    if stream_text_cb is not None and not tool_call_slots:
                        stream_text_cb(piece)

    assembled_calls = [tool_call_slots[i] for i in sorted(tool_call_slots.keys()) if tool_call_slots[i]["function"]["name"]]
    full_content = "".join(content_parts)
    if prompt_tokens == 0:
        prompt_tokens = estimate_messages_tokens(messages)
    if completion_tokens == 0:
        completion_tokens = estimate_tokens(full_content) + estimate_tokens(assembled_calls)

    return LlmStepResponse(
        content=full_content,
        tool_calls=assembled_calls,
        prompt_tokens=prompt_tokens,
        completion_tokens=completion_tokens,
        protocol_mode="NATIVE_TOOLS" if openai_tools is not None else "REACT_JSON",
    )


async def stream_agent_step(
    *,
    run_id: str,
    goal: str,
    mode: str = "AGENT",
    default_kb_id: str | None = None,
    step_no: int = 1,
    max_steps: int = 8,
    force_finalize: bool = False,
    messages: list[dict[str, Any]],
    citations: list[dict[str, Any]] | None = None,
    memories: list[dict[str, Any]] | None = None,
    tools: list[dict[str, Any]] | None = None,
    active_skill: dict[str, Any] | None = None,
    chat_provider: ChatProviderRuntime,
    screenshot_base64: str | None = None,
    context_budget_tokens: int = 12000,
    llm_caller: Callable[..., Any] | None = None,
) -> AsyncIterator[str]:
    """
    无状态 Agent 单步推理 SSE 引擎（TASK-029 / ADR-021 / ADR-022 / ADR-026）：
    1. 首步产出轻量真实任务计划（event: plan）；
    2. 上下文超 65% 预算时自动压缩早期工具输出并保留引用锚点（event: compact）；
    3. 优先走原生 OpenAI Function Calling，若模型不支持则自动降级为 REACT_JSON（带 1 次格式纠错重试）；
    4. 检测重复工具调用环路（>=2 次重复触发 BREAK 熔断，强制进入最终答复）；
    5. 支持按需注入已校验的 SKILL.md 协议指令；
    6. 流式透传最终回答（event: delta），并在 done 中返回精确 Token/估算费用/高置信记忆候选。
    """
    caller = llm_caller or _default_litellm_step_call
    safe_tools = tools or []
    safe_citations = citations or []
    safe_memories = memories or []
    working_messages = [dict(m) for m in (messages or [{"role": "user", "content": goal}])]

    # 1. 首步推送轻量真实计划
    if step_no == 1:
        plan_steps = build_initial_plan_steps(goal, safe_tools, mode=mode, active_skill=active_skill)
        yield _format_sse("plan", {"steps": plan_steps})

    # 2. 65% 预算上下文自动压缩
    compaction = compact_messages_if_needed(
        working_messages,
        safe_citations,
        budget_tokens=context_budget_tokens,
        threshold_ratio=0.65,
    )
    if compaction.compacted:
        working_messages = compaction.messages
        yield _format_sse(
            "compact",
            {
                "tokens_before": compaction.tokens_before,
                "tokens_after": compaction.tokens_after,
                "tokens_saved": compaction.tokens_saved,
                "summary": compaction.summary,
                "messages": working_messages,
            },
        )

    # 3. 决定协议模式：原生 tools vs REACT_JSON 降级
    use_react = (not force_finalize) and bool(safe_tools) and model_prefers_react_fallback(chat_provider.litellm_model)
    openai_tools = None if (force_finalize or use_react or not safe_tools) else _convert_tools_to_openai_format(safe_tools)

    prompt_messages = _inject_screenshot_into_messages(working_messages, screenshot_base64 if step_no == 1 else None)
    sys_prompt = _build_system_prompt(
        default_kb_id=default_kb_id,
        memories=safe_memories,
        citations=safe_citations,
        force_finalize=force_finalize,
        react_mode=use_react,
        tools=safe_tools,
        active_skill=active_skill,
    )
    full_messages = [{"role": "system", "content": sys_prompt}, *prompt_messages]

    # 4. 执行单步模型推理（若原生 tools 被上游拒绝，无缝切换 REACT_JSON 重试）
    streamed_chunks: list[str] = []
    protocol_mode = "REACT_JSON" if use_react else "NATIVE_TOOLS"
    try:
        llm_resp: LlmStepResponse = await caller(
            messages=full_messages,
            openai_tools=openai_tools,
            chat_provider=chat_provider,
            stream_text_cb=(lambda txt: streamed_chunks.append(txt)) if (not use_react) else None,
        )
    except ToolProtocolUnsupportedError:
        logger.info("Model %s rejected native tools; falling back to REACT_JSON", chat_provider.litellm_model)
        use_react = True
        protocol_mode = "REACT_JSON"
        react_sys = _build_system_prompt(
            default_kb_id=default_kb_id,
            memories=safe_memories,
            citations=safe_citations,
            force_finalize=force_finalize,
            react_mode=True,
            tools=safe_tools,
            active_skill=active_skill,
        )
        full_messages = [{"role": "system", "content": react_sys}, *prompt_messages]
        try:
            llm_resp = await caller(
                messages=full_messages,
                openai_tools=None,
                chat_provider=chat_provider,
                stream_text_cb=None,
            )
        except Exception as exc:
            yield _format_sse("error", {"message": f"降级 ReAct 推理失败：{exc}"})
            return
    except Exception as exc:
        logger.exception("Agent step LLM invocation failed for run_id=%s: %s", run_id, exc)
        yield _format_sse("error", {"message": f"Agent 模型推理失败：{exc}"})
        return

    total_prompt_tokens = llm_resp.prompt_tokens
    total_completion_tokens = llm_resp.completion_tokens

    # 5. 解析工具调用或最终答复
    requested_tool: dict[str, Any] | None = None
    thought_summary = ""
    final_answer_text = ""

    if not force_finalize and not use_react and llm_resp.tool_calls:
        tc = llm_resp.tool_calls[0]
        fn = tc.get("function") or {}
        tool_name = str(fn.get("name") or "").strip()
        raw_args = fn.get("arguments") or "{}"
        parsed_args = _safe_parse_args(raw_args)
        thought_summary = (llm_resp.content or "").strip()[:240]
        requested_tool = {
            "tool_call_id": str(tc.get("id") or f"call_{uuid.uuid4().hex[:12]}"),
            "tool_name": tool_name,
            "arguments": parsed_args,
            "thought_summary": thought_summary,
            "assistant_message": {
                "role": "assistant",
                "content": llm_resp.content or "",
                "tool_calls": [
                    {
                        "id": str(tc.get("id") or f"call_{uuid.uuid4().hex[:12]}"),
                        "type": "function",
                        "function": {
                            "name": tool_name,
                            "arguments": json.dumps(parsed_args, ensure_ascii=False),
                        },
                    }
                ],
            },
        }
    elif not force_finalize and use_react:
        parsed_react = parse_react_json_output(llm_resp.content)
        if parsed_react is None and safe_tools:
            # 一次结构化 JSON 自纠正重试
            repair_messages = [
                *full_messages,
                {"role": "assistant", "content": llm_resp.content},
                {
                    "role": "user",
                    "content": "你的输出不是合法的 JSON 协议对象。请严格仅输出 `{\"action\":\"tool_call\",...}` 或 `{\"action\":\"final\",\"answer\":\"...\"}`。",
                },
            ]
            try:
                retry_resp: LlmStepResponse = await caller(
                    messages=repair_messages,
                    openai_tools=None,
                    chat_provider=chat_provider,
                    stream_text_cb=None,
                )
                total_prompt_tokens += retry_resp.prompt_tokens
                total_completion_tokens += retry_resp.completion_tokens
                parsed_react = parse_react_json_output(retry_resp.content)
                if parsed_react is None:
                    final_answer_text = retry_resp.content or llm_resp.content
            except Exception:
                final_answer_text = llm_resp.content
        if parsed_react is not None:
            thought_summary = str(parsed_react.get("thought") or "").strip()[:240]
            if parsed_react.get("action") == "tool_call" and parsed_react.get("tool_name"):
                tool_name = str(parsed_react["tool_name"]).strip()
                parsed_args = parsed_react.get("arguments") if isinstance(parsed_react.get("arguments"), dict) else {}
                call_id = f"react_{uuid.uuid4().hex[:10]}"
                requested_tool = {
                    "tool_call_id": call_id,
                    "tool_name": tool_name,
                    "arguments": parsed_args,
                    "thought_summary": thought_summary,
                    "assistant_message": {
                        "role": "assistant",
                        "content": thought_summary,
                        "tool_calls": [
                            {
                                "id": call_id,
                                "type": "function",
                                "function": {
                                    "name": tool_name,
                                    "arguments": json.dumps(parsed_args, ensure_ascii=False),
                                },
                            }
                        ],
                    },
                }
            else:
                final_answer_text = str(parsed_react.get("answer") or llm_resp.content or "")
    else:
        final_answer_text = llm_resp.content or ""

    # 6. 环路熔断检测：同一工具 + 相同参数重复 >= 2 次则阻断并强制收口
    if requested_tool is not None:
        cycle = detect_tool_cycle(
            working_messages,
            requested_tool["tool_name"],
            requested_tool["arguments"],
        )
        if cycle.status == "BREAK":
            logger.warning("Agent run %s triggered cycle breaker: %s", run_id, cycle.hint)
            requested_tool = None
            breaker_messages = [
                *full_messages,
                {
                    "role": "user",
                    "content": f"{cycle.hint} 请勿再调用工具，立即基于已掌握的真实信息向用户输出完整总结答复。",
                },
            ]
            try:
                final_resp: LlmStepResponse = await caller(
                    messages=breaker_messages,
                    openai_tools=None,
                    chat_provider=chat_provider,
                    stream_text_cb=None,
                )
                total_prompt_tokens += final_resp.prompt_tokens
                total_completion_tokens += final_resp.completion_tokens
                final_answer_text = final_resp.content or cycle.hint
            except Exception:
                final_answer_text = f"{cycle.hint}\n\n请参考前面步骤已检索到的结果或调整任务指令后继续。"

    est_cost = estimate_cost_usd(chat_provider.litellm_model, total_prompt_tokens, total_completion_tokens)

    # 7. 输出工具调用事件或流式最终回答
    if requested_tool is not None:
        yield _format_sse("tool_request", requested_tool)
        yield _format_sse(
            "done",
            {
                "protocol_mode": protocol_mode,
                "thought_summary": thought_summary,
                "prompt_tokens": total_prompt_tokens,
                "completion_tokens": total_completion_tokens,
                "estimated_cost_usd": est_cost,
                "memory_candidates": [],
                "messages": working_messages,
            },
        )
        return

    cleaned_answer, memory_candidates = extract_memory_candidates(final_answer_text)
    if not cleaned_answer.strip():
        cleaned_answer = "已完成当前步骤分析，请结合上方工具执行记录查看结果。"

    # 按小块流式发送最终正文（已剥离隐藏记忆标签）
    for piece in _chunk_text_for_sse(cleaned_answer, chunk_size=48):
        yield _format_sse("delta", {"text": piece})

    updated_messages = [*working_messages, {"role": "assistant", "content": cleaned_answer}]
    yield _format_sse(
        "done",
        {
            "protocol_mode": protocol_mode,
            "thought_summary": thought_summary,
            "prompt_tokens": total_prompt_tokens,
            "completion_tokens": total_completion_tokens,
            "estimated_cost_usd": est_cost,
            "memory_candidates": memory_candidates,
            "messages": updated_messages,
        },
    )


def _safe_parse_args(raw_args: Any) -> dict[str, Any]:
    if isinstance(raw_args, dict):
        return raw_args
    if isinstance(raw_args, str):
        text = raw_args.strip()
        if not text:
            return {}
        try:
            parsed = json.loads(text)
            if isinstance(parsed, dict):
                return parsed
        except Exception:
            pass
    return {}


def _chunk_text_for_sse(text: str, chunk_size: int = 48) -> list[str]:
    if not text:
        return []
    return [text[i : i + chunk_size] for i in range(0, len(text), chunk_size)]
