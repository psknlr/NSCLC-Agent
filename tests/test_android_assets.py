"""The Android app's assets (android/prepare_web.py): the web app with the
Pyodide runtime inside it, so the app starts with no network at all. Runs
offline with a stand-in runtime; the real one is checked by
android/web_smoke.cjs and the Android workflow."""

from __future__ import annotations

import importlib.util
import json
import re
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent

_spec = importlib.util.spec_from_file_location("nsclc_android_prepare",
                                               ROOT / "android" / "prepare_web.py")
prepare_web = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(prepare_web)

EXTERNAL = re.compile(r'<(?:link|script)\b[^>]*\b(?:href|src)="(https?:)?//')


def fake_pyodide(folder: Path, version: str) -> Path:
    """An unpacked npm `pyodide` package with stub runtime files."""
    folder.mkdir()
    (folder / "package.json").write_text(json.dumps({"name": "pyodide", "version": version}))
    for name in prepare_web.RUNTIME_FILES:
        (folder / name).write_bytes(f"stub {name}".encode())
    (folder / "pyodide-lock.json").write_text(
        json.dumps({"info": {"python": "3.12.7", "version": version}}))
    return folder


@pytest.fixture(scope="module")
def built(tmp_path_factory):
    tmp = tmp_path_factory.mktemp("android")
    runtime = fake_pyodide(tmp / "pyodide", prepare_web.pyodide_version())
    return prepare_web.prepare(tmp / "out", runtime), tmp / "out" / "www", runtime


def test_the_web_apps_pyodide_has_a_pinned_checksum():
    worker = (ROOT / "web" / "worker.js").read_text(encoding="utf-8")
    version = re.search(r'PYODIDE_VERSION = "([\d.]+)"', worker).group(1)
    assert prepare_web.pyodide_version() == version
    assert prepare_web.PYODIDE_INTEGRITY.get(version, "").startswith("sha512-")


def test_assets_start_without_the_network(built):
    meta, site, runtime = built
    build = json.loads((site / "build.json").read_text(encoding="utf-8"))
    assert build["pyodide_base"] == "pyodide/" and build["hash"] == meta["hash"]
    assert build["pyodide_version"] == prepare_web.pyodide_version()
    html = (site / "index.html").read_text(encoding="utf-8")
    assert not EXTERNAL.search(html)
    assert "IMPF-AI" in html and 'href="favicon.svg"' in html   # local links stay
    for name in prepare_web.RUNTIME_FILES:
        assert (site / "pyodide" / name).read_bytes() == (runtime / name).read_bytes()
    notice = (site / "pyodide" / "NOTICE.txt").read_text(encoding="utf-8")
    assert "Mozilla Public License 2.0" in notice and "CPython 3.12.7" in notice
    assert not (site / ".nojekyll").exists()
    assert not [p for p in site.rglob("*")
                if p.name == "__pycache__" or p.suffix in {".py", ".pyc"}]


def test_the_web_site_itself_keeps_the_cdn():
    """Only the app's copy changes: web/ still loads Pyodide from jsDelivr."""
    worker = (ROOT / "web" / "worker.js").read_text(encoding="utf-8")
    assert "cdn.jsdelivr.net/pyodide/" in worker and "build.pyodide_base" in worker
    assert EXTERNAL.search((ROOT / "web" / "index.html").read_text(encoding="utf-8"))


def test_a_page_that_reaches_for_the_network_fails_the_build(built, tmp_path):
    site = built[1]
    copy = tmp_path / "www"
    copy.mkdir()
    for name in ("worker.js", "build.json"):
        (copy / name).write_bytes((site / name).read_bytes())
    (copy / "assets").mkdir()
    (copy / "assets" / "app.css").write_bytes((site / "assets" / "app.css").read_bytes())
    (copy / "pyodide").mkdir()
    for name in prepare_web.RUNTIME_FILES:
        (copy / "pyodide" / name).write_bytes(b"")
    html = (site / "index.html").read_text(encoding="utf-8")
    (copy / "index.html").write_text(html, encoding="utf-8")
    prepare_web.check(copy)   # the copy passes as built
    (copy / "index.html").write_text(
        html.replace("</head>", '<script src="https://cdn.example.org/x.js"></script></head>'),
        encoding="utf-8")
    with pytest.raises(SystemExit, match="another host"):
        prepare_web.check(copy)


def test_another_pyodide_release_is_refused_before_writing(tmp_path):
    runtime = fake_pyodide(tmp_path / "pyodide", "0.0.1")
    with pytest.raises(SystemExit, match="expects"):
        prepare_web.prepare(tmp_path / "out", runtime)
    assert not (tmp_path / "out").exists()


def test_only_links_to_other_hosts_are_stripped():
    html = ('<head>\n'
            '  <link rel="preconnect" href="https://fonts.googleapis.com">\n'
            '  <link rel="icon" href="favicon.svg">\n'
            '  <link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Inter" />\n'
            '</head>\n')
    assert prepare_web.strip_external_links(html) == (
        '<head>\n  <link rel="icon" href="favicon.svg">\n</head>\n')
