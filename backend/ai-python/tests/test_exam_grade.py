from __future__ import annotations

import json
from typing import Any
from unittest.mock import AsyncMock, patch

import pytest

from app.services.exam_grade import grade_exam_items
from app.services.rag_chat import ChatProviderRuntime


@pytest.mark.asyncio
async def test_grade_empty_subjective_returns_zero_without_llm():
    res = await grade_exam_items(
        items=[
            {
                "question_id": "q1",
                "question_type": "SHORT_ANSWER",
                "stem": "简述 TCP 三次握手的作用。",
                "max_score": 10.0,
                "standard_answer": "确认双方的发送与接收能力并同步初始序列号。",
                "scoring_rubric": [
                    {"point": "确认双向收发能力", "score": 5.0, "keywords": ["发送", "接收"]},
                    {"point": "同步初始序列号", "score": 5.0, "keywords": ["序列号", "ISN"]},
                ],
                "user_answer": "",
            }
        ],
        chat_provider=None,
    )
    assert len(res["results"]) == 1
    r = res["results"][0]
    assert r["suggested_score"] == 0.0
    assert r["grader_mode"] == "EMPTY_ANSWER"
    assert r["needs_manual_review"] is False
    assert r["is_correct"] == 0
    assert len(r["missing_points"]) == 2


@pytest.mark.asyncio
async def test_grade_subjective_reconciles_rubric_and_flags_low_confidence():
    mock_ai_reply = {
        "suggested_score": 9.5,  # 与得分点合计 7.0 偏差 > 0.5，系统必须按得分点对齐并标记复核
        "confidence": 0.62,
        "needs_manual_review": False,
        "rubric_results": [
            {"point": "写出求导公式", "max_score": 5.0, "earned_score": 5.0, "status": "HIT", "comment": "求导正确"},
            {"point": "代入求值", "max_score": 5.0, "earned_score": 2.0, "status": "PARTIAL", "comment": "代入过程有小错误"},
        ],
        "deduction_reason": "最终代入计算结果有误扣 3 分",
        "overall_feedback": "求导公式掌握牢固，注意最后一步算术核验。",
    }
    provider = ChatProviderRuntime(litellm_model="openai/gpt-4o-mini", api_key="sk-test")

    with patch(
        "app.services.exam_grade._call_litellm_grade_single",
        new=AsyncMock(return_value=(mock_ai_reply, {"prompt_tokens": 120, "completion_tokens": 80, "total_tokens": 200})),
    ):
        res = await grade_exam_items(
            items=[
                {
                    "question_id": "q2",
                    "question_type": "CALCULATION",
                    "stem": "求 f(x)=x^2+2x 在 x=3 处的导数值。",
                    "max_score": 10.0,
                    "standard_answer": "f'(x)=2x+2, f'(3)=8",
                    "scoring_rubric": [
                        {"point": "写出求导公式", "score": 5.0, "keywords": ["2x+2"]},
                        {"point": "代入求值", "score": 5.0, "keywords": ["8"]},
                    ],
                    "user_answer": "f'(x)=2x+2，代入 3 得 7",
                }
            ],
            chat_provider=provider,
        )

    assert res["usage"]["total_tokens"] == 200
    r = res["results"][0]
    assert r["suggested_score"] == 7.0
    assert r["is_correct"] == 2
    assert r["needs_manual_review"] is True
    assert r["grader_mode"] == "AI_RUBRIC"
    assert len(r["rubric_results"]) == 2


@pytest.mark.asyncio
async def test_grade_fallback_when_no_provider_and_handwriting_unparsed():
    res = await grade_exam_items(
        items=[
            {
                "question_id": "q3",
                "question_type": "COMPREHENSIVE",
                "stem": "解释梯度消失的成因与缓解手段。",
                "max_score": 10.0,
                "standard_answer": "链式法则连乘导致梯度趋近于零，可用 ReLU 与残差连接缓解。",
                "scoring_rubric": [
                    {"point": "链式法则连乘成因", "score": 5.0, "keywords": ["链式法则", "连乘"]},
                    {"point": "缓解方案", "score": 5.0, "keywords": ["ReLU", "残差"]},
                ],
                "user_answer": "深层网络反向传播链式法则连乘造成梯度消失，可以通过 ReLU 和残差连接解决。",
                "handwriting_image_key": "handwriting/1/2/3.png",
            }
        ],
        chat_provider=None,
        vision_provider=None,
    )
    r = res["results"][0]
    assert r["grader_mode"] == "RULE_FALLBACK"
    assert r["suggested_score"] == 10.0
    assert r["needs_manual_review"] is True
    assert "手写演算图片" in r["deduction_reason"]
