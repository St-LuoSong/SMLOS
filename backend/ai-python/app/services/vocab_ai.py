from __future__ import annotations

import logging
import time
from typing import Any

from app.services.exam_gen import _call_litellm_json
from app.services.parser import ProviderRuntime
from app.services.rag_chat import ChatProviderRuntime
from app.services.vector_store import search_kb_chunks

logger = logging.getLogger(__name__)


async def generate_vocab_word_assist(
    *,
    word: str,
    phonetic: str = "",
    translation: str = "",
    definition: str = "",
    content_type: str = "MNEMONIC",
    chat_provider: ChatProviderRuntime,
) -> dict[str, Any]:
    """生成按单词全局缓存的词根词缀助记 / 双语通用例句（TASK-026 / ADR-018）。"""
    ctype = (content_type or "MNEMONIC").upper()
    if ctype == "EXAMPLES":
        system_prompt = (
            "你是资深英语词汇教学专家。请为给定英文单词生成 2 条地道、贴合大学学习与学术/职场语境的双语例句。\n"
            "必须严格输出合法 JSON 对象，格式如下，严禁附加任何解释文字：\n"
            "{\n"
            '  "examples": [\n'
            '    {"en": "完整英文例句", "zh": "自然流畅的中文译文", "scene": "场景标签如 学术阅读/日常表达"}\n'
            "  ]\n"
            "}"
        )
    else:
        system_prompt = (
            "你是精通词源学与记忆法的高校英语名师。请为给定英文单词生成高效结构化助记内容（全局复用，面向全体大学生）。\n"
            "必须严格输出合法 JSON 对象，格式如下，严禁附加任何解释文字：\n"
            "{\n"
            '  "etymology": "词根词缀拆解（如 ab- 离开 + bandon 控制 -> 放弃；若无明显词根则说明构词规律）",\n'
            '  "memoryTip": "一句话趣味联想或场景记忆法（生动简洁，不超过 80 字）",\n'
            '  "confusableWords": [\n'
            '    {"word": "形近词或近义词", "meaning": "核心含义", "diff": "一句话辨析区别"}\n'
            "  ],\n"
            '  "examples": [\n'
            '    {"en": "地道双语例句 1", "zh": "对应中文译文 1", "scene": "常用场景"},\n'
            '    {"en": "地道双语例句 2", "zh": "对应中文译文 2", "scene": "学术/考试场景"}\n'
            "  ]\n"
            "}"
        )

    user_prompt = (
        f"目标单词：{word}\n"
        f"音标：{phonetic or '无'}\n"
        f"中文释义：{translation}\n"
        f"英文释义：{definition or '无'}\n"
        "请确保例句中自然包含目标单词本身或其常见屈折形式，JSON 严格合法。"
    )

    parsed, usage, latency_ms = await _call_litellm_json(
        messages=[
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ],
        chat_provider=chat_provider,
        reasoning_effort=None,
    )

    examples_raw = parsed.get("examples") or []
    examples: list[dict[str, str]] = []
    if isinstance(examples_raw, list):
        for item in examples_raw[:3]:
            if isinstance(item, dict) and str(item.get("en") or "").strip():
                examples.append(
                    {
                        "en": str(item.get("en") or "").strip()[:360],
                        "zh": str(item.get("zh") or "").strip()[:360],
                        "scene": str(item.get("scene") or "实用例句").strip()[:32],
                    }
                )

    conf_raw = parsed.get("confusableWords") or parsed.get("confusable_words") or []
    confusables: list[dict[str, str]] = []
    if isinstance(conf_raw, list):
        for item in conf_raw[:4]:
            if isinstance(item, dict) and str(item.get("word") or "").strip():
                confusables.append(
                    {
                        "word": str(item.get("word") or "").strip()[:48],
                        "meaning": str(item.get("meaning") or "").strip()[:120],
                        "diff": str(item.get("diff") or "").strip()[:180],
                    }
                )

    payload = (
        {"examples": examples}
        if ctype == "EXAMPLES"
        else {
            "etymology": str(parsed.get("etymology") or "").strip()[:400],
            "memoryTip": str(parsed.get("memoryTip") or parsed.get("memory_tip") or "").strip()[:300],
            "confusableWords": confusables,
            "examples": examples,
        }
    )

    return {
        "word": word,
        "contentType": ctype,
        "payload": payload,
        "modelName": chat_provider.litellm_model,
        "usage": usage,
        "latency_ms": latency_ms,
    }


