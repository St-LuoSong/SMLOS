from __future__ import annotations

import asyncio

from app.services.exam_template_scan import (
    recognize_exam_template_from_minio,
    recognize_exam_template_from_text,
    scan_exam_template_rule_based,
)
from app.services.rag_chat import ChatProviderRuntime


SAMPLE_EXAM_MD = """# 2026-2027学年第一学期《数据结构与算法》期末闭卷考试试卷（A卷）

考试时间：120分钟    满分：100分
学院：________  专业班级：________  姓名：________  学号：________

## 一、单项选择题（共 10 小题，每小题 2 分，共 20 分）
1. 在具有 n 个结点的单链表中，查找第 i 个元素的平均时间复杂度为？
2. 下列哪种数据结构最适合用于实现函数调用栈？

## 二、判断题（共 5 题，每题 2 分，共 10 分）
1. 二叉排序树的中序遍历序列一定是有序序列。

## 三、简答题（共 4 题，每题 7.5 分，共 30 分）
1. 简述红黑树与 AVL 树在插入和删除场景下的主要性能权衡。

## 四、编程题（共 2 题，每题 20 分，共 40 分）
1. 给定一棵二叉树的根节点，请编写非递归后序遍历算法并分析复杂度。
"""


def test_rule_based_scan_extracts_sections_and_validates_total_score() -> None:
    res = scan_exam_template_rule_based(SAMPLE_EXAM_MD, filename="ds_final_2026.md")

    assert res["examType"] == "期末闭卷考试"
    assert res["subjectTag"] == "数据结构"
    assert res["durationMinutes"] == 120
    assert res["totalScore"] == 100.0
    assert res["scoreCheck"]["declaredTotalScore"] == 100.0
    assert res["scoreCheck"]["matched"] is True

    sections = res["sections"]
    assert len(sections) == 4
    assert [s["questionType"] for s in sections] == [
        "SINGLE_CHOICE",
        "TRUE_FALSE",
        "SHORT_ANSWER",
        "PROGRAMMING",
    ]
    assert [s["questionCount"] for s in sections] == [10, 5, 4, 2]
    assert [s["scorePerQuestion"] for s in sections] == [2.0, 2.0, 7.5, 20.0]
    assert len(sections[0]["sampleQuestions"]) == 2
    assert "单链表" in sections[0]["sampleQuestions"][0]
    assert "学号" in res["headerConfig"]["candidateFields"]


def test_rule_based_scan_flags_total_score_mismatch() -> None:
    mismatch_text = """# 计算机网络随堂小测
满分：100分  考试时间：45分钟

一、单选题（共 5 题，每题 4 分，共 20 分）
二、简答题（共 2 题，每题 15 分，共 30 分）
"""
    res = scan_exam_template_rule_based(mismatch_text, filename="net_quiz.md")
    assert res["totalScore"] == 50.0
    assert res["scoreCheck"]["declaredTotalScore"] == 100.0
    assert res["scoreCheck"]["matched"] is False
    assert "相差 -50 分" in res["scoreCheck"]["warning"]


def test_ai_recognize_refines_structure_and_falls_back_cleanly(monkeypatch) -> None:
    async def fake_llm(messages, chat_provider, reasoning_effort=None):
        return (
            {
                "name": "计算机考研 408 风格模拟卷模板",
                "subjectTag": "计算机学科专业基础",
                "examType": "考研模拟卷",
                "durationMinutes": 180,
                "declaredTotalScore": 150,
                "sections": [
                    {
                        "sectionNo": 1,
                        "title": "一、单项选择题",
                        "questionType": "SINGLE_CHOICE",
                        "difficulty": "MEDIUM",
                        "questionCount": 40,
                        "scorePerQuestion": 2,
                        "instruction": "覆盖数据结构、计组、操作系统与计网",
                        "sampleQuestions": ["若某指令系统采用变长操作码编码..."],
                    },
                    {
                        "sectionNo": 2,
                        "title": "二、综合应用题",
                        "questionType": "COMPREHENSIVE",
                        "difficulty": "HARD",
                        "questionCount": 5,
                        "scorePerQuestion": 14,
                        "instruction": "结合图表与系统机制展开分析",
                    },
                ],
            },
            {"prompt_tokens": 500, "completion_tokens": 220, "total_tokens": 720},
            310,
        )

    monkeypatch.setattr("app.services.exam_template_scan._call_litellm_json", fake_llm)
    provider = ChatProviderRuntime(litellm_model="openai/gpt-4o-mini")
    res = asyncio.run(
        recognize_exam_template_from_text(
            raw_text=SAMPLE_EXAM_MD,
            filename="408_sample.pdf",
            chat_provider=provider,
        )
    )
    assert res["recognizedBy"] == "AI"
    assert res["totalScore"] == 150.0
    assert res["scoreCheck"]["matched"] is True
    assert res["sections"][0]["questionCount"] == 40
    assert res["usage"]["total_tokens"] == 720


def test_recognize_from_minio_parses_real_markdown_segments(monkeypatch) -> None:
    monkeypatch.setattr(
        "app.services.exam_template_scan.download_object_bytes",
        lambda bucket, key: SAMPLE_EXAM_MD.encode("utf-8"),
    )
    res = asyncio.run(
        recognize_exam_template_from_minio(
            minio_bucket="smlos-raw-files",
            minio_object_key="exam-templates/1/sample.md",
            filename="sample.md",
            file_ext="md",
            chat_provider=None,
        )
    )
    assert res["recognizedBy"] == "RULE_FALLBACK"
    assert res["totalScore"] == 100.0
    assert len(res["sections"]) == 4
    assert res["sections"][3]["questionType"] == "PROGRAMMING"
