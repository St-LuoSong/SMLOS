from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo
import pytest

from app.services.office_preview import _validate_package


def _write_zip(path: Path, entries: dict[str, bytes]) -> None:
    with ZipFile(path, "w", compression=ZIP_DEFLATED) as zf:
        for name, data in entries.items():
            zf.writestr(name, data)


def test_validate_package_accepts_clean_docx_with_hyperlink_rel(tmp_path: Path):
    docx = tmp_path / "clean.docx"
    rels = (
        b'<?xml version="1.0" encoding="UTF-8"?>'
        b'<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        b'<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" '
        b'Target="https://example.com" TargetMode="External"/>'
        b"</Relationships>"
    )
    _write_zip(
        docx,
        {
            "word/document.xml": b"<w:document xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'/>",
            "word/_rels/document.xml.rels": rels,
        },
    )
    _validate_package(docx, "docx")


def test_validate_package_rejects_vba_macro_package(tmp_path: Path):
    docx = tmp_path / "macro.docx"
    _write_zip(
        docx,
        {
            "word/document.xml": b"<doc/>",
            "word/vbaProject.bin": b"FAKE_MACRO",
        },
    )
    with pytest.raises(ValueError, match="Unsupported Office content"):
        _validate_package(docx, "docx")


def test_validate_package_rejects_external_non_hyperlink_resource(tmp_path: Path):
    pptx = tmp_path / "ssrf.pptx"
    rels = (
        b'<?xml version="1.0" encoding="UTF-8"?>'
        b'<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        b'<Relationship Id="rId9" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" '
        b'Target="http://169.254.169.254/latest/meta-data/" TargetMode="External"/>'
        b"</Relationships>"
    )
    _write_zip(
        pptx,
        {
            "ppt/presentation.xml": b"<p:presentation xmlns:p='http://schemas.openxmlformats.org/presentationml/2006/main'/>",
            "ppt/_rels/presentation.xml.rels": rels,
        },
    )
    with pytest.raises(ValueError, match="External Office resources are unsupported"):
        _validate_package(pptx, "pptx")


def test_validate_package_rejects_zip_bomb_and_missing_core_part(tmp_path: Path, monkeypatch):
    from app.services import office_preview

    monkeypatch.setattr(office_preview, "_MAX_EXPANDED", 1024)
    big = tmp_path / "bomb.docx"
    _write_zip(big, {"word/document.xml": b"A" * 4096})
    with pytest.raises(ValueError, match="exceeds preview limits"):
        _validate_package(big, "docx")

    missing = tmp_path / "invalid.docx"
    _write_zip(missing, {"hello.txt": b"not a docx"})
    with pytest.raises(KeyError):
        _validate_package(missing, "docx")


def test_validate_package_rejects_encrypted_zip_entry(tmp_path: Path):
    enc = tmp_path / "encrypted.docx"
    with ZipFile(enc, "w") as zf:
        zf.writestr("word/document.xml", b"<doc/>")
        zf.writestr("word/secret.xml", b"cipher")
    # ZipFile.writestr 会把未加密条目的 flag_bits 清零，直接在 Central Directory 头置位 bit 0 模拟真实加密 ZIP 条目
    raw = bytearray(enc.read_bytes())
    cd_pos = raw.find(b"PK\x01\x02", 0)
    assert cd_pos != -1
    raw[cd_pos + 8] |= 0x01
    enc.write_bytes(bytes(raw))
    with pytest.raises(ValueError, match="Unsupported Office content"):
        _validate_package(enc, "docx")
