from fastapi.testclient import TestClient

from app.main import app
from app.services.exam_gen import SourceMaterial, validate_and_normalize_question


def _sample_materials() -> list[SourceMaterial]:
    return [
        SourceMaterial(
            index=1,
            file_id="1001",
            filename="计算机网络讲义.md",
            page_no=5,
            location_label="第 5 页",
            section_title="TCP 三次握手",
            node_id="2001",
            text="TCP 建立连接采用三次握手（SYN, SYN-ACK, ACK），用于同步初始序列号并防止失效请求报文。",
        )
    ]


def test_single_choice_auto_fixes_answer_from_option_text():
    res = validate_and_normalize_question(
        raw={
            "question_type": "SINGLE_CHOICE",
            "difficulty": "MEDIUM",
            "stem": "TCP 建立连接采用几次握手？",
            "options": [
                {"key": "A", "text": "两次握手"},
                {"key": "B", "text": "三次握手"},
                {"key": "C", "text": "四次握手"},
                {"key": "D", "text": "五次握手"},
            ],
            "standard_answer": "三次握手",
            "analysis": "TCP 建立连接需要三次握手以确认双向通信能力。",
            "source_indices": [1],
        },
        expected_type="SINGLE_CHOICE",
        expected_difficulty="MEDIUM",
        expected_score=5.0,
        materials=_sample_materials(),
    )
    assert res["standard_answer"] == "B"
    assert res["consistency_status"] == "AUTO_FIXED"
    assert res["source_anchors"][0]["filename"] == "计算机网络讲义.md"
    assert res["source_anchors"][0]["page_no"] == 5
    assert res["knowledge_node_ids"] == ["2001"]


def test_subjective_rubric_score_mismatch_is_normalized():
    res = validate_and_normalize_question(
        raw={
            "question_type": "SHORT_ANSWER",
            "difficulty": "HARD",
            "stem": "简述 TCP 三次握手的过程及其核心作用。",
            "standard_answer": "包含 SYN、SYN-ACK、ACK 三步，同步 ISN 并防止历史失效连接。",
            "analysis": "参见传输层章节。",
            "scoring_rubric": [
                {"point": "正确写出三次报文交互顺序", "score": 3.0},
                {"point": "说明防止已失效连接请求报文段的作用", "score": 3.0},
            ],
            "source_indices": [1],
        },
        expected_type="SHORT_ANSWER",
        expected_difficulty="HARD",
        expected_score=10.0,
        materials=_sample_materials(),
    )
    assert res["consistency_status"] == "AUTO_FIXED"
    total = round(sum(r["score"] for r in res["scoring_rubric"]), 1)
    assert total == 10.0


def test_true_false_normalizes_chinese_answer():
    res = validate_and_normalize_question(
        raw={
            "question_type": "TRUE_FALSE",
            "difficulty": "EASY",
            "stem": "TCP 是面向连接的可靠传输协议。",
            "standard_answer": "正确",
            "analysis": "教材原文明确说明。",
            "source_indices": [1],
        },
        expected_type="TRUE_FALSE",
        expected_difficulty="EASY",
        expected_score=2.0,
        materials=_sample_materials(),
    )
    assert res["standard_answer"] == "TRUE"
    assert res["consistency_status"] == "PASSED"


def test_internal_exam_generate_requires_token():
    client = TestClient(app)
    resp = client.post(
        "/internal/v1/exam/generate",
        json={
            "kb_id": "1",
            "question_specs": [{"question_type": "SINGLE_CHOICE", "count": 1, "score": 5}],
            "chat_provider": {"litellm_model": "openai/gpt-4o-mini"},
        },
    )
    assert resp.status_code == 401
