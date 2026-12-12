"""Exercise TASK-018 against disposable local services; creates users and files."""

from argparse import ArgumentParser
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from io import BytesIO
from os import environ
from time import monotonic, sleep
from uuid import uuid4

from docx import Document
import httpx
from minio import Minio
from PIL import Image
from pptx import Presentation
import pypdfium2 as pdfium


def fixtures():
    doc = Document()
    doc.add_heading("TASK-018 Word preview", level=1)
    doc.add_paragraph("Word preview smoke check")
    doc.add_page_break()
    doc.add_paragraph("Word second page")
    docx = BytesIO()
    doc.save(docx)

    slides = Presentation()
    for title in ("TASK-018 slides", "Slide preview smoke check"):
        slide = slides.slides.add_slide(slides.slide_layouts[5])
        slide.shapes.title.text = title
    pptx = BytesIO()
    slides.save(pptx)

    png = BytesIO()
    Image.new("RGB", (48, 32), "navy").save(png, format="PNG")
    pdf = BytesIO()
    with closing(pdfium.PdfDocument.new()) as document:
        document.new_page(width=200, height=300).close()
        document.save(pdf)

    return {
        "sample.docx": docx.getvalue(),
        "sample.pptx": pptx.getvalue(),
        "sample.pdf": pdf.getvalue(),
        "sample.png": png.getvalue(),
        "invalid.docx": b"Not an OOXML package; the original must remain downloadable.\n",
    }


def data(response):
    response.raise_for_status()
    body = response.json()
    assert body["code"] == 0, body
    return body["data"]


def register(client, label):
    suffix = uuid4().hex[:12]
    user = data(client.post("/api/v1/auth/register", json={
        "username": f"v8_{label}_{suffix}",
        "password": f"Check-{suffix}!",
    }))
    return {"Authorization": f"Bearer {user['accessToken']}"}


def preview_url(library, row):
    return f"{library}/files/{row['id']}/preview"


def wait_for_pdf(client, path, headers, marker):
    deadline = monotonic() + 90
    while monotonic() < deadline:
        response = client.get(path, headers=headers)
        if response.status_code == 200:
            assert response.headers["content-type"] == "application/pdf"
            assert response.content.startswith(b"%PDF-")
            with closing(pdfium.PdfDocument(response.content)) as document:
                assert len(document) == 2
                with closing(document[1]) as page, closing(page.get_textpage()) as text_page:
                    assert marker in text_page.get_text_range()
            return response.content
        assert response.status_code == 202, (response.status_code, response.text)
        sleep(0.5)
    raise AssertionError(f"Timed out waiting for a converted PDF at {path}")


