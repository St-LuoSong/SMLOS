from __future__ import annotations

import asyncio
import base64
from dataclasses import dataclass
import io
import logging
import re
from typing import Any, Awaitable, Callable

import httpx
import pypdfium2 as pdfium

from app.core.config import get_settings
from app.services.parser import ParsedSegment, ProviderRuntime

logger = logging.getLogger(__name__)

# 默认每页 Vision 多模态估算基准（scale=1.6 A4 学术页）
EST_IMAGE_INPUT_TOKENS_PER_PAGE = 1300
EST_PROMPT_TOKENS_PER_PAGE = 250
EST_INPUT_TOKENS_PER_PAGE = EST_IMAGE_INPUT_TOKENS_PER_PAGE + EST_PROMPT_TOKENS_PER_PAGE
EST_OUTPUT_TOKENS_FORMULA_PAGE = 950
EST_OUTPUT_TOKENS_SCANNED_PAGE = 650
EST_SECONDS_PER_PAGE_CONCURRENT = 2.2
USD_TO_CNY_REF = 7.25


@dataclass(frozen=True)
class ModelPricingSpec:
    keyword: str
    display_name: str
    input_per_1m_cny: float
    output_per_1m_cny: float
    is_free_tier: bool = False


# 主流 Vision 多模态模型参考单价表（元 / 百万 Token，按模型名小写模糊匹配，长关键字优先）
VISION_PRICING_TABLE: tuple[ModelPricingSpec, ...] = (
    ModelPricingSpec("glm-4v-flash", "智谱 GLM-4V-Flash", 0.0, 0.0, is_free_tier=True),
    ModelPricingSpec("qwen2.5-vl-7b", "通义 Qwen2.5-VL-7B", 1.0, 2.0),
    ModelPricingSpec("qwen2.5-vl-72b", "通义 Qwen2.5-VL-72B", 4.0, 12.0),
    ModelPricingSpec("qwen-vl-plus", "通义千问 Qwen-VL-Plus", 1.5, 4.5),
    ModelPricingSpec("qwen-vl-max", "通义千问 Qwen-VL-Max", 3.0, 9.0),
    ModelPricingSpec("qwen-vl", "通义千问 Qwen-VL", 2.0, 6.0),
    ModelPricingSpec("gemini-2.5-flash", "Google Gemini 2.5 Flash", 1.1, 4.4),
    ModelPricingSpec("gemini-2.0-flash", "Google Gemini 2.0 Flash", 0.73, 2.9),
    ModelPricingSpec("gemini-1.5-flash", "Google Gemini 1.5 Flash", 0.55, 2.2),
    ModelPricingSpec("gemini-2.5-pro", "Google Gemini 2.5 Pro", 9.1, 72.5),
    ModelPricingSpec("gpt-4.1-mini", "OpenAI GPT-4.1-mini", 2.9, 11.6),
    ModelPricingSpec("gpt-4o-mini", "OpenAI GPT-4o-mini", 1.1, 4.4),
    ModelPricingSpec("gpt-4.1", "OpenAI GPT-4.1", 14.5, 58.0),
    ModelPricingSpec("gpt-4o", "OpenAI GPT-4o", 18.1, 72.5),
    ModelPricingSpec("claude-3.5-haiku", "Anthropic Claude 3.5 Haiku", 5.8, 29.0),
    ModelPricingSpec("claude-3.7-sonnet", "Anthropic Claude 3.7 Sonnet", 21.8, 108.8),
    ModelPricingSpec("claude-3.5-sonnet", "Anthropic Claude 3.5 Sonnet", 21.8, 108.8),
    ModelPricingSpec("claude-sonnet-4", "Anthropic Claude Sonnet 4", 21.8, 108.8),
    ModelPricingSpec("glm-4v-plus", "智谱 GLM-4V-Plus", 4.0, 4.0),
    ModelPricingSpec("glm-4.1v", "智谱 GLM-4.1V", 2.0, 6.0),
    ModelPricingSpec("doubao-1.5-vision", "豆包 Doubao-1.5-Vision", 3.0, 9.0),
    ModelPricingSpec("doubao-vision", "豆包 Vision", 3.0, 9.0),
    ModelPricingSpec("kimi-vl", "Moonshot Kimi-VL", 2.0, 6.0),
    ModelPricingSpec("internvl", "InternVL", 1.5, 4.5),
)


def match_vision_pricing(model_name: str | None) -> ModelPricingSpec | None:
    if not model_name:
        return None
    norm = model_name.strip().lower()
    if not norm:
        return None
    for spec in VISION_PRICING_TABLE:
        if spec.keyword in norm:
            return spec
    return None


