from __future__ import annotations

import logging
import re
from collections import Counter
from typing import Any

from app.services.vector_store import list_file_chunks

logger = logging.getLogger(__name__)

CODE_BLOCK_RE = re.compile(r"```[\s\S]*?```", re.M)
INLINE_CODE_RE = re.compile(r"`[^`\n]+`")
LATEX_BLOCK_RE = re.compile(r"\$\$[\s\S]*?\$\$", re.M)
LATEX_INLINE_RE = re.compile(r"\$[^$\n]+\$")
URL_RE = re.compile(r"https?://\S+|www\.\S+", re.I)
MD_IMAGE_RE = re.compile(r"!\[[^\]]*\]\([^)]*\)")
MD_LINK_RE = re.compile(r"\[([^\]]+)\]\([^)]*\)")
HTML_TAG_RE = re.compile(r"<[^>]+>")
WORD_TOKEN_RE = re.compile(r"\b[A-Za-z]{3,28}\b")
SENTENCE_SPLIT_RE = re.compile(r"(?<=[.!?。！？])\s+|\n+")

# 高频英语功能词/停用词（提词时自动过滤）
ENGLISH_STOPWORDS = frozenset(
    {
        "the", "and", "for", "that", "with", "this", "from", "are", "was", "were", "have", "has", "had",
        "not", "but", "you", "your", "they", "their", "them", "his", "her", "she", "him", "its", "our",
        "can", "will", "would", "could", "should", "may", "might", "must", "shall", "into", "onto",
        "about", "above", "after", "again", "against", "all", "also", "any", "because", "been", "before",
        "being", "below", "between", "both", "did", "does", "doing", "done", "down", "during", "each",
        "few", "further", "here", "how", "just", "more", "most", "much", "nor", "now", "off", "once",
        "only", "other", "out", "over", "own", "same", "some", "such", "than", "then", "there", "these",
        "those", "through", "too", "under", "until", "very", "what", "when", "where", "which", "while",
        "who", "whom", "why", "one", "two", "three", "first", "second", "new", "use", "used", "using",
        "also", "well", "way", "like", "make", "made", "many", "even", "see", "get", "got", "set",
        "let", "put", "say", "said", "take", "took", "come", "came", "give", "gave", "find", "found",
        "know", "knew", "think", "thought", "look", "want", "need", "work", "part", "time", "year",
        "http", "https", "com", "org", "edu", "pdf", "docx", "fig", "table", "section", "page", "chapter",
    }
)


def _clean_passage_for_vocab(text: str) -> str:
    if not text:
        return ""
    s = CODE_BLOCK_RE.sub(" ", text)
    s = LATEX_BLOCK_RE.sub(" ", s)
    s = MD_IMAGE_RE.sub(" ", s)
    s = MD_LINK_RE.sub(r"\1", s)
    s = INLINE_CODE_RE.sub(" ", s)
    s = LATEX_INLINE_RE.sub(" ", s)
    s = URL_RE.sub(" ", s)
    s = HTML_TAG_RE.sub(" ", s)
    return s


def _rule_lemmatize_candidates(token: str) -> list[str]:
    """给出规则词形还原候选序列，供 Java 端叠加 ECDICT exchange 精准映射。"""
    w = token.lower()
    candidates = [w]
    if len(w) <= 3:
        return candidates
    if w.endswith("ies") and len(w) > 4:
        candidates.append(w[:-3] + "y")
    if w.endswith("ied") and len(w) > 4:
        candidates.append(w[:-3] + "y")
    if w.endswith("es") and len(w) > 4:
        candidates.append(w[:-2])
    if w.endswith("s") and not w.endswith("ss") and len(w) > 3:
        candidates.append(w[:-1])
    if w.endswith("ing") and len(w) > 5:
        stem = w[:-3]
        candidates.append(stem)
        candidates.append(stem + "e")
        if len(stem) >= 2 and stem[-1] == stem[-2]:
            candidates.append(stem[:-1])
    if w.endswith("ed") and len(w) > 4:
        stem = w[:-2]
        candidates.append(stem)
        candidates.append(stem + "e")
        if len(stem) >= 2 and stem[-1] == stem[-2]:
            candidates.append(stem[:-1])
    if w.endswith("ly") and len(w) > 5:
        candidates.append(w[:-2])
    return list(dict.fromkeys(candidates))


