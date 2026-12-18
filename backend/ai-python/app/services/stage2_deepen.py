from __future__ import annotations

import json
import logging
import re
from typing import Any

import httpx

from app.core.config import get_settings
from app.services.rag_chat import ChatProviderRuntime
from app.services.vector_store import list_file_chunks, search_kb_chunks

logger = logging.getLogger(__name__)

TOC_DOT_LEADER_RE = re.compile(r"(\.{5,}|·{5,}|…{3,}|_{8,}|(?:\.\s){4,}|(?:·\s){4,})")
TOC_LINE_RE = re.compile(r"(\.{4,}|·{4,}|…{2,}|(?:\.\s){4,})\s*[ivxlcdm\d]{1,5}$", re.IGNORECASE)
TOKEN_EXTRACT_RE = re.compile(r"[A-Za-z][A-Za-z0-9_+#.-]{2,}|[\u4e00-\u9fff]{2,6}")
STOPWORDS = {
    "我们", "可以", "进行", "通过", "使用", "一个", "以及", "或者", "如果", "需要",
    "如下", "其中", "主要", "包括", "相关", "基于", "作为", "对于", "不同", "实现",
    "系统", "方法", "问题", "内容", "章节", "目录", "the", "and", "for", "with", "that",
    "this", "from", "are", "was", "were", "have", "has", "into", "about",
}


def is_toc_noise_text(title: str, text: str) -> bool:
    raw = (text or "").strip()
    if not raw:
        return True
    if len(TOC_DOT_LEADER_RE.findall(raw)) >= 2:
        return True
    lines = [ln.strip() for ln in raw.splitlines() if ln.strip()]
    if lines:
        leader_lines = sum(1 for ln in lines if TOC_LINE_RE.search(ln))
        if leader_lines >= 2 and leader_lines / len(lines) >= 0.3:
            return True
    norm_title = re.sub(r"\s+", "", (title or "").lower())
    if norm_title in {"目录", "contents", "tableofcontents"} and TOC_DOT_LEADER_RE.search(raw):
        return True
    return False


def _extract_keywords(text: str, limit: int = 5) -> list[str]:
    counts: dict[str, int] = {}
    for tok in TOKEN_EXTRACT_RE.findall(text or ""):
        low = tok.lower()
        if low in STOPWORDS or len(low) < 2:
            continue
        counts[tok] = counts.get(tok, 0) + 1
    ranked = sorted(counts.items(), key=lambda kv: (-kv[1], -len(kv[0])))
    return [k for k, _ in ranked[:limit]]


def _strip_json_fences(raw: str) -> str:
    cleaned = (raw or "").strip()
    if cleaned.startswith("```"):
        cleaned = re.sub(r"^```[a-zA-Z0-9_-]*\s*", "", cleaned)
        cleaned = re.sub(r"\s*```$", "", cleaned)
    return cleaned.strip()


def _parse_json_object(raw: str) -> dict[str, Any] | None:
    cleaned = _strip_json_fences(raw)
    try:
        parsed = json.loads(cleaned)
        if isinstance(parsed, dict):
            return parsed
    except Exception:
        pass
    start = cleaned.find("{")
    end = cleaned.rfind("}")
    if start >= 0 and end > start:
        try:
            parsed = json.loads(cleaned[start : end + 1])
            if isinstance(parsed, dict):
                return parsed
        except Exception:
            return None
    return None


