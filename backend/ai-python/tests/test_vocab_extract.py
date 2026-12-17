from __future__ import annotations

from app.services.vocab_extract import extract_vocab_candidates_from_passages


def test_extract_vocab_strips_code_latex_and_keeps_source_anchors() -> None:
    passages = [
        {
            "filename": "Attention_Is_All_You_Need.pdf",
            "page_no": 3,
            "text": (
                "Transformers rely entirely on self-attention mechanisms to compute representations.\n"
                "```python\ndef compute_attention(query, key): return softmax(query)\n```\n"
                "$$\\alpha_{ij} = \\mathrm{softmax}(q_i^T k_j)$$\n"
                "Experimental evaluations demonstrated significant improvements in translation benchmarks."
            ),
        }
    ]
    res = extract_vocab_candidates_from_passages(passages=passages, max_candidates=100)
    tokens = {c["token"]: c for c in res["candidates"]}

    assert "demonstrated" in tokens
    assert "demonstrate" in tokens["demonstrated"]["lemma_candidates"]
    assert tokens["demonstrated"]["source_filename"] == "Attention_Is_All_You_Need.pdf"
    assert tokens["demonstrated"]["source_page_no"] == 3
    assert "significant improvements" in tokens["demonstrated"]["source_snippet"]

    # Code blocks & LaTeX commands should be excluded
    assert "softmax" not in tokens
    assert "mathrm" not in tokens
