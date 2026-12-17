"""
Build the MIT-licensed ECDICT exam-tagged vocabulary subset for SMLOS English Learning Center (TASK-025 / ADR-018).
Source: https://github.com/skywind3000/ECDICT (MIT License, Copyright (c) skywind3000 / Linwei)

Downloads the official ECDICT release CSV (or ecdict.mini.csv fallback), filters entries carrying
exam tags (cet4 / cet6 / ky / ielts / toefl / zk / gk / gre) with clean Chinese translations,
and outputs a compact gzipped CSV:
  backend/core-java/src/main/resources/vocab/ecdict_exam_subset.csv.gz
"""
from __future__ import annotations

import csv
import gzip
import io
import os
import re
import sys
import urllib.request
import zipfile
from collections import Counter
from pathlib import Path

RELEASE_ZIP_URLS = [
    "https://github.com/skywind3000/ECDICT/releases/download/1.0.28/ecdict-sqlite-28.zip",
]
RAW_MINI_URL = "https://raw.githubusercontent.com/skywind3000/ECDICT/master/ecdict.mini.csv"
RAW_FULL_URL = "https://raw.githubusercontent.com/skywind3000/ECDICT/master/ecdict.csv"

TARGET_TAGS = {"cet4", "cet6", "ky", "ielts", "toefl", "zk", "gk", "gre"}
VALID_WORD_RE = re.compile(r"^[A-Za-z][A-Za-z\-']{0,44}$")

OUT_PATH = Path(__file__).resolve().parents[1] / "backend" / "core-java" / "src" / "main" / "resources" / "vocab" / "ecdict_exam_subset.csv.gz"


def fetch_csv_text() -> tuple[str, str]:
    # Try full ecdict.csv first for complete cet4/cet6/ky/ielts/toefl coverage; fallback to ecdict.mini.csv
    for name, url in [("ecdict.csv", RAW_FULL_URL), ("ecdict.mini.csv", RAW_MINI_URL)]:
        try:
            print(f"Downloading {name} from {url} ...", flush=True)
            req = urllib.request.Request(url, headers={"User-Agent": "SMLOS-Vocab-Builder/1.0"})
            with urllib.request.urlopen(req, timeout=60) as resp:
                raw = resp.read()
                print(f"Downloaded {name}: {len(raw):,} bytes", flush=True)
                return name, raw.decode("utf-8-sig", errors="replace")
        except Exception as exc:
            print(f"Failed {name}: {exc}", flush=True)
    raise RuntimeError("Could not download ECDICT CSV from GitHub")


def clean_field(val: str | None, max_len: int = 1000) -> str:
    if not val:
        return ""
    return val.replace("\r\n", "\n").replace("\r", "\n").strip()[:max_len]


def main() -> None:
    src_name, csv_text = fetch_csv_text()
    reader = csv.DictReader(io.StringIO(csv_text))
    seen: set[str] = set()
    kept_rows: list[list[str]] = []
    tag_counter: Counter[str] = Counter()

    for row in reader:
        raw_word = (row.get("word") or "").strip()
        if not raw_word or not VALID_WORD_RE.match(raw_word):
            continue
        word_lower = raw_word.lower()
        if word_lower in seen:
            continue

        raw_tags = (row.get("tag") or "").strip().lower().split()
        matched_tags = [t for t in raw_tags if t in TARGET_TAGS]
        if not matched_tags:
            continue

        translation = clean_field(row.get("translation"), 1200)
        if not translation:
            continue

        seen.add(word_lower)
        for t in matched_tags:
            tag_counter[t] += 1

        kept_rows.append([
            raw_word,
            word_lower,
            clean_field(row.get("phonetic"), 128),
            clean_field(row.get("pos"), 128),
            translation,
            clean_field(row.get("definition"), 1200),
            " ".join(sorted(set(matched_tags))),
            clean_field(row.get("collins") or "0", 8) or "0",
            clean_field(row.get("oxford") or "0", 8) or "0",
            clean_field(row.get("bnc") or "0", 12) or "0",
            clean_field(row.get("frq") or "0", 12) or "0",
            clean_field(row.get("exchange"), 512),
        ])

    OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    with gzip.open(OUT_PATH, "wt", encoding="utf-8", newline="", compresslevel=9) as gz:
        writer = csv.writer(gz)
        writer.writerow([
            "word", "word_lower", "phonetic", "pos", "translation",
            "definition", "tags", "collins", "oxford", "bnc", "frq", "exchange",
        ])
        writer.writerows(kept_rows)

    size_kb = OUT_PATH.stat().st_size / 1024.0
    print(f"Source={src_name} | Total exam words={len(kept_rows):,} | Output={OUT_PATH} ({size_kb:.1f} KB)")
    for tag, cnt in sorted(tag_counter.items()):
        print(f"  tag {tag:6s}: {cnt:,}")


if __name__ == "__main__":
    main()
