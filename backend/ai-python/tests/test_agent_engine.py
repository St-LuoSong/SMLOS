from __future__ import annotations

import json
from typing import Any

from fastapi.testclient import TestClient
import pytest

from app.core.config import get_settings
from app.main import app
from app.services.agent_context import (
    compact_messages_if_needed,
    detect_tool_cycle,
    estimate_cost_usd,
)
from app.services.agent_engine import (
    LlmStepResponse,
    ToolProtocolUnsupportedError,
    extract_memory_candidates,
    model_prefers_react_fallback,
    parse_react_json_output,
    stream_agent_step,
)
from app.services.rag_chat import ChatProviderRuntime


def _parse_sse_events(chunks: list[str]) -> list[tuple[str, dict[str, Any]]]:
    events: list[tuple[str, dict[str, Any]]] = []
    for raw in chunks:
        ev = "message"
        data_lines: list[str] = []
        for line in raw.splitlines():
            if line.startswith("event:"):
                ev = line[6:].strip()
            elif line.startswith("data:"):
                data_lines.append(line[5:].strip())
        if data_lines:
            events.append((ev, json.loads("\n".join(data_lines))))
    return events


def _sample_tools() -> list[dict[str, Any]]:
    return [
        {
            "name": "search_kb_hybrid",
            "description": "混合检索知识库",
            "tier": "TIER1_READ",
            "target": "SERVER",
            "parameters": {
                "type": "object",
                "properties": {"kb_id": {"type": "string"}, "query": {"type": "string"}},
                "required": ["kb_id", "query"],
            },
        },
        {
            "name": "create_kb_mindmap",
            "description": "创建思维导图",
            "tier": "TIER2_WRITE",
            "target": "SERVER",
            "parameters": {"type": "object", "properties": {"kb_id": {"type": "string"}, "title": {"type": "string"}}},
        },
    ]


def test_context_compaction_triggers_at_65_percent_and_preserves_citations() -> None:
    huge_payload = json.dumps({"kb_id": "10", "text": "反向传播链式法则推导细节 " * 320}, ensure_ascii=False)
    messages: list[dict[str, Any]] = [
        {"role": "user", "content": "帮我诊断机器学习错题并生成脑图"},
        {"role": "assistant", "content": "", "tool_calls": [{"id": "c1", "type": "function", "function": {"name": "search_kb_hybrid", "arguments": "{\"kb_id\":\"10\"}"}}]},
        {"role": "tool", "tool_call_id": "c1", "name": "search_kb_hybrid", "content": huge_payload},
        {"role": "assistant", "content": "", "tool_calls": [{"id": "c2", "type": "function", "function": {"name": "query_mistake_book", "arguments": "{}"}}]},
        {"role": "tool", "tool_call_id": "c2", "name": "query_mistake_book", "content": huge_payload},
        {"role": "assistant", "content": "", "tool_calls": [{"id": "c3", "type": "function", "function": {"name": "get_vocab_due_summary", "arguments": "{}"}}]},
        {"role": "tool", "tool_call_id": "c3", "name": "get_vocab_due_summary", "content": "{\"due_total\":6}"},
    ]
    citations = [{"index": 1, "filename": "机器学习第4章.pdf", "page_no": 42, "location_label": "第 42 页"}]

    res = compact_messages_if_needed(messages, citations, budget_tokens=3000, threshold_ratio=0.65)
    assert res.compacted is True
    assert res.tokens_saved > 500
    assert res.tokens_after < res.tokens_before
    # 首条目标保留，摘要保留引用锚点，且不从裸 tool 开始
    assert res.messages[0]["role"] == "user"
    assert "[1] 机器学习第4章.pdf" in res.messages[1]["content"]
    assert res.messages[2]["role"] != "tool"


def test_cycle_detector_warns_then_breaks_regardless_of_arg_key_order() -> None:
    history = [
        {
            "role": "assistant",
            "tool_calls": [
                {"id": "c1", "function": {"name": "search_kb_hybrid", "arguments": '{"query":"梯度","kb_id":"10"}'}}
            ],
        }
    ]
    c_warn = detect_tool_cycle(history, "search_kb_hybrid", {"kb_id": "10", "query": "梯度"})
    assert c_warn.status == "WARN"
    assert c_warn.repeat_count == 1

    history.append(
        {
            "role": "assistant",
            "tool_calls": [
                {"id": "c2", "function": {"name": "search_kb_hybrid", "arguments": '{"kb_id":"10","query":"梯度"}'}}
            ],
        }
    )
    c_break = detect_tool_cycle(history, "search_kb_hybrid", {"query": "梯度", "kb_id": "10"})
    assert c_break.status == "BREAK"
    assert c_break.repeat_count == 2