def select_target_pages(
    complex_pages: list[int],
    total_pages: int,
    page_start: int | None = None,
    page_end: int | None = None,
    only_complex: bool = True,
) -> list[int]:
    total = max(1, int(total_pages or 1))
    lo = max(1, int(page_start)) if page_start is not None else 1
    hi = min(total, int(page_end)) if page_end is not None else total
    if lo > hi:
        lo, hi = hi, lo

    if only_complex:
        if not complex_pages:
            return []
        return sorted({p for p in complex_pages if lo <= p <= hi})
    return list(range(lo, hi + 1))


def estimate_vision_enhance(
    *,
    total_pages: int,
    formula_pages: list[int],
    scanned_pages: list[int],
    model_name: str | None = None,
    page_start: int | None = None,
    page_end: int | None = None,
    only_complex: bool = True,
) -> dict[str, Any]:
    """
    在调用外部 Vision LLM 之前，粗略估算本次复杂页处理消耗的输入/输出 Token 数与对应模型参考费用。
    """
    formula_set = {int(p) for p in formula_pages if int(p) >= 1}
    scanned_set = {int(p) for p in scanned_pages if int(p) >= 1}
    all_complex = sorted(formula_set | scanned_set)

    target_pages = select_target_pages(
        complex_pages=all_complex,
        total_pages=total_pages,
        page_start=page_start,
        page_end=page_end,
        only_complex=only_complex,
    )
    target_count = len(target_pages)
    target_formula_cnt = sum(1 for p in target_pages if p in formula_set)
    target_other_cnt = target_count - target_formula_cnt

    est_input_tokens = target_count * EST_INPUT_TOKENS_PER_PAGE
    est_output_tokens = (
        target_formula_cnt * EST_OUTPUT_TOKENS_FORMULA_PAGE
        + target_other_cnt * EST_OUTPUT_TOKENS_SCANNED_PAGE
    )
    est_total_tokens = est_input_tokens + est_output_tokens
    est_seconds = max(3, int(round(target_count * EST_SECONDS_PER_PAGE_CONCURRENT)))

    pricing = match_vision_pricing(model_name)
    if pricing is not None:
        cost_cny = round(
            (est_input_tokens / 1_000_000.0) * pricing.input_per_1m_cny
            + (est_output_tokens / 1_000_000.0) * pricing.output_per_1m_cny,
            4,
        )
        cost_usd = round(cost_cny / USD_TO_CNY_REF, 4)
        note = (
            f"参考免费模型 {pricing.display_name}（约 ¥0.00，实际以服务商配额规则为准）"
            if pricing.is_free_tier
            else f"按 {pricing.display_name} 公开参考价（输入 ¥{pricing.input_per_1m_cny}/M · 输出 ¥{pricing.output_per_1m_cny}/M）粗略估算，实际以服务商账单为准"
        )
        return {
            "total_pages": max(1, total_pages),
            "complex_page_count": len(all_complex),
            "formula_page_count": len(formula_set),
            "scanned_page_count": len(scanned_set),
            "target_page_count": target_count,
            "target_pages": target_pages,
            "estimated_input_tokens": est_input_tokens,
            "estimated_output_tokens": est_output_tokens,
            "estimated_total_tokens": est_total_tokens,
            "estimated_seconds": est_seconds,
            "model_name": model_name or "",
            "matched_pricing_label": pricing.display_name,
            "price_matched": True,
            "input_price_per_1m_cny": pricing.input_per_1m_cny,
            "output_price_per_1m_cny": pricing.output_per_1m_cny,
            "estimated_cost_cny": cost_cny,
            "estimated_cost_usd": cost_usd,
            "pricing_note": note,
        }

    return {
        "total_pages": max(1, total_pages),
        "complex_page_count": len(all_complex),
        "formula_page_count": len(formula_set),
        "scanned_page_count": len(scanned_set),
        "target_page_count": target_count,
        "target_pages": target_pages,
        "estimated_input_tokens": est_input_tokens,
        "estimated_output_tokens": est_output_tokens,
        "estimated_total_tokens": est_total_tokens,
        "estimated_seconds": est_seconds,
        "model_name": model_name or "",
        "matched_pricing_label": None,
        "price_matched": False,
        "input_price_per_1m_cny": None,
        "output_price_per_1m_cny": None,
        "estimated_cost_cny": None,
        "estimated_cost_usd": None,
        "pricing_note": "未收录该模型公开单价，仅展示预估 Token 消耗供参考（实际费用以所选服务商计费为准）",
    }


