from __future__ import annotations

from collections.abc import AsyncIterator
from dataclasses import dataclass
import json
import logging
import re
import time
from typing import Any

import httpx

from app.core.config import get_settings
from app.services.parser import ProviderRuntime
from app.services.vector_store import search_kb_chunks

logger = logging.getLogger(__name__)

VALID_REASONING_EFFORTS = {"low", "medium", "high"}

STOPWORDS_ZH = {
    "什么", "怎么", "如何", "为何", "为什么", "哪些", "哪个", "请问", "一下", "解释",
    "介绍", "说明", "总结", "概括", "详细", "帮我", "帮忙", "可以", "能否", "是否",
    "这个", "那个", "这些", "那些", "相关", "关于", "知识", "内容", "问题", "意思",
    "作用", "区别", "联系", "特点", "原理", "概念", "定义", "一下", "知道", "告诉",
    "一下", "请教", "一下", "主要", "包括", "属于", "如何", "怎样", "有什么",
}

STOPWORDS_EN = {
    "the", "is", "are", "was", "were", "what", "how", "why", "who", "when", "where",
    "which", "can", "could", "would", "should", "please", "explain", "describe",
    "about", "with", "from", "that", "this", "these", "those", "for", "and", "into",
    "does", "did", "tell", "give", "show", "help", "me", "you", "your", "our",
}

TERM_RE = re.compile(r"[a-zA-Z0-9_+#.-]{2,}|[\u4e00-\u9fff]{2,}")


@dataclass(frozen=True)
class ChatProviderRuntime:
    litellm_model: str
    api_base: str | None = None
    api_key: str | None = None
    supports_reasoning_effort: bool = False


@dataclass(frozen=True)
class KbNodeContext:
    node_id: str
    title: str
    summary: str = ""
    content_markdown: str = ""
    source_anchors: list[dict[str, Any]] | None = None


def _extract_meaningful_terms(text: str) -> set[str]:
    """提取用于相关性校验的实质检索词（中文双字词与英文/数字术语，剔除常见疑问停用词）。"""
    terms: set[str] = set()
    for seg in TERM_RE.findall((text or "").lower()):
        if seg[0] >= "\u4e00":
            # 中文：切出 2-gram 并剔除停用词
            for i in range(len(seg) - 1):
                bg = seg[i : i + 2]
                if bg not in STOPWORDS_ZH:
                    terms.add(bg)
        else:
            if seg not in STOPWORDS_EN:
                terms.add(seg)
    return terms


def _score_hit_relevance(query_terms: set[str], hit: dict[str, Any]) -> tuple[int, float]:
    corpus = " ".join(
        str(hit.get(k) or "") for k in ("section_title", "filename", "text")
    ).lower()
    if not query_terms:
        return 0, float(hit.get("score") or 0.0)
    matched = sum(1 for t in query_terms if t in corpus)
    coverage = matched / max(len(query_terms), 1)
    return matched, coverage


def filter_confident_hits(
    query: str,
    raw_hits: list[dict[str, Any]],
    max_citations: int = 6,
) -> list[dict[str, Any]]:
    """过滤低置信度噪声片段，确保未命中知识库时能稳定触发严格拒答或显式通用补充。"""
    if not raw_hits:
        return []

    query_terms = _extract_meaningful_terms(query)
    scored: list[tuple[float, dict[str, Any]]] = []

    for hit in raw_hits:
        text = str(hit.get("text") or "").strip()
        if not text:
            continue
        rrf_score = float(hit.get("score") or 0.0)
        mode = str(hit.get("embedding_mode") or "local_hybrid")
        matched, coverage = _score_hit_relevance(query_terms, hit)

        if not query_terms:
            # 极短问题（例如单字），依赖 RRF 基础分
            if rrf_score >= 0.35:
                scored.append((rrf_score, hit))
            continue

        if mode == "litellm_hybrid":
            # 有真实语义向量时，词法命中或单路高置信语义 RRF（Qdrant 单路最高 0.50，Top-2 为 0.33）均视为有效
            if matched >= 1 or rrf_score >= 0.30:
                combined = rrf_score + coverage * 0.5
                scored.append((combined, hit))
        else:
            # 本地轻量混合模式下必须有真实词法重叠，杜绝随机 hash 余弦误报命中
            if matched >= 2 or (matched >= 1 and coverage >= 0.25):
                combined = coverage * 1.2 + rrf_score * 0.5
                scored.append((combined, hit))

    scored.sort(key=lambda item: item[0], reverse=True)
    return [item[1] for item in scored[:max_citations]]


