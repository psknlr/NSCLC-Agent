"""Assemble the web app for the Android build (the app's assets).

    python android/prepare_web.py --out DIR [--pyodide-dir DIR]

Writes DIR/www/: the static site from web/build.py (the same nsclc_agent
package zip the tests exercise) plus the Pyodide runtime, so the app starts
with no network at all:

* build.json gains ``pyodide_base`` — web/worker.js then loads the runtime
  from ./pyodide/ instead of the jsDelivr CDN;
* index.html drops the external <link>s (Google Fonts, preconnects) — the
  CSS falls back to the system fonts, which carry Chinese on every Android
  device, and a blocked or slow fonts host cannot hold up the first paint.

The Pyodide release is the one web/worker.js names (PYODIDE_VERSION): the npm
package tarball, checked against the sha512 pinned below and cached in
android/.cache/. NPM_CONFIG_REGISTRY selects a registry mirror (the checksum
still applies). --pyodide-dir takes an unpacked npm ``pyodide`` package
instead, for offline builds; its version must match.

Standard library only: app/build.gradle.kts runs this before every build.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import importlib.util
import io
import json
import os
import re
import shutil
import sys
import tarfile
import urllib.request
from pathlib import Path

ANDROID = Path(__file__).resolve().parent
ROOT = ANDROID.parent
WORKER = ROOT / "web" / "worker.js"
CACHE = ANDROID / ".cache"

# npm dist.integrity of each Pyodide release this script may bundle. Bumping
# PYODIDE_VERSION in web/worker.js needs a line here, copied from
# https://registry.npmjs.org/pyodide/<version> (dist.integrity).
PYODIDE_INTEGRITY = {
    "0.27.7": "sha512-RUSVJlhQdfWfgO9hVHCiXoG+nVZQRS5D9FzgpLJ/VcgGBLSAKoPL8kTiOikxbHQm1kRISeWUBdulEgO26qpSRA==",
}
# What loadPyodide() fetches in a classic Web Worker. The rest of the npm
# package (ESM build, typings, source maps, console.html) is not needed.
RUNTIME_FILES = ("pyodide.js", "pyodide.asm.js", "pyodide.asm.wasm",
                 "python_stdlib.zip", "pyodide-lock.json")

NOTICE = """\
Pyodide {version} - https://pyodide.org
License: Mozilla Public License 2.0 - https://www.mozilla.org/MPL/2.0/
Source code: https://github.com/pyodide/pyodide/tree/{version}

