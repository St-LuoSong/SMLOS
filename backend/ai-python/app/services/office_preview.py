"""Resource-bounded OOXML conversion for the dedicated Linux preview worker."""

import hashlib
import os
from pathlib import Path
import signal
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from lxml import etree

from app.services.storage import create_minio_client

_MAX_SOURCE = 50 * 1024 * 1024
_MAX_EXPANDED = 256 * 1024 * 1024
_MAX_PDF = 128 * 1024 * 1024
_PARTS = {"docx": "word/document.xml", "pptx": "ppt/presentation.xml"}


def _validate_package(source: Path, extension: str) -> None:
    # Reject unsupported or active packages before handing them to the Office importer.
    with ZipFile(source) as package:
        entries = package.infolist()
        if len(entries) > 10000 or sum(entry.file_size for entry in entries) > _MAX_EXPANDED:
            raise ValueError("Office package exceeds preview limits")
        package.getinfo(_PARTS[extension])
        parser = etree.XMLParser(resolve_entities=False, no_network=True)
        for entry in entries:
            name = entry.filename.lower()
            if name.endswith("vbaproject.bin") or entry.flag_bits & 1:
                raise ValueError("Unsupported Office content")
            if name.endswith(".rels"):
                if entry.file_size > 2 * 1024 * 1024:
                    raise ValueError("Oversized relationship file")
                relationships = etree.fromstring(package.read(entry), parser)
                for rel in relationships:
                    if (rel.get("TargetMode", "").lower() == "external"
                            and not rel.get("Type", "").endswith("/hyperlink")):
                        raise ValueError("External Office resources are unsupported")


def _convert(source: Path) -> Path:
    directory = source.parent
    command = [
        "nice", "-n", "10", "libreoffice", "--headless", "--norestore", "--nodefault",
        "-env:UserInstallation=" + (directory / "profile").as_uri(),
        "--convert-to", "pdf", "--outdir", str(directory), str(source),
    ]
    # Use a new process group so a timeout also terminates soffice.bin. Do not forward secrets.
    with subprocess.Popen(
        command, cwd=directory, start_new_session=True,
        stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        env={"PATH": "/usr/bin:/bin", "HOME": str(directory), "TMPDIR": str(directory), "LANG": "C.UTF-8"},
    ) as process:
        try:
            result = process.wait(timeout=60)
        except subprocess.TimeoutExpired:
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            raise
    pdf = directory / "preview.pdf"
    if result or not pdf.is_file() or pdf.is_symlink() or pdf.stat().st_size > _MAX_PDF:
        raise ValueError("Office conversion failed")
    with pdf.open("rb") as stream:
        if stream.read(5) != b"%PDF-":
            raise ValueError("Invalid preview output")
    return pdf


def create_preview(*, bucket: str, source_key: str, preview_key: str, extension: str, sha256: str) -> None:
    if extension not in _PARTS:
        raise ValueError("Unsupported preview extension")
    storage = create_minio_client()
    with TemporaryDirectory(prefix="smlos-preview-") as tmp:
        source = Path(tmp) / f"preview.{extension}"
        response = storage.get_object(bucket, source_key)
        try:
            digest = hashlib.sha256()
            with source.open("wb") as out:
                for chunk in response.stream(1024 * 1024):
                    if out.tell() + len(chunk) > _MAX_SOURCE:
                        raise ValueError("Source exceeds preview limit")
                    digest.update(chunk)
                    out.write(chunk)
        finally:
            response.close()
            response.release_conn()
        if digest.hexdigest() != sha256:
            raise ValueError("Source fingerprint changed")
        _validate_package(source, extension)
        pdf = _convert(source)
        storage.fput_object(bucket, preview_key, str(pdf), content_type="application/pdf")