def build_citations(hits: list[dict[str, Any]]) -> list[dict[str, Any]]:
    citations: list[dict[str, Any]] = []
    for idx, hit in enumerate(hits, start=1):
        raw_text = re.sub(r"\s+", " ", str(hit.get("text") or "")).strip()
        snippet = raw_text[:260] + ("…" if len(raw_text) > 260 else "")
        citations.append(
            {
                "index": idx,
                "file_id": str(hit.get("file_id") or ""),
                "filename": str(hit.get("filename") or "未知文档"),
                "page_no": hit.get("page_no"),
                "location_label": str(hit.get("location_label") or (f"第 {hit.get('page_no')} 页" if hit.get("page_no") else "")),
                "section_title": str(hit.get("section_title") or ""),
                "score": round(float(hit.get("score") or 0.0), 4),
                "snippet": snippet,
            }
        )
    return citations


RAG_CHUNK_PROMPT_CHAR_LIMIT = 1500
RAG_TOTAL_CONTEXT_CHAR_BUDGET = 6500


def build_rag_messages(
    query: str,
    history: list[dict[str, str]],
    citations: list[dict[str, Any]],
    kb_id: str | None,
    kb_node_context: KbNodeContext | None,
    fallback_general_used: bool,
    hit_texts: list[str] | None = None,
) -> list[dict[str, str]]:
    """构建符合 REQ-005 要求的系统提示词与多轮消息上下文（保留切片完整排版、表格、代码块与公式）。"""
    node_block = ""
    if kb_node_context is not None:
        node_parts = [f"当前聚焦知识节点：{kb_node_context.title}"]
        if kb_node_context.summary:
            node_parts.append(f"节点摘要：{kb_node_context.summary}")
        if kb_node_context.content_markdown:
            trimmed_md = kb_node_context.content_markdown[:2400]
            node_parts.append(f"节点正文：\n{trimmed_md}")
        node_block = "\n".join(node_parts)

    if kb_id:
        if citations:
            context_lines: list[str] = []
            used_chars = 0
            for idx, c in enumerate(citations):
                loc = c["location_label"] or (f"第 {c['page_no']} 页" if c.get("page_no") else "正文")
                sec = f" · 章节：{c['section_title']}" if c.get("section_title") else ""
                raw_chunk = (
                    str(hit_texts[idx]).strip()
                    if hit_texts is not None and idx < len(hit_texts) and str(hit_texts[idx] or "").strip()
                    else str(c.get("snippet") or "")
                )
                remaining = max(260, RAG_TOTAL_CONTEXT_CHAR_BUDGET - used_chars)
                cap = min(RAG_CHUNK_PROMPT_CHAR_LIMIT, remaining)
                chunk_body = raw_chunk[:cap] + ("…" if len(raw_chunk) > cap else "")
                used_chars += len(chunk_body)
                context_lines.append(
                    f"[{c['index']}] 来源：《{c['filename']}》（{loc}{sec}）\n{chunk_body}"
                )
                if used_chars >= RAG_TOTAL_CONTEXT_CHAR_BUDGET:
                    break
            context_text = "\n\n".join(context_lines)
            system_prompt = (
                "你是 SMLOS 智学助手，一位严谨、清晰的高校课程学习导师。\n"
                "请优先严格基于下方【课程知识库参考片段】回答用户问题：\n"
                "1. 在引用某条资料的结论、定义、公式或数据时，必须在对应句末标注引用编号，如 [1]、[2]（仅使用下方真实存在的编号，严禁编造编号）。\n"
                "2. 如果参考片段仅覆盖问题的一部分，请先基于资料完整回答已覆盖部分，再在文末另起「### 通用知识补充」小节清晰说明超出当前资料的补充解释。\n"
                "3. 回答请使用结构化 Markdown，重点清晰。\n\n"
                + (f"【当前聚焦章节】\n{node_block}\n\n" if node_block else "")
                + f"【课程知识库参考片段】\n{context_text}"
            )
        elif node_block and not fallback_general_used:
            system_prompt = (
                "你是 SMLOS 智学助手。请优先基于下方【当前聚焦章节】内容解答用户问题，回答准确、结构清晰。\n\n"
                + node_block
            )
        else:
            # 知识库未命中 + 非严格模式：强制显式区分通用知识补充
            system_prompt = (
                "你是 SMLOS 智学助手。\n"
                "当前关联的课程知识库中【未检索到与该问题直接相关的资料】。\n"
                "请务必严格遵守以下输出结构：\n"
                "1. 第一行明确声明：> **提示：当前知识库未覆盖此内容，以下回答来自通用学科知识补充。**\n"
                "2. 接着使用 `### 通用知识补充` 作为独立小节标题，给出准确、条理清晰的通用知识解答。\n"
                "3. 严禁伪造知识库文档名、页码或 [1] 之类的知识库引用编号。"
            )
    else:
        system_prompt = (
            "你是 SMLOS 智学助手，擅长课程学习辅导、概念拆解、公式推导与复习梳理。"
            "请使用清晰、结构化的 Markdown 回答用户问题。"
        )

    messages: list[dict[str, str]] = [{"role": "system", "content": system_prompt}]
    # 最多保留最近 10 轮历史消息避免上下文溢出
    for msg in history[-10:]:
        role = msg.get("role", "")
        content = (msg.get("content") or "").strip()
        if role in ("user", "assistant") and content:
            messages.append({"role": role, "content": content[:4000]})
    messages.append({"role": "user", "content": query})
    return messages