The files in this folder are unmodified copies from the npm package
pyodide@{version}. The runtime contains CPython {python} (Python Software
Foundation License - https://docs.python.org/3/license.html) and other
components under their own licenses, listed in the Pyodide repository.
"""

_EXTERNAL_LINK = re.compile(
    r'^[ \t]*<link\b[^>]*\bhref="https?://[^"]*"[^>]*>[ \t]*\r?\n', re.MULTILINE)
_EXTERNAL_LOAD = re.compile(r'<(?:link|script)\b[^>]*\b(?:href|src)="(https?:)?//')


def pyodide_version() -> str:
    match = re.search(r'const PYODIDE_VERSION = "([^"]+)"',
                      WORKER.read_text(encoding="utf-8"))
    if not match:
        raise SystemExit(f"PYODIDE_VERSION not found in {WORKER}")
    return match.group(1)


def integrity(data: bytes) -> str:
    return "sha512-" + base64.b64encode(hashlib.sha512(data).digest()).decode()


def fetch_tarball(version: str) -> bytes:
    expected = PYODIDE_INTEGRITY.get(version)
    if not expected:
        raise SystemExit(
            f"no pinned checksum for pyodide {version}: add its dist.integrity "
            f"from https://registry.npmjs.org/pyodide/{version} to "
            f"PYODIDE_INTEGRITY in {Path(__file__).name}")
    cached = CACHE / f"pyodide-{version}.tgz"
    if cached.is_file() and integrity(cached.read_bytes()) == expected:
        return cached.read_bytes()
    registry = (os.environ.get("NPM_CONFIG_REGISTRY")
                or os.environ.get("npm_config_registry")
                or "https://registry.npmjs.org").rstrip("/")
    url = f"{registry}/pyodide/-/pyodide-{version}.tgz"
    print(f"downloading {url}", file=sys.stderr)
    with urllib.request.urlopen(url, timeout=180) as response:
        data = response.read()
    if integrity(data) != expected:
        raise SystemExit(f"checksum mismatch for {url}: refusing to bundle it")
    CACHE.mkdir(parents=True, exist_ok=True)
    cached.write_bytes(data)
    return data


def read_runtime(version: str, pyodide_dir: Path | None) -> dict[str, bytes]:
    """The runtime files, from an unpacked npm package or the pinned tarball."""
    if pyodide_dir is not None:
        package = json.loads((pyodide_dir / "package.json").read_text(encoding="utf-8"))
        files = {name: (pyodide_dir / name).read_bytes() for name in RUNTIME_FILES}
    else:
        with tarfile.open(fileobj=io.BytesIO(fetch_tarball(version)), mode="r:gz") as tar:
            def member(name: str) -> bytes:
                handle = tar.extractfile(f"package/{name}")
                if handle is None:
                    raise SystemExit(f"pyodide tarball lacks {name}")
                return handle.read()
            package = json.loads(member("package.json"))
            files = {name: member(name) for name in RUNTIME_FILES}
    if package.get("version") != version:
        raise SystemExit(f"pyodide package is {package.get('version')}, "
                         f"web/worker.js expects {version}")
    return files


def strip_external_links(html: str) -> str:
    """Drop every <link> to another host (fonts, preconnects)."""
    return _EXTERNAL_LINK.sub("", html)


def build_site(site: Path) -> dict:
    """web/build.py's site, built without leaving __pycache__ in the sources."""
    previous, sys.dont_write_bytecode = sys.dont_write_bytecode, True
    try:
        spec = importlib.util.spec_from_file_location("nsclc_web_build",
                                                      ROOT / "web" / "build.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module.build(site)
    finally:
        sys.dont_write_bytecode = previous


def check(site: Path) -> None:
    """The app must start offline: fail the build rather than ship a page
    that reaches for the network before the runtime is up."""
    problems = []
    if _EXTERNAL_LOAD.search((site / "index.html").read_text(encoding="utf-8")):
        problems.append("index.html still loads a resource from another host")
    css = (site / "assets" / "app.css").read_text(encoding="utf-8")
    if re.search(r"@import|url\(\s*['\"]?(https?:)?//", css):
        problems.append("app.css loads a resource from another host")
    if "build.pyodide_base" not in (site / "worker.js").read_text(encoding="utf-8"):
        problems.append("worker.js does not read build.json's pyodide_base")
    if json.loads((site / "build.json").read_text(encoding="utf-8")).get("pyodide_base") != "pyodide/":
        problems.append("build.json lacks pyodide_base")
    problems += [f"missing pyodide/{name}" for name in RUNTIME_FILES
                 if not (site / "pyodide" / name).is_file()]
    if problems:
        raise SystemExit("android web assets: " + "; ".join(problems))


def prepare(out: Path, pyodide_dir: Path | None = None) -> dict:
    version = pyodide_version()
    runtime = read_runtime(version, pyodide_dir)   # before touching `out`
    site = out / "www"
    build_site(site)                               # replaces `site`
    (site / ".nojekyll").unlink(missing_ok=True)   # GitHub Pages only

    index = site / "index.html"
    index.write_text(strip_external_links(index.read_text(encoding="utf-8")),
                     encoding="utf-8")

    folder = site / "pyodide"
    folder.mkdir()
    for name, data in runtime.items():
        (folder / name).write_bytes(data)
    python = json.loads(runtime["pyodide-lock.json"])["info"]["python"]
    (folder / "NOTICE.txt").write_text(NOTICE.format(version=version, python=python),
                                       encoding="utf-8")

    meta = json.loads((site / "build.json").read_text(encoding="utf-8"))
    meta.update(pyodide_base="pyodide/", pyodide_version=version)
    (site / "build.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")

    check(site)
    meta["site_bytes"] = sum(p.stat().st_size for p in site.rglob("*") if p.is_file())
    return meta


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--out", required=True, type=Path,
                        help="output folder; the site goes to OUT/www (replaced)")
    parser.add_argument("--pyodide-dir", type=Path,
                        help="an unpacked npm `pyodide` package to bundle instead of "
                             "downloading the pinned tarball")
    args = parser.parse_args(argv)
    print(json.dumps(prepare(args.out.resolve(), args.pyodide_dir), indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