def _clean_vision_markdown(raw: str) -> str:
    text = (raw or "").replace("\r\n", "\n").strip()
    # 剥离模型偶尔包裹在外层的 ```markdown ... ```
    m = re.fullmatch(r"```(?:markdown|md)?\s*\n([\s\S]*?)\n```", text, re.IGNORECASE)
    if m:
        text = m.group(1).strip()
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()


async def _call_vision_model_for_page(
    client: httpx.AsyncClient,
    image_bytes: bytes,
    page_no: int,
    vision_provider: ProviderRuntime,
    custom_instruction: str | None = None,
) -> tuple[str, dict[str, int]]:
    settings = get_settings()
    b64 = base64.b64encode(image_bytes).decode("ascii")
    extra_hint = f"\n补充要求：{custom_instruction.strip()}" if custom_instruction and custom_instruction.strip() else ""
    prompt = (
        "你是高精度理工科教材与学术 PDF 转 Markdown 专家。请忠实提取图片这一页的全部内容：\n"
        "1. 保持原有的章节标题层级（使用 # / ## / ###）、自然段落与列表；\n"
        "2. 所有行内数学公式严格使用 `$ ... $`，所有独立/多行推导公式严格使用 `$$\\n...\\n$$`（标准 KaTeX 兼容 LaTeX，不要省略公式编号与推导步骤）；\n"
        "3. 表格使用标准 GFM Markdown 表格；代码块使用带语言标识的围栏代码块；\n"
        "4. 直接输出纯净 Markdown 正文，不要添加“好的”“这一页内容如下”等开场白或外层代码块包裹。"
        f"{extra_hint}"
    )

    payload: dict[str, Any] = {
        "model": vision_provider.litellm_model,
        "messages": [
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": prompt},
                    {
                        "type": "image_url",
                        "image_url": {"url": f"data:image/png;base64,{b64}"},
                    },
                ],
            }
        ],
        "temperature": 0,
        "max_tokens": 3072,
    }
    if vision_provider.api_base:
        payload["api_base"] = vision_provider.api_base
    if vision_provider.api_key:
        payload["api_key"] = vision_provider.api_key

    url = f"{settings.litellm_base_url.rstrip('/')}/v1/chat/completions"
    headers = {"Authorization": f"Bearer {settings.litellm_master_key}"}
    resp = await client.post(url, headers=headers, json=payload)
    resp.raise_for_status()
    data = resp.json()
    content = str(data.get("choices", [{}])[0].get("message", {}).get("content", ""))
    usage_raw = data.get("usage") or {}
    usage = {
        "prompt_tokens": int(usage_raw.get("prompt_tokens") or 0),
        "completion_tokens": int(usage_raw.get("completion_tokens") or 0),
        "total_tokens": int(usage_raw.get("total_tokens") or 0),
    }
    return _clean_vision_markdown(content), usage


async def enhance_pdf_pages_with_vision(
    *,
    raw_bytes: bytes,
    target_pages: list[int],
    vision_provider: ProviderRuntime,
    concurrency: int = 4,
    render_scale: float = 1.6,
    custom_instruction: str | None = None,
    progress_cb: Callable[[int, int], Awaitable[None]] | None = None,
    cancel_check: Callable[[], Awaitable[bool]] | None = None,
) -> dict[str, Any]:
    """
    4 路并发调用已配置 LiteLLM Vision 模型，仅对选定复杂页高精度还原带标准 LaTeX 的 Markdown 正文。
    """
    pdf_doc = pdfium.PdfDocument(raw_bytes)
    total_pdf_pages = len(pdf_doc)
    valid_pages = sorted({p for p in target_pages if 1 <= p <= total_pdf_pages})

    # 先按需渲染目标页图片字节（pypdfium2 极快且非线程安全，单线程渲染后释放 pdf_doc）
    page_images: list[tuple[int, bytes]] = []
    try:
        for pno in valid_pages:
            page = pdf_doc[pno - 1]
            bitmap = page.render(scale=render_scale)
            pil_img = bitmap.to_pil()
            buf = io.BytesIO()
            pil_img.save(buf, format="PNG")
            page_images.append((pno, buf.getvalue()))
    finally:
        pdf_doc.close()

    sem = asyncio.Semaphore(max(1, min(6, concurrency)))
    results: dict[int, ParsedSegment] = {}
    failed_pages: list[int] = []
    usage_totals = {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0}
    done_count = 0
    total_count = len(page_images)
    cancelled = False

    async with httpx.AsyncClient(timeout=75.0, trust_env=False) as client:
        async def _worker(pno: int, img_bytes: bytes) -> None:
            nonlocal done_count, cancelled
            if cancelled:
                return
            async with sem:
                if cancel_check is not None and await cancel_check():
                    cancelled = True
                    return
                try:
                    md, usage = await _call_vision_model_for_page(
                        client, img_bytes, pno, vision_provider, custom_instruction=custom_instruction
                    )
                    usage_totals["prompt_tokens"] += usage["prompt_tokens"]
                    usage_totals["completion_tokens"] += usage["completion_tokens"]
                    usage_totals["total_tokens"] += usage["total_tokens"]
                    if md:
                        first_title = next(
                            (
                                l.lstrip("#").strip()[:90]
                                for l in md.splitlines()
                                if l.strip() and not l.strip().startswith("$$")
                            ),
                            f"第 {pno} 页",
                        )
                        results[pno] = ParsedSegment(
                            text=md,
                            page_no=pno,
                            location_label=f"第 {pno} 页 (Vision LaTeX)",
                            section_title=first_title,
                        )
                    else:
                        failed_pages.append(pno)
                except Exception as exc:
                    logger.warning("Vision enhance failed on page %d: %s", pno, exc)
                    failed_pages.append(pno)
                finally:
                    done_count += 1
                    if progress_cb is not None:
                        await progress_cb(done_count, total_count)

        await asyncio.gather(*(_worker(pno, img) for pno, img in page_images))

    ordered_segments = [results[p] for p in sorted(results.keys())]
    return {
        "cancelled": cancelled,
        "total_pdf_pages": total_pdf_pages,
        "target_page_count": total_count,
        "enhanced_page_count": len(ordered_segments),
        "failed_pages": sorted(failed_pages),
        "segments": ordered_segments,
        "token_usage": usage_totals,
    }