def _format_sse(event: str, data: dict[str, Any]) -> str:
    return f"event: {event}\ndata: {json.dumps(data, ensure_ascii=False)}\n\n"


def _estimate_tokens(text: str) -> int:
    if not text:
        return 0
    return max(1, int(len(text) / 2.2))


async def rerank_hits_with_litellm(
    query: str,
    hits: list[dict[str, Any]],
    *,
    top_n: int,
    rerank_provider: ProviderRuntime | None,
) -> list[dict[str, Any]]:
    """
    可选 LiteLLM /v1/rerank 精排（支持 Cohere / Jina AI / 兼容 Reranker 网关）。
    未配置、候选不足或上游异常时零感知优雅回退至原有混合 RRF 排序，绝不阻断问答主流程。
    """
    if rerank_provider is None or len(hits) < 2:
        return hits[:top_n]

    settings = get_settings()
    url = f"{settings.litellm_base_url.rstrip('/')}/v1/rerank"
    headers = {
        "Authorization": f"Bearer {settings.litellm_master_key}",
        "Content-Type": "application/json",
    }
    documents = [str(h.get("text") or "")[:1600] for h in hits]
    payload: dict[str, Any] = {
        "model": rerank_provider.litellm_model,
        "query": query,
        "documents": documents,
        "top_n": min(max(1, top_n), len(hits)),
    }
    if rerank_provider.api_base:
        payload["api_base"] = rerank_provider.api_base
    if rerank_provider.api_key:
        payload["api_key"] = rerank_provider.api_key

    try:
        async with httpx.AsyncClient(timeout=12.0, trust_env=False) as client:
            resp = await client.post(url, headers=headers, json=payload)
        if resp.status_code >= 400:
            logger.warning("LiteLLM rerank rejected (%s), falling back to RRF order", resp.status_code)
            return hits[:top_n]
        data = resp.json()
        results = data.get("results") or []
        if not isinstance(results, list) or not results:
            return hits[:top_n]

        reranked: list[dict[str, Any]] = []
        seen_idx: set[int] = set()
        for item in results:
            if not isinstance(item, dict):
                continue
            idx = item.get("index")
            if not isinstance(idx, int) or idx < 0 or idx >= len(hits) or idx in seen_idx:
                continue
            seen_idx.add(idx)
            cloned = dict(hits[idx])
            rel_score = item.get("relevance_score")
            if isinstance(rel_score, (int, float)):
                cloned["rerank_score"] = round(float(rel_score), 4)
                cloned["score"] = round(float(rel_score), 4)
            reranked.append(cloned)
        return reranked[:top_n] if reranked else hits[:top_n]
    except Exception as exc:
        logger.warning("LiteLLM rerank failed, falling back to RRF order: %s", exc)
        return hits[:top_n]