@pytest.mark.asyncio
async def test_native_tool_call_emits_plan_tool_request_and_cost() -> None:
    async def fake_caller(**kwargs: Any) -> LlmStepResponse:
        assert kwargs["openai_tools"] is not None
        return LlmStepResponse(
            content="先检索机器学习知识库中的链式法则章节。",
            tool_calls=[
                {
                    "id": "call_001",
                    "type": "function",
                    "function": {"name": "search_kb_hybrid", "arguments": '{"kb_id":"10","query":"链式法则"}'},
                }
            ],
            prompt_tokens=600,
            completion_tokens=120,
            protocol_mode="NATIVE_TOOLS",
        )

    chunks = [
        c
        async for c in stream_agent_step(
            run_id="9001",
            goal="梳理《机器学习》反向传播链式法则并生成思维导图",
            default_kb_id="10",
            step_no=1,
            messages=[{"role": "user", "content": "梳理《机器学习》反向传播链式法则并生成思维导图"}],
            tools=_sample_tools(),
            chat_provider=ChatProviderRuntime(litellm_model="deepseek/deepseek-chat"),
            llm_caller=fake_caller,
        )
    ]
    events = _parse_sse_events(chunks)
    event_names = [e[0] for e in events]
    assert event_names == ["plan", "tool_request", "done"]
    plan_steps = events[0][1]["steps"]
    assert len(plan_steps) >= 2
    tc_payload = events[1][1]
    assert tc_payload["tool_name"] == "search_kb_hybrid"
    assert tc_payload["arguments"] == {"kb_id": "10", "query": "链式法则"}
    assert tc_payload["assistant_message"]["role"] == "assistant"
    done_payload = events[2][1]
    assert done_payload["protocol_mode"] == "NATIVE_TOOLS"
    assert done_payload["estimated_cost_usd"] == estimate_cost_usd("deepseek/deepseek-chat", 600, 120)
    assert done_payload["estimated_cost_usd"] > 0


@pytest.mark.asyncio
async def test_auto_fallback_to_react_json_and_malformed_json_repair() -> None:
    call_idx = 0

    async def fake_caller(**kwargs: Any) -> LlmStepResponse:
        nonlocal call_idx
        call_idx += 1
        if call_idx == 1:
            assert kwargs["openai_tools"] is not None
            raise ToolProtocolUnsupportedError("Model does not support function calling tools")
        if call_idx == 2:
            # 首次降级返回不合法散文，触发自动纠错重试
            assert kwargs["openai_tools"] is None
            return LlmStepResponse(content="我先帮你查一下知识库", prompt_tokens=300, completion_tokens=30)
        # 第二次重试返回合法 fenced JSON
        return LlmStepResponse(
            content='```json\n{"action":"tool_call","thought":"调用混合检索","tool_name":"search_kb_hybrid","arguments":{"kb_id":"10","query":"正则化"}}\n```',
            prompt_tokens=350,
            completion_tokens=45,
        )

    chunks = [
        c
        async for c in stream_agent_step(
            run_id="9002",
            goal="解释 L1 和 L2 正则化区别",
            default_kb_id="10",
            step_no=2,
            messages=[{"role": "user", "content": "解释 L1 和 L2 正则化区别"}],
            tools=_sample_tools(),
            chat_provider=ChatProviderRuntime(litellm_model="openai/custom-local-model"),
            llm_caller=fake_caller,
        )
    ]
    events = _parse_sse_events(chunks)
    names = [e[0] for e in events]
    assert names == ["tool_request", "done"]
    assert events[0][1]["tool_name"] == "search_kb_hybrid"
    assert events[0][1]["arguments"] == {"kb_id": "10", "query": "正则化"}
    assert events[1][1]["protocol_mode"] == "REACT_JSON"
    assert events[1][1]["prompt_tokens"] == 650


@pytest.mark.asyncio
async def test_cycle_breaker_forces_final_answer_and_extracts_clean_memory() -> None:
    history = [
        {"role": "user", "content": "解释反向传播"},
        {"role": "assistant", "tool_calls": [{"id": "c1", "function": {"name": "search_kb_hybrid", "arguments": '{"kb_id":"10","query":"反向传播"}'}}]},
        {"role": "tool", "tool_call_id": "c1", "name": "search_kb_hybrid", "content": '{"hit_count":1}'},
        {"role": "assistant", "tool_calls": [{"id": "c2", "function": {"name": "search_kb_hybrid", "arguments": '{"kb_id":"10","query":"反向传播"}'}}]},
        {"role": "tool", "tool_call_id": "c2", "name": "search_kb_hybrid", "content": '{"hit_count":1}'},
    ]
    calls = 0

    async def fake_caller(**kwargs: Any) -> LlmStepResponse:
        nonlocal calls
        calls += 1
        if calls == 1:
            # 试图第 3 次重复调用相同工具与参数 -> 必须触发 BREAK 熔断
            return LlmStepResponse(
                tool_calls=[{"id": "c3", "type": "function", "function": {"name": "search_kb_hybrid", "arguments": '{"query":"反向传播","kb_id":"10"}'}}],
                prompt_tokens=400,
                completion_tokens=40,
            )
        return LlmStepResponse(
            content=(
                "反向传播本质上是多元复合函数的链式法则 [1]。\n"
                '<!--SMLOS_MEMORY:[{"category":"WEAK_POINT","subject_tag":"机器学习","memory_key":"backprop_chain","content":"反向传播链式法则易混淆","confidence":0.91}]-->'
            ),
            prompt_tokens=420,
            completion_tokens=80,
        )

    chunks = [
        c
        async for c in stream_agent_step(
            run_id="9003",
            goal="解释反向传播",
            default_kb_id="10",
            step_no=3,
            messages=history,
            tools=_sample_tools(),
            chat_provider=ChatProviderRuntime(litellm_model="deepseek/deepseek-chat"),
            llm_caller=fake_caller,
        )
    ]
    events = _parse_sse_events(chunks)
    assert all(ev != "tool_request" for ev, _ in events)
    full_text = "".join(data["text"] for ev, data in events if ev == "delta")
    assert "链式法则 [1]" in full_text
    assert "SMLOS_MEMORY" not in full_text
    done_data = [data for ev, data in events if ev == "done"][0]
    assert len(done_data["memory_candidates"]) == 1
    assert done_data["memory_candidates"][0]["memory_key"] == "backprop_chain"