async def _call_litellm_json(
    chat_provider: ChatProviderRuntime,
    system_prompt: str,
    user_prompt: str,
    max_tokens: int = 3200,
) -> tuple[dict[str, Any] | None, dict[str, int] | None]:
    settings = get_settings()
    url = f"{settings.litellm_base_url.rstrip('/')}/v1/chat/completions"
    headers = {"Authorization": f"Bearer {settings.litellm_master_key}"}
    payload: dict[str, Any] = {
        "model": chat_provider.litellm_model,
        "messages": [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ],
        "temperature": 0.2,
        "max_tokens": max_tokens,
    }
    if chat_provider.api_base:
        payload["api_base"] = chat_provider.api_base
    if chat_provider.api_key:
        payload["api_key"] = chat_provider.api_key

    async with httpx.AsyncClient(timeout=90.0, trust_env=False) as client:
        resp = await client.post(url, headers=headers, json=payload)
        resp.raise_for_status()
        data = resp.json()

    choices = data.get("choices") or []
    content = ""
    if choices:
        content = str((choices[0].get("message") or {}).get("content") or "")
    usage_raw = data.get("usage") or {}
    usage = None
    if usage_raw:
        usage = {
            "prompt_tokens": int(usage_raw.get("prompt_tokens") or 0),
            "completion_tokens": int(usage_raw.get("completion_tokens") or 0),
            "total_tokens": int(usage_raw.get("total_tokens") or 0),
        }
    return _parse_json_object(content), usage