async def stream_rag_chat(
    *,
    query: str,
    history: list[dict[str, str]],
    kb_id: str | None,
    kb_node_context: KbNodeContext | None,
    strict_kb_mode: bool,
    reasoning_effort: str | None,
    top_k: int,
    chat_provider: ChatProviderRuntime,
    embedding_provider: ProviderRuntime | None,
    rerank_provider: ProviderRuntime | None = None,
) -> AsyncIterator[str]:
    """执行知识库混合检索（可选 LiteLLM Reranker 精排）并通过 LiteLLM 流式生成回答，输出内部标准 SSE 事件流。"""
    started = time.perf_counter()
    citations: list[dict[str, Any]] = []
    hit_texts: list[str] = []
    kb_hit = False
    fallback_general_used = False
    strict_refused = False

    if kb_id:
        recall_k = min(18, max(top_k, top_k * 3)) if rerank_provider is not None else top_k
        try:
            raw_hits = await search_kb_chunks(
                kb_id=kb_id,
                query=query,
                top_k=recall_k,
                embedding_provider=embedding_provider,
            )
        except Exception as exc:
            logger.warning("Qdrant search failed for kb_id=%s: %s", kb_id, exc)
            raw_hits = []

        confident_hits = filter_confident_hits(
            query,
            raw_hits,
            max_citations=recall_k if rerank_provider is not None else top_k,
        )
        if rerank_provider is not None and len(confident_hits) >= 2:
            confident_hits = await rerank_hits_with_litellm(
                query,
                confident_hits,
                top_n=top_k,
                rerank_provider=rerank_provider,
            )
        else:
            confident_hits = confident_hits[:top_k]
        citations = build_citations(confident_hits)
        hit_texts = [str(h.get("text") or "") for h in confident_hits]
        kb_hit = len(citations) > 0

        # 若聚焦在某个知识节点且检索片段为空，检查节点自身正文是否与问题高度相关
        if not kb_hit and kb_node_context is not None:
            q_terms = _extract_meaningful_terms(query)
            node_corpus = f"{kb_node_context.title} {kb_node_context.summary} {kb_node_context.content_markdown}".lower()
            matched_node = sum(1 for t in q_terms if t in node_corpus)
            if matched_node >= 1 and kb_node_context.content_markdown.strip():
                kb_hit = True
                anchors = kb_node_context.source_anchors or []
                first_anchor = anchors[0] if anchors else {}
                citations = [
                    {
                        "index": 1,
                        "file_id": str(first_anchor.get("file_id") or ""),
                        "filename": str(first_anchor.get("filename") or kb_node_context.title),
                        "page_no": first_anchor.get("page_no") or 1,
                        "location_label": str(first_anchor.get("location_label") or "知识节点"),
                        "section_title": kb_node_context.title,
                        "score": 1.0,
                        "snippet": kb_node_context.content_markdown[:260],
                    }
                ]
                hit_texts = [kb_node_context.content_markdown[:RAG_CHUNK_PROMPT_CHAR_LIMIT]]

        if not kb_hit:
            if strict_kb_mode:
                strict_refused = True
                refusal = (
                    "当前知识库中未检索到与该问题直接相关的课程资料。\n\n"
                    "由于当前已开启 **「仅基于知识库（严格模式）」**，系统已停止使用外部通用知识作答，以杜绝无关内容或幻觉混入。\n\n"
                    "建议操作：\n"
                    "- 检查提问关键词是否与已上传课件/教材术语一致；\n"
                    "- 在知识库中补充上传相关章节资料并等待阶段 1 解析完成；\n"
                    "- 或关闭严格模式以允许系统在独立区块补充通用学科知识。"
                )
                yield _format_sse(
                    "meta",
                    {
                        "kb_hit": False,
                        "fallback_general_used": False,
                        "strict_refused": True,
                        "citations": [],
                    },
                )
                yield _format_sse("delta", {"content": refusal, "reasoning_content": ""})
                elapsed_ms = int((time.perf_counter() - started) * 1000)
                yield _format_sse(
                    "done",
                    {
                        "content": refusal,
                        "reasoning_content": "",
                        "kb_hit": False,
                        "fallback_general_used": False,
                        "strict_refused": True,
                        "citations": [],
                        "usage": {
                            "prompt_tokens": 0,
                            "completion_tokens": 0,
                            "total_tokens": 0,
                        },
                        "latency_ms": elapsed_ms,
                    },
                )
                return
            else:
                fallback_general_used = True

    yield _format_sse(
        "meta",
        {
            "kb_hit": kb_hit,
            "fallback_general_used": fallback_general_used,
            "strict_refused": strict_refused,
            "citations": citations,
        },
    )

    messages = build_rag_messages(
        query=query,
        history=history,
        citations=citations,
        kb_id=kb_id,
        kb_node_context=kb_node_context,
        fallback_general_used=fallback_general_used,
        hit_texts=hit_texts,
    )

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
    }
    if chat_provider.api_base:
        payload["api_base"] = chat_provider.api_base
    if chat_provider.api_key:
        payload["api_key"] = chat_provider.api_key

    # REQ-005 参数自适应：仅当模型明确支持思考级别时透传 reasoning_effort
    norm_effort = (reasoning_effort or "").strip().lower()
    if chat_provider.supports_reasoning_effort and norm_effort in VALID_REASONING_EFFORTS:
        payload["reasoning_effort"] = norm_effort

    full_content_parts: list[str] = []
    full_reasoning_parts: list[str] = []
    usage: dict[str, int] = {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0}

    timeout = httpx.Timeout(connect=10.0, read=180.0, write=30.0, pool=10.0)
    try:
        async with httpx.AsyncClient(timeout=timeout, trust_env=False) as client:
            async with client.stream("POST", url, headers=headers, json=payload) as resp:
                if resp.status_code >= 400:
                    raw_err = (await resp.aread()).decode("utf-8", errors="ignore")
                    detail = _extract_error_message(raw_err, resp.status_code)
                    yield _format_sse("error", {"message": detail, "status_code": resp.status_code})
                    return

                async for line in resp.aiter_lines():
                    if not line:
                        continue
                    if not line.startswith("data:"):
                        continue
                    data_str = line[5:].strip()
                    if not data_str:
                        continue
                    if data_str == "[DONE]":
                        break
                    try:
                        chunk = json.loads(data_str)
                    except json.JSONDecodeError:
                        continue

                    if isinstance(chunk.get("usage"), dict):
                        u = chunk["usage"]
                        pt = int(u.get("prompt_tokens") or 0)
                        ct = int(u.get("completion_tokens") or 0)
                        tt = int(u.get("total_tokens") or (pt + ct))
                        if tt > 0 or pt > 0 or ct > 0:
                            usage = {
                                "prompt_tokens": pt,
                                "completion_tokens": ct,
                                "total_tokens": tt,
                            }

                    choices = chunk.get("choices") or []
                    if not choices:
                        continue
                    delta = choices[0].get("delta") or {}
                    content_piece = delta.get("content") or ""
                    reasoning_piece = delta.get("reasoning_content") or delta.get("reasoning") or ""

                    if content_piece or reasoning_piece:
                        if content_piece:
                            full_content_parts.append(content_piece)
                        if reasoning_piece:
                            full_reasoning_parts.append(reasoning_piece)
                        yield _format_sse(
                            "delta",
                            {
                                "content": content_piece,
                                "reasoning_content": reasoning_piece,
                            },
                        )
    except Exception as exc:
        logger.exception("LiteLLM streaming failed: %s", exc)
        yield _format_sse("error", {"message": f"模型流式调用失败：{exc}"})
        return

    full_content = "".join(full_content_parts)
    full_reasoning = "".join(full_reasoning_parts)

    # 若上游流未返回 usage，则回退至保守估算，保证 Token 配额与日志有据可查
    if usage["total_tokens"] == 0 and (full_content or full_reasoning):
        est_prompt = sum(_estimate_tokens(m["content"]) for m in messages)
        est_completion = _estimate_tokens(full_content + full_reasoning)
        usage = {
            "prompt_tokens": est_prompt,
            "completion_tokens": est_completion,
            "total_tokens": est_prompt + est_completion,
        }

    elapsed_ms = int((time.perf_counter() - started) * 1000)
    yield _format_sse(
        "done",
        {
            "content": full_content,
            "reasoning_content": full_reasoning,
            "kb_hit": kb_hit,
            "fallback_general_used": fallback_general_used,
            "strict_refused": strict_refused,
            "citations": citations,
            "usage": usage,
            "latency_ms": elapsed_ms,
        },
    )


def _extract_error_message(raw: str, status_code: int) -> str:
    try:
        parsed = json.loads(raw)
        if isinstance(parsed, dict):
            err = parsed.get("error")
            if isinstance(err, dict) and err.get("message"):
                return f"AI 网关返回错误（HTTP {status_code}）：{err['message']}"
            if parsed.get("detail"):
                return f"AI 网关返回错误（HTTP {status_code}）：{parsed['detail']}"
    except Exception:
        pass
    snippet = raw.strip()[:280]
    return f"AI 网关返回错误（HTTP {status_code}）：{snippet or '上游无响应详情'}"