async def generate_vocab_micro_story(
    *,
    words: list[dict[str, str]],
    chat_provider: ChatProviderRuntime,
) -> dict[str, Any]:
    """将一组刚学或易错单词（3~18 词）串联为 ~150 词英文趣味微故事与译文。"""
    clean_words = words[:18]
    word_list_text = "\n".join(
        f"- {w['word']}：{w.get('translation', '')[:80]}" for w in clean_words if w.get("word")
    )
    system_prompt = (
        "你是创意英语阅读教练。请将给定的英文单词全部自然串联成一篇约 130~180 词、情节有趣连贯的英文微故事，"
        "帮助大学生在真实语境中一次记住这组词汇。\n"
        "必须严格输出合法 JSON 对象，格式如下，严禁附加任何解释文字：\n"
        "{\n"
        '  "titleEn": "英文短标题",\n'
        '  "titleZh": "中文短标题",\n'
        '  "storyEn": "完整英文微故事（请把每个目标单词自然融入正文，无需加星号或 markdown 标记）",\n'
        '  "storyZh": "对应的自然流畅中文译文"\n'
        "}"
    )
    user_prompt = f"请在微故事中尽量涵盖以下全部 {len(clean_words)} 个单词：\n{word_list_text}"

    parsed, usage, latency_ms = await _call_litellm_json(
        messages=[
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ],
        chat_provider=chat_provider,
        reasoning_effort=None,
    )

    return {
        "titleEn": str(parsed.get("titleEn") or parsed.get("title_en") or "Vocabulary Micro-Story").strip()[:160],
        "titleZh": str(parsed.get("titleZh") or parsed.get("title_zh") or "情景串词微故事").strip()[:160],
        "storyEn": str(parsed.get("storyEn") or parsed.get("story_en") or "").strip(),
        "storyZh": str(parsed.get("storyZh") or parsed.get("story_zh") or "").strip(),
        "modelName": chat_provider.litellm_model,
        "usage": usage,
        "latency_ms": latency_ms,
    }


async def generate_vocab_kb_sentences(
    *,
    word: str,
    translation: str,
    kb_id: str,
    kb_name: str,
    node_snippets: list[str],
    chat_provider: ChatProviderRuntime,
    embedding_provider: ProviderRuntime | None = None,
) -> dict[str, Any]:
    """结合课程知识库 RAG 检索生成专业语境英文例句（不写入全局缓存）。"""
    context_blocks: list[str] = []
    sources: list[dict[str, Any]] = []

    try:
        query_text = f"{word} {translation[:60]} {kb_name}"
        hits = await search_kb_chunks(
            kb_id=kb_id,
            query=query_text,
            top_k=4,
            embedding_provider=embedding_provider,
        )
        for h in hits:
            txt = str(h.get("text") or "").strip()
            if txt:
                fn = str(h.get("filename") or kb_name)
                pno = h.get("page_no")
                context_blocks.append(f"【{fn}{f' 第{pno}页' if pno else ''}】\n{txt[:600]}")
                sources.append({"filename": fn, "pageNo": pno, "snippet": txt[:180]})
    except Exception as exc:
        logger.warning("Qdrant search failed during vocab KB sentence gen (kb=%s): %s", kb_id, exc)

    if len(context_blocks) < 2 and node_snippets:
        for sn in node_snippets[:4]:
            if sn.strip():
                context_blocks.append(f"【{kb_name} 课程知识节点】\n{sn.strip()[:600]}")

    context_text = "\n\n".join(context_blocks) if context_blocks else f"课程主题：《{kb_name}》"

    system_prompt = (
        "你是双语专业课程导师。请结合学生所选【课程知识库背景素材】，为指定英文单词编写 2 条高度贴合该学科专业场景的英文例句，"
        "并给出精准中文译文与专业语境解析。\n"
        "必须严格输出合法 JSON 对象，格式如下，严禁附加任何解释文字：\n"
        "{\n"
        '  "sentences": [\n'
        '    {"en": "贴合该学科的英文例句（自然包含目标单词）", "zh": "精准专业中文译文", "contextNote": "与课程知识点的关联说明（不超过 60 字）"}\n'
        "  ]\n"
        "}"
    )
    user_prompt = (
        f"目标单词：{word}（{translation}）\n"
        f"关联课程知识库：《{kb_name}》\n\n"
        f"【课程参考背景】\n{context_text}"
    )

    started = time.perf_counter()
    parsed, usage, latency_ms = await _call_litellm_json(
        messages=[
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ],
        chat_provider=chat_provider,
        reasoning_effort=None,
    )
    if latency_ms <= 0:
        latency_ms = int((time.perf_counter() - started) * 1000)

    raw_s = parsed.get("sentences") or []
    sentences: list[dict[str, str]] = []
    if isinstance(raw_s, list):
        for item in raw_s[:3]:
            if isinstance(item, dict) and str(item.get("en") or "").strip():
                sentences.append(
                    {
                        "en": str(item.get("en") or "").strip()[:420],
                        "zh": str(item.get("zh") or "").strip()[:420],
                        "contextNote": str(item.get("contextNote") or item.get("context_note") or "").strip()[:160],
                    }
                )

    return {
        "word": word,
        "kbId": kb_id,
        "kbName": kb_name,
        "sentences": sentences,
        "sources": sources[:3],
        "modelName": chat_provider.litellm_model,
        "usage": usage,
        "latency_ms": latency_ms,
    }