def _build_heuristic_deepened_tree(
    filename: str,
    chunks: list[dict[str, Any]],
) -> list[dict[str, Any]]:
    """当未配置对话模型或模型响应异常时的确定性结构化深化降级方案：合并同名章节、提炼关键词与二级知识点。"""
    if not chunks:
        return []

    groups: list[dict[str, Any]] = []
    for ch in chunks:
        title = (ch.get("section_title") or ch.get("location_label") or f"第 {ch.get('page_no') or 1} 页").strip()
        title = title.lstrip("#").strip()[:160] or "核心章节"
        norm = re.sub(r"\s+", " ", title).lower()
        if groups and groups[-1]["_norm"] == norm:
            groups[-1]["chunks"].append(ch)
        else:
            groups.append({"_norm": norm, "title": title, "chunks": [ch]})

    # 若章节过多（例如 300+ 页按页切分），按每组 6 个主题折叠为清晰的两级 CHAPTER -> CONCEPT 树
    chapters: list[dict[str, Any]] = []
    if len(groups) <= 18:
        for idx, grp in enumerate(groups, start=1):
            c_list = grp["chunks"]
            pages = [int(c["page_no"]) for c in c_list if c.get("page_no") is not None]
            p_start = min(pages) if pages else 1
            p_end = max(pages) if pages else p_start
            loc = f"第 {p_start} 页" if p_start == p_end else f"第 {p_start}-{p_end} 页"
            combined = "\n\n".join(str(c.get("text") or "").strip() for c in c_list if c.get("text"))
            kws = _extract_keywords(combined, 5)
            first_para = combined.split("\n\n")[0].strip()[:220]

            # 为内容较长的章节进一步拆出核心知识点子节点
            children: list[dict[str, Any]] = []
            if len(c_list) > 1:
                for c_idx, piece in enumerate(c_list[:8], start=1):
                    p_text = str(piece.get("text") or "").strip()
                    p_no = piece.get("page_no") or p_start
                    p_loc = piece.get("location_label") or f"第 {p_no} 页"
                    p_kws = _extract_keywords(p_text, 4)
                    sub_title = f"{grp['title']} · 要点 {c_idx}"
                    children.append(
                        {
                            "title": sub_title[:180],
                            "node_type": "CONCEPT",
                            "summary": p_text.replace("\n", " ")[:220],
                            "content_markdown": (
                                f"### {sub_title}\n\n"
                                f"**关键词**：{'、'.join(p_kws) if p_kws else '核心概念'}\n\n"
                                f"{p_text}"
                            ),
                            "keywords": p_kws,
                            "relations": [],
                            "page_no": p_no,
                            "location_label": p_loc,
                            "children": [],
                        }
                    )

            chapters.append(
                {
                    "title": grp["title"][:180],
                    "node_type": "CHAPTER",
                    "summary": f"{first_para}（关键词：{'、'.join(kws)}）" if kws else first_para,
                    "content_markdown": (
                        f"## {grp['title']}\n\n"
                        f"> **章节概览**：{first_para}\n\n"
                        f"**核心关键词**：{'、'.join(kws) if kws else '核心主题'}\n\n"
                        f"{combined[:4500]}"
                    ),
                    "keywords": kws,
                    "relations": (
                        [{"target_title": groups[idx]["title"], "relation_type": "NEXT_CHAPTER"}]
                        if idx < len(groups)
                        else []
                    ),
                    "page_no": p_start,
                    "location_label": loc,
                    "children": children,
                }
            )
    else:
        bucket_size = max(4, (len(groups) + 11) // 12)
        for b_idx in range(0, len(groups), bucket_size):
            slice_grps = groups[b_idx : b_idx + bucket_size]
            all_pages = [
                int(c["page_no"])
                for g in slice_grps
                for c in g["chunks"]
                if c.get("page_no") is not None
            ]
            p_start = min(all_pages) if all_pages else 1
            p_end = max(all_pages) if all_pages else p_start
            ch_title = f"专题 {len(chapters) + 1}：{slice_grps[0]['title'][:60]}"
            children = []
            for g in slice_grps:
                g_pages = [int(c["page_no"]) for c in g["chunks"] if c.get("page_no") is not None]
                gp = min(g_pages) if g_pages else p_start
                g_text = "\n\n".join(str(c.get("text") or "").strip() for c in g["chunks"])
                g_kws = _extract_keywords(g_text, 4)
                children.append(
                    {
                        "title": g["title"][:180],
                        "node_type": "CONCEPT",
                        "summary": g_text.replace("\n", " ")[:220],
                        "content_markdown": (
                            f"### {g['title']}\n\n"
                            f"**关键词**：{'、'.join(g_kws) if g_kws else '要点'}\n\n"
                            f"{g_text[:3000]}"
                        ),
                        "keywords": g_kws,
                        "relations": [],
                        "page_no": gp,
                        "location_label": f"第 {gp} 页",
                        "children": [],
                    }
                )
            chapters.append(
                {
                    "title": ch_title[:180],
                    "node_type": "CHAPTER",
                    "summary": f"聚合《{filename}》第 {p_start}-{p_end} 页共 {len(children)} 个核心知识节点。",
                    "content_markdown": f"## {ch_title}\n\n覆盖页码：第 {p_start}–{p_end} 页，包含 {len(children)} 个细分知识点。",
                    "keywords": _extract_keywords(" ".join(c["title"] for c in children), 5),
                    "relations": [],
                    "page_no": p_start,
                    "location_label": f"第 {p_start}-{p_end} 页",
                    "children": children,
                }
            )
    return chapters


def _normalize_llm_tree(raw_chapters: Any, fallback_page: int = 1) -> list[dict[str, Any]]:
    if not isinstance(raw_chapters, list):
        return []
    result: list[dict[str, Any]] = []
    for ch in raw_chapters[:24]:
        if not isinstance(ch, dict):
            continue
        title = str(ch.get("title") or "").strip()[:180]
        if not title:
            continue
        summary = str(ch.get("summary") or "").strip()[:500]
        kws = [str(k).strip() for k in (ch.get("keywords") or []) if str(k).strip()][:8]
        relations = [
            {
                "target_title": str(r.get("target_title") or "").strip(),
                "relation_type": str(r.get("relation_type") or "RELATED").strip().upper(),
            }
            for r in (ch.get("relations") or [])
            if isinstance(r, dict) and str(r.get("target_title") or "").strip()
        ][:6]
        page_no = ch.get("page_no")
        try:
            page_no_int = int(page_no) if page_no is not None else fallback_page
        except Exception:
            page_no_int = fallback_page
        loc = str(ch.get("location_label") or f"第 {page_no_int} 页").strip()[:64]
        content_md = str(ch.get("content_markdown") or "").strip()
        if not content_md:
            kw_line = f"**关键词**：{'、'.join(kws)}\n\n" if kws else ""
            content_md = f"## {title}\n\n{kw_line}{summary}"

        children: list[dict[str, Any]] = []
        raw_concepts = ch.get("concepts") or ch.get("children") or []
        if isinstance(raw_concepts, list):
            for c in raw_concepts[:16]:
                if not isinstance(c, dict):
                    continue
                ctitle = str(c.get("title") or "").strip()[:180]
                if not ctitle:
                    continue
                csum = str(c.get("summary") or "").strip()[:500]
                ckws = [str(k).strip() for k in (c.get("keywords") or []) if str(k).strip()][:8]
                crels = [
                    {
                        "target_title": str(r.get("target_title") or "").strip(),
                        "relation_type": str(r.get("relation_type") or "RELATED").strip().upper(),
                    }
                    for r in (c.get("relations") or [])
                    if isinstance(r, dict) and str(r.get("target_title") or "").strip()
                ][:5]
                cpage = c.get("page_no")
                try:
                    cpage_int = int(cpage) if cpage is not None else page_no_int
                except Exception:
                    cpage_int = page_no_int
                cloc = str(c.get("location_label") or f"第 {cpage_int} 页").strip()[:64]
                cmd = str(c.get("content_markdown") or "").strip()
                if not cmd:
                    kw_line = f"**核心关键词**：{'、'.join(ckws)}\n\n" if ckws else ""
                    cmd = f"### {ctitle}\n\n{kw_line}{csum}"
                children.append(
                    {
                        "title": ctitle,
                        "node_type": "CONCEPT",
                        "summary": csum or ctitle,
                        "content_markdown": cmd,
                        "keywords": ckws,
                        "relations": crels,
                        "page_no": cpage_int,
                        "location_label": cloc,
                        "children": [],
                    }
                )

        result.append(
            {
                "title": title,
                "node_type": "CHAPTER",
                "summary": summary or title,
                "content_markdown": content_md,
                "keywords": kws,
                "relations": relations,
                "page_no": page_no_int,
                "location_label": loc,
                "children": children,
            }
        )
    return result


async def deepen_file_knowledge(
    kb_id: str,
    file_id: str,
    filename: str,
    chat_provider: ChatProviderRuntime | None = None,
    page_start: int | None = None,
    page_end: int | None = None,
    custom_instruction: str | None = None,
) -> dict[str, Any]:
    """
    STAGE 2 知识深化抽取：
    1. 从 Qdrant 拉取该文档全量切片（按可选 page_start..page_end 裁剪章节范围）；
    2. 剔除 PDF 原始点线目录噪声切片；
    3. 优先通过 LiteLLM 提炼多级 CHAPTER -> CONCEPT 知识体系（含摘要、关键词、公式/考点与跨节点关联）；
    4. 若未配置对话模型或模型超时/解析失败，自动降级为确定性结构化深化，保障 100% 可用。
    """
    all_chunks = list_file_chunks(kb_id=kb_id, file_id=file_id)
    filtered_chunks: list[dict[str, Any]] = []
    toc_skipped = 0
    for ch in all_chunks:
        pno = ch.get("page_no")
        if page_start is not None and pno is not None and int(pno) < page_start:
            continue
        if page_end is not None and pno is not None and int(pno) > page_end:
            continue
        if is_toc_noise_text(str(ch.get("section_title") or ""), str(ch.get("text") or "")):
            toc_skipped += 1
            continue
        filtered_chunks.append(ch)

    if not filtered_chunks:
        return {
            "mode": "empty",
            "deepened_tree": [],
            "chapter_count": 0,
            "concept_count": 0,
            "relation_count": 0,
            "toc_skipped": toc_skipped,
            "chunks_analyzed": 0,
            "token_usage": None,
        }

    # 为 LLM 构建均衡采样上下文（覆盖起止范围所有关键章节，防止超长文档溢出窗口）
    sample_chunks = filtered_chunks
    if len(sample_chunks) > 48:
        step = max(1, len(sample_chunks) // 48)
        sample_chunks = sample_chunks[::step][:48]

    context_blocks: list[str] = []
    char_budget = 14000
    used_chars = 0
    for ch in sample_chunks:
        block = (
            f"[页码:{ch.get('page_no') or 1} | 位置:{ch.get('location_label') or ''} | "
            f"原标题:{ch.get('section_title') or ''}]\n{str(ch.get('text') or '').strip()[:520]}"
        )
        if used_chars + len(block) > char_budget:
            break
        context_blocks.append(block)
        used_chars += len(block)

    deepened_tree: list[dict[str, Any]] = []
    mode = "heuristic"
    token_usage: dict[str, int] | None = None

    if chat_provider is not None:
        system_prompt = (
            "你是 SMLOS 课程知识图谱与教材结构深化专家。"
            "请根据提供的课程文档片段，提炼清晰、去重、无目录噪声的两级知识体系（CHAPTER -> concepts）。"
            "严格输出合法 JSON 对象，格式为：\n"
            '{"chapters":[{"title":"章节名","summary":"100字内核心概述","keywords":["关键词1","关键词2"],'
            '"page_no":1,"location_label":"第 1 页","relations":[{"target_title":"另一章节名","relation_type":"PREREQUISITE"}],'
            '"content_markdown":"结构化章节导读 Markdown","concepts":[{"title":"核心知识点名","summary":"简明摘要",'
            '"keywords":["词1"],"page_no":2,"location_label":"第 2 页","relations":[],'
            '"content_markdown":"包含定义、核心公式/原理与考点的 Markdown 笔记"}]}]}'
        )
        extra_note = f"\n用户补充要求：{custom_instruction.strip()}" if custom_instruction else ""
        range_note = (
            f"（页码范围：第 {page_start or 1} 页至第 {page_end or '末'} 页）"
            if (page_start is not None or page_end is not None)
            else ""
        )
        user_prompt = (
            f"文档名：《{filename}》{range_note}，共分析 {len(filtered_chunks)} 个正文切片。{extra_note}\n"
            "请提炼 3~10 个去重核心章节，每章下拆解 2~5 个高频知识点，务必保留真实 page_no 与中文专业表述：\n\n"
            + "\n\n---\n\n".join(context_blocks)
        )
        try:
            parsed_json, token_usage = await _call_litellm_json(
                chat_provider, system_prompt, user_prompt, max_tokens=3600
            )
            if parsed_json:
                deepened_tree = _normalize_llm_tree(
                    parsed_json.get("chapters"),
                    fallback_page=int(filtered_chunks[0].get("page_no") or 1),
                )
                if deepened_tree:
                    mode = "llm"
        except Exception as exc:
            logger.warning("Stage 2 LLM deepening failed, falling back to heuristic: %s", exc)

    if not deepened_tree:
        deepened_tree = _build_heuristic_deepened_tree(filename, filtered_chunks)
        mode = "heuristic"

    chapter_count = len(deepened_tree)
    concept_count = sum(len(ch.get("children") or []) for ch in deepened_tree)
    relation_count = sum(
        len(ch.get("relations") or [])
        + sum(len(c.get("relations") or []) for c in (ch.get("children") or []))
        for ch in deepened_tree
    )
    return {
        "mode": mode,
        "deepened_tree": deepened_tree,
        "chapter_count": chapter_count,
        "concept_count": concept_count,
        "relation_count": relation_count,
        "toc_skipped": toc_skipped,
        "chunks_analyzed": len(filtered_chunks),
        "token_usage": token_usage,
    }


async def reorganize_single_node(
    kb_id: str,
    title: str,
    summary: str,
    content_markdown: str,
    instruction: str | None = None,
    suggest_children: bool = False,
    chat_provider: ChatProviderRuntime | None = None,
) -> dict[str, Any]:
    """单节点 AI 重新整理：优化结构化摘要与 Markdown 笔记，可选拆出子知识点建议。"""
    source_text = (content_markdown or summary or title).strip()
    related_snippets: list[str] = []
    if kb_id:
        try:
            hits = await search_kb_chunks(kb_id=kb_id, query=title, top_k=3)
            for h in hits:
                txt = str(h.get("text") or "").strip()
                if txt:
                    related_snippets.append(f"[{h.get('location_label') or ''}] {txt[:320]}")
        except Exception:
            pass

    token_usage: dict[str, int] | None = None
    if chat_provider is not None:
        system_prompt = (
            "你是 SMLOS 课程知识整理助手。请对指定知识节点进行结构化重整，输出清晰、适合复习的笔记。"
            "严格输出合法 JSON 对象：\n"
            '{"title":"优化后标题","summary":"120字以内核心摘要","keywords":["关键词1","关键词2"],'
            '"content_markdown":"结构化 Markdown 正文（含核心定义、关键原理/公式、易错点与复习要点）",'
            '"suggested_children":[{"title":"子知识点标题","summary":"简明摘要","content_markdown":"子知识点笔记"}]}'
        )
        child_hint = (
            "同时请将该节点合理拆解为 2~4 个子知识点填入 suggested_children。"
            if suggest_children
            else "suggested_children 返回空数组 []。"
        )
        inst_hint = f"\n用户重整指令：{instruction.strip()}" if instruction else ""
        ref_ctx = (
            "\n\n知识库关联原文参考：\n" + "\n".join(related_snippets)
            if related_snippets
            else ""
        )
        user_prompt = (
            f"节点标题：{title}\n现有摘要：{summary}\n现有正文：\n{source_text[:3500]}\n"
            f"{child_hint}{inst_hint}{ref_ctx}"
        )
        try:
            parsed, token_usage = await _call_litellm_json(
                chat_provider, system_prompt, user_prompt, max_tokens=2200
            )
            if parsed and str(parsed.get("content_markdown") or "").strip():
                children: list[dict[str, Any]] = []
                if suggest_children and isinstance(parsed.get("suggested_children"), list):
                    for c in parsed["suggested_children"][:6]:
                        if isinstance(c, dict) and str(c.get("title") or "").strip():
                            children.append(
                                {
                                    "title": str(c["title"]).strip()[:180],
                                    "summary": str(c.get("summary") or "").strip()[:450],
                                    "content_markdown": str(
                                        c.get("content_markdown") or c.get("summary") or ""
                                    ).strip(),
                                }
                            )
                return {
                    "mode": "llm",
                    "title": str(parsed.get("title") or title).strip()[:180],
                    "summary": str(parsed.get("summary") or summary).strip()[:480],
                    "keywords": [
                        str(k).strip() for k in (parsed.get("keywords") or []) if str(k).strip()
                    ][:8],
                    "content_markdown": str(parsed["content_markdown"]).strip(),
                    "suggested_children": children,
                    "token_usage": token_usage,
                }
        except Exception as exc:
            logger.warning("Single node LLM reorganize failed, using structured fallback: %s", exc)

    # 确定性本地重整降级（无配置模型或异常时仍保证输出结构清晰）
    kws = _extract_keywords(f"{title} {source_text}", 5)
    paragraphs = [p.strip() for p in re.split(r"\n{2,}", source_text) if p.strip()]
    lead = paragraphs[0][:180] if paragraphs else title
    bullets = "\n".join(f"- {p[:240]}" for p in paragraphs[:6]) if paragraphs else f"- {title}"
    kw_str = "、".join(kws) if kws else "核心知识点"
    reorganized_md = (
        f"## {title}\n\n"
        f"> **核心导读**：{lead}\n\n"
        f"**关键术语**：{kw_str}\n\n"
        f"### 结构化要点梳理\n\n{bullets}\n"
    )
    suggested_children: list[dict[str, Any]] = []
    if suggest_children and len(paragraphs) >= 2:
        for idx, p in enumerate(paragraphs[:4], start=1):
            suggested_children.append(
                {
                    "title": f"{title} · 子要点 {idx}"[:180],
                    "summary": p[:200],
                    "content_markdown": f"### {title} · 子要点 {idx}\n\n{p}",
                }
            )
    return {
        "mode": "heuristic",
        "title": title[:180],
        "summary": f"{lead}（关键词：{kw_str}）"[:480],
        "keywords": kws,
        "content_markdown": reorganized_md,
        "suggested_children": suggested_children,
        "token_usage": token_usage,
    }