def extract_vocab_candidates_from_passages(
    *,
    passages: list[dict[str, Any]],
    kb_id: str | None = None,
    file_metas: list[dict[str, Any]] | None = None,
    max_candidates: int = 400,
) -> dict[str, Any]:
    """
    无状态从知识库原件切片（Qdrant）与原生文档正文（passages）提取英文候选词频与原句出处。
    """
    all_passages: list[dict[str, Any]] = []
    for p in passages or []:
        txt = str(p.get("text") or "").strip()
        if txt:
            all_passages.append(
                {
                    "filename": str(p.get("filename") or "知识库文档")[:255],
                    "page_no": p.get("page_no"),
                    "text": txt,
                }
            )

    # 拉取上传原件在 Qdrant 中缓存的切片文本（支持 M4 只读 PDF/DOCX/PPTX 原件提取生词与页码）
    if kb_id and file_metas:
        for fm in file_metas[:25]:
            file_id = str(fm.get("file_id") or "").strip()
            filename = str(fm.get("filename") or "课程资料")[:255]
            if not file_id:
                continue
            try:
                chunks = list_file_chunks(kb_id, file_id)
                for ch in chunks[:180]:
                    txt = str(ch.get("text") or "").strip()
                    if txt:
                        all_passages.append(
                            {
                                "filename": filename,
                                "page_no": ch.get("page_no"),
                                "text": txt,
                            }
                        )
            except Exception as exc:
                logger.warning("Skipping Qdrant chunks for kb=%s file=%s: %s", kb_id, file_id, exc)

    freq: Counter[str] = Counter()
    first_anchor: dict[str, dict[str, Any]] = {}
    rule_lemmas: dict[str, list[str]] = {}
    total_tokens = 0

    for p in all_passages:
        cleaned = _clean_passage_for_vocab(p["text"])
        if not cleaned.strip():
            continue
        sentences = SENTENCE_SPLIT_RE.split(cleaned)
        for sent in sentences:
            sent_clean = " ".join(sent.split()).strip()
            if not sent_clean:
                continue
            tokens = WORD_TOKEN_RE.findall(sent_clean)
            for raw_tok in tokens:
                # 忽略全大写缩写（如 HTTP、TCP、CPU）
                if raw_tok.isupper() and len(raw_tok) <= 6:
                    continue
                low = raw_tok.lower()
                if low in ENGLISH_STOPWORDS:
                    continue
                total_tokens += 1
                freq[low] += 1
                if low not in first_anchor:
                    snippet = sent_clean[:280]
                    first_anchor[low] = {
                        "source_filename": p["filename"],
                        "source_page_no": p.get("page_no"),
                        "source_snippet": snippet,
                    }
                    rule_lemmas[low] = _rule_lemmatize_candidates(low)

    clamped_max = max(20, min(int(max_candidates or 400), 1200))
    ranked = freq.most_common(clamped_max)
    items: list[dict[str, Any]] = []
    for word_lower, count in ranked:
        anchor = first_anchor.get(word_lower) or {}
        items.append(
            {
                "token": word_lower,
                "lemma_candidates": rule_lemmas.get(word_lower, [word_lower]),
                "frequency": count,
                "source_filename": anchor.get("source_filename"),
                "source_page_no": anchor.get("source_page_no"),
                "source_snippet": anchor.get("source_snippet"),
            }
        )

    return {
        "passage_count": len(all_passages),
        "total_tokens": total_tokens,
        "unique_tokens": len(freq),
        "candidates": items,
    }