async def explain_crop_with_vision(
    *,
    image_base64: str,
    mime_type: str,
    filename: str,
    page_no: int,
    location_label: str | None,
    prompt: str | None,
    vision_provider: ProviderRuntime,
) -> dict[str, Any]:
    """
    针对原件互动预览窗的局部框选截图（公式、流程图、表格或扫描图），调用 LiteLLM Vision 输出结构化推导与解读。
    """
    settings = get_settings()
    safe_mime = mime_type if mime_type in {"image/png", "image/jpeg", "image/webp"} else "image/png"
    user_question = (prompt or "").strip()
    loc_text = (location_label or f"第 {page_no} 页").strip()
    instruction = (
        f"你是高校课程与理工科学习助教。用户从课程资料《{filename}》（{loc_text}）中框选了一张局部截图。\n"
        "请完成以下两件事，使用清晰简洁的中文 Markdown 输出：\n"
        "1. **原图精准还原**：若含公式请严格使用 `$ ... $`（行内）或 `$$\\n...\\n$$`（块级 KaTeX 兼容 LaTeX）还原；若含图表/流程图请提炼核心结构；\n"
        "2. **原理推导与要点讲解**：解释其物理/数学含义、关键步骤或易错点。\n"
    )
    if user_question:
        instruction += f"\n用户补充提问：{user_question}\n请优先针对用户的提问给出明确解答。"

    payload: dict[str, Any] = {
        "model": vision_provider.litellm_model,
        "messages": [
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": instruction},
                    {
                        "type": "image_url",
                        "image_url": {"url": f"data:{safe_mime};base64,{image_base64}"},
                    },
                ],
            }
        ],
        "temperature": 0.2,
        "max_tokens": 2048,
    }
    if vision_provider.api_base:
        payload["api_base"] = vision_provider.api_base
    if vision_provider.api_key:
        payload["api_key"] = vision_provider.api_key

    url = f"{settings.litellm_base_url.rstrip('/')}/v1/chat/completions"
    headers = {"Authorization": f"Bearer {settings.litellm_master_key}"}
    async with httpx.AsyncClient(timeout=70.0, trust_env=False) as client:
        resp = await client.post(url, headers=headers, json=payload)
        resp.raise_for_status()
        data = resp.json()

    content = str(data.get("choices", [{}])[0].get("message", {}).get("content", ""))
    usage_raw = data.get("usage") or {}
    prompt_tokens = int(usage_raw.get("prompt_tokens") or 0)
    completion_tokens = int(usage_raw.get("completion_tokens") or 0)
    total_tokens = int(usage_raw.get("total_tokens") or (prompt_tokens + completion_tokens))
    return {
        "explanation_markdown": _clean_vision_markdown(content),
        "token_usage": {
            "prompt_tokens": prompt_tokens,
            "completion_tokens": completion_tokens,
            "total_tokens": total_tokens,
        },
    }