def verify(base_url, office_disabled):
    files = fixtures()
    with httpx.Client(base_url=base_url, timeout=15, trust_env=False) as client:
        owner, outsider = register(client, "owner"), register(client, "outsider")
        kb = data(client.post("/api/v1/knowledge-bases", headers=owner, json={"name": "V8 preview verification"}))
        library = f"/api/v1/knowledge-bases/{kb['id']}"
        own_library = data(client.post("/api/v1/knowledge-bases", headers=outsider, json={"name": "Other library"}))
        uploaded = data(client.post(
            library + "/files", headers=owner, params={"autoStage2": "false"},
            files=[("files", (name, payload)) for name, payload in files.items()],
        ))
        assert not uploaded["skipped"], uploaded["skipped"]
        rows = {row["originalFilename"]: row for row in uploaded["uploaded"]}
        assert rows.keys() == files.keys()
        for name, mime in (("sample.pdf", "application/pdf"), ("sample.png", "image/png")):
            response = client.get(preview_url(library, rows[name]), headers=owner)
            assert response.status_code == 200
            assert response.headers["content-type"] == mime
            assert response.content == files[name]
        print("PDF and PNG direct preview: 200, byte-for-byte match", flush=True)

        docx = rows["sample.docx"]
        pptx = rows["sample.pptx"]
        path = preview_url(library, docx)
        assert client.get(path).status_code == 401
        assert client.get(path, headers=outsider).status_code == 403
        foreign_path = preview_url(f"/api/v1/knowledge-bases/{own_library['id']}", docx)
        assert client.get(foreign_path, headers=outsider).status_code == 404
        print("Unauthenticated / no library access / cross-library file: 401 / 403 / 404", flush=True)

        def current_files():
            return {
                row["originalFilename"]: row
                for row in data(client.get(library + "/files", headers=owner))
            }

        def assert_download(row, original):
            response = client.get(f"{library}/files/{row['id']}/download", headers=owner)
            assert response.status_code == 200
            assert response.content == original

        if office_disabled:
            response = client.get(path, headers=owner)
            assert response.status_code == 503, response.text
            assert current_files()["sample.docx"]["previewStatus"] == "IDLE"
            assert_download(docx, files["sample.docx"])
            print("Office disabled: 503, no queued attempt, original still downloadable", flush=True)
            return

        storage = Minio(
            environ.get("SMOKE_MINIO_ENDPOINT", "127.0.0.1:19080"),
            environ["SMOKE_MINIO_ACCESS_KEY"], environ["SMOKE_MINIO_SECRET_KEY"], secure=False,
        )
        bucket = environ.get("SMOKE_MINIO_BUCKET", "smlos-raw-files")
        paths = [path] * 5 + [preview_url(library, pptx)] * 5
        with ThreadPoolExecutor(max_workers=len(paths)) as executor:
            statuses = list(executor.map(lambda url: client.get(url, headers=owner).status_code, paths))
        assert set(statuses[:5]) <= {200, 202} and 202 in statuses[:5], statuses
        assert set(statuses[5:]) <= {200, 202} and 202 in statuses[5:], statuses

        outputs = {
            "sample.docx": wait_for_pdf(client, path, owner, "Word second page"),
            "sample.pptx": wait_for_pdf(client, preview_url(library, pptx), owner, "Slide preview smoke check"),
        }
        published = current_files()
        for name, payload in outputs.items():
            row = published[name]
            assert row["previewStatus"] == "READY"
            path = preview_url(library, row)
            assert client.get(path, headers=owner).content == payload
            prefix = f"kb-previews/{kb['id']}/{row['id']}/"
            keys = [item.object_name for item in storage.list_objects(bucket, prefix=prefix, recursive=True)]
            assert keys == [f"{prefix}{row['previewAttempt']}/preview.pdf"], keys
            print(f"{name}: 202 -> READY, 2 pages with expected text, {len(payload)} bytes, one cached object", flush=True)

        data(client.delete(f"{library}/files/{docx['id']}", headers=owner))
        assert client.get(preview_url(library, docx), headers=owner).status_code == 404
        prefix = f"kb-previews/{kb['id']}/{docx['id']}/"
        assert not list(storage.list_objects(bucket, prefix=prefix, recursive=True))
        print("Deleted Office preview: 404 and cache prefix empty", flush=True)

        invalid = rows["invalid.docx"]
        path = preview_url(library, invalid)
        assert client.get(path, headers=owner).status_code == 202
        deadline = monotonic() + 15
        while monotonic() < deadline:
            response = client.get(path, headers=owner)
            if response.status_code == 503:
                break
            assert response.status_code == 202, (response.status_code, response.text)
            sleep(0.25)
        else:
            raise AssertionError("Invalid Office package did not reach FAILED")
        failed = current_files()["invalid.docx"]
        assert failed["previewStatus"] == "FAILED" and failed["previewAttempt"]
        for _ in range(3):
            assert client.get(path, headers=owner).status_code == 503
        assert current_files()["invalid.docx"]["previewAttempt"] == failed["previewAttempt"]
        assert_download(invalid, files["invalid.docx"])
        print("Invalid Office package: FAILED, 503 during cooldown, original still downloadable", flush=True)


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://127.0.0.1:18019")
    parser.add_argument("--office-disabled", action="store_true")
    args = parser.parse_args()
    verify(args.base_url, args.office_disabled)