def test_helper_parsers_and_deepseek_reasoner_routing() -> None:
    assert model_prefers_react_fallback("deepseek/deepseek-reasoner") is True
    assert model_prefers_react_fallback("deepseek/deepseek-chat") is False
    parsed = parse_react_json_output('思考完毕：{"action":"final","thought":"ok","answer":"结论"}')
    assert parsed is not None and parsed["action"] == "final"
    cleaned, mems = extract_memory_candidates(
        '正文内容<!--SMLOS_MEMORY:[{"category":"INVALID","content":"x","confidence":0.9},{"category":"STYLE_PREF","content":"先类比后公式","confidence":0.88}]-->'
    )
    assert cleaned == "正文内容"
    assert len(mems) == 1 and mems[0]["category"] == "STYLE_PREF"


def test_internal_agent_step_stream_endpoint_enforces_token_and_streams(monkeypatch: pytest.MonkeyPatch) -> None:
    client = TestClient(app)
    body = {
        "run_id": "999",
        "goal": "测试端点",
        "step_no": 1,
        "messages": [{"role": "user", "content": "测试端点"}],
        "tools": [],
        "chat_provider": {"litellm_model": "deepseek/deepseek-chat"},
    }
    # 无内部令牌必须 401
    unauth = client.post("/internal/v1/agent/step/stream", json=body)
    assert unauth.status_code == 401

    async def fake_stream(**kwargs: Any):
        yield 'event: delta\ndata: {"text":"OK"}\n\n'
        yield 'event: done\ndata: {"protocol_mode":"NATIVE_TOOLS","prompt_tokens":10,"completion_tokens":2}\n\n'

    monkeypatch.setattr("app.main.stream_agent_step", fake_stream)
    token = get_settings().smlos_internal_token
    resp = client.post(
        "/internal/v1/agent/step/stream",
        json=body,
        headers={"X-Internal-Token": token},
    )
    assert resp.status_code == 200
    assert "text/event-stream" in resp.headers.get("content-type", "")
    assert "event: delta" in resp.text and "event: done" in resp.text


@pytest.mark.asyncio
async def test_active_skill_protocol_injected_into_system_prompt_and_plan() -> None:
    captured_sys: list[str] = []

    async def fake_caller(**kwargs: Any) -> LlmStepResponse:
        msgs = kwargs["messages"]
        captured_sys.append(str(msgs[0]["content"]))
        return LlmStepResponse(content="已按论文精读 SKILL 完成拆解 [1]。", prompt_tokens=220, completion_tokens=30)

    chunks = [
        c
        async for c in stream_agent_step(
            run_id="9009",
            goal="帮我精读 Attention Is All You Need",
            step_no=1,
            messages=[{"role": "user", "content": "帮我精读 Attention Is All You Need"}],
            tools=_sample_tools(),
            active_skill={
                "id": "paper-precision-reader",
                "name": "论文精读拆解师",
                "description": "四段式论文精读协议",
                "instructions": "严格按研究动机、核心方法、实验结论、速记卡输出。",
                "allowed_tools": ["search_kb_hybrid"],
                "source": "local",
            },
            chat_provider=ChatProviderRuntime(litellm_model="deepseek/deepseek-chat"),
            llm_caller=fake_caller,
        )
    ]
    events = _parse_sse_events(chunks)
    plan_steps = [data["steps"] for ev, data in events if ev == "plan"][0]
    assert any("论文精读拆解师" in s["title"] for s in plan_steps)
    assert len(captured_sys) == 1
    assert "当前激活的 SKILL 指令协议" in captured_sys[0]
    assert "严格按研究动机、核心方法、实验结论、速记卡输出" in captured_sys[0]
    assert "绝不可覆盖 SMLOS 的防考试泄密" in captured_sys[0]
