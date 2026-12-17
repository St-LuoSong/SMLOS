from __future__ import annotations

import asyncio

from app.services.rag_chat import ChatProviderRuntime
from app.services.vocab_ai import (
    generate_vocab_kb_sentences,
    generate_vocab_micro_story,
    generate_vocab_word_assist,
)


def test_generate_vocab_word_assist_and_story(monkeypatch) -> None:
    async def fake_llm(messages, chat_provider, reasoning_effort=None):
        user_msg = messages[-1]["content"]
        if "微故事" in user_msg:
            return (
                {
                    "titleEn": "A Remarkable Experiment",
                    "titleZh": "一次非凡的实验",
                    "storyEn": "The team demonstrated remarkable accuracy and refused to abandon the study.",
                    "storyZh": "团队展现了非凡的准确度，并未放弃这项研究。",
                },
                {"prompt_tokens": 120, "completion_tokens": 90, "total_tokens": 210},
                180,
            )
        return (
            {
                "etymology": "ab- (离开) + bandon (控制) -> 放弃",
                "memoryTip": "想象把一切控制权都扔到一边，就是彻底放弃。",
                "confusableWords": [{"word": "abundant", "meaning": "丰富的", "diff": "abandon 是放弃，abundant 是充裕"}],
                "examples": [{"en": "Never abandon your curiosity.", "zh": "永远不要放弃你的好奇心。", "scene": "日常"}],
            },
            {"prompt_tokens": 100, "completion_tokens": 110, "total_tokens": 210},
            150,
        )

    monkeypatch.setattr("app.services.vocab_ai._call_litellm_json", fake_llm)
    provider = ChatProviderRuntime(litellm_model="openai/gpt-4o-mini")

    assist = asyncio.run(
        generate_vocab_word_assist(
            word="abandon",
            phonetic="ə'bændən",
            translation="vt. 放弃",
            content_type="MNEMONIC",
            chat_provider=provider,
        )
    )
    assert assist["contentType"] == "MNEMONIC"
    assert "bandon" in assist["payload"]["etymology"]
    assert len(assist["payload"]["examples"]) == 1

    story = asyncio.run(
        generate_vocab_micro_story(
            words=[
                {"word": "demonstrate", "translation": "证明"},
                {"word": "abandon", "translation": "放弃"},
            ],
            chat_provider=provider,
        )
    )
    assert "abandon" in story["storyEn"]
    assert story["titleZh"] == "一次非凡的实验"


def test_generate_vocab_kb_sentences_uses_node_fallback(monkeypatch) -> None:
    async def fake_search(**kwargs):
        return []

    async def fake_llm(messages, chat_provider, reasoning_effort=None):
        return (
            {
                "sentences": [
                    {
                        "en": "TCP congestion control helps abandon overloaded routing paths gracefully.",
                        "zh": "TCP 拥塞控制有助于优雅地放弃过载路由路径。",
                        "contextNote": "对应计算机网络传输层拥塞控制机制",
                    }
                ]
            },
            {"prompt_tokens": 90, "completion_tokens": 70, "total_tokens": 160},
            120,
        )

    monkeypatch.setattr("app.services.vocab_ai.search_kb_chunks", fake_search)
    monkeypatch.setattr("app.services.vocab_ai._call_litellm_json", fake_llm)
    provider = ChatProviderRuntime(litellm_model="openai/gpt-4o-mini")

    res = asyncio.run(
        generate_vocab_kb_sentences(
            word="abandon",
            translation="vt. 放弃",
            kb_id="101",
            kb_name="计算机网络",
            node_snippets=["TCP congestion control adjusts cwnd dynamically."],
            chat_provider=provider,
        )
    )
    assert res["kbId"] == "101"
    assert len(res["sentences"]) == 1
    assert "TCP" in res["sentences"][0]["en"]
