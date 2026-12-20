#!/usr/bin/env python3
from __future__ import annotations

import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import textwrap

ROOT = pathlib.Path(__file__).resolve().parents[1]
JAVA_ROOT = ROOT / "app" / "src" / "main" / "java"
JS_ASSETS_ROOT = ROOT / "app" / "src" / "main" / "assets" / "aistudio"

PATTERN = re.compile(
    r"val\s+([A-Za-z0-9_]*DOCUMENT_START[A-Za-z0-9_]*)\s*(?::\s*String\s*)?=\s*\"\"\"(.*?)\"\"\"\.trimIndent\(\)",
    re.DOTALL,
)


def check_js_file(node: str, path: pathlib.Path) -> str | None:
    proc = subprocess.run(
        [node, "--check", str(path)],
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        check=False,
    )
    if proc.returncode != 0:
        return f"{path.relative_to(ROOT)}\n{proc.stdout.strip()}"
    return None


def main() -> int:
    node = shutil.which("node")
    if not node:
        print("[FAIL] node is required to syntax-check JavaScript assets", file=sys.stderr)
        return 2

    checked_assets = 0
    checked_embedded = 0
    checked_paths: set[str] = set()
    failures: list[str] = []

    if JS_ASSETS_ROOT.is_dir():
        for path in sorted(JS_ASSETS_ROOT.rglob("*.js")):
            checked_assets += 1
            rel = str(path.relative_to(ROOT))
            checked_paths.add(rel)
            err = check_js_file(node, path)
            if err:
                failures.append(err)

    for path in sorted(JAVA_ROOT.rglob("*.kt")):
        text = path.read_text(encoding="utf-8")
        for match in PATTERN.finditer(text):
            name = match.group(1)
            script = textwrap.dedent(match.group(2)).strip() + "\n"
            checked_embedded += 1
            checked_paths.add(f"{path.relative_to(ROOT)}:{name}")
            with tempfile.NamedTemporaryFile("w", suffix=".js", encoding="utf-8", delete=False) as tmp:
                tmp.write(script)
                tmp_path = pathlib.Path(tmp.name)
            try:
                proc = subprocess.run(
                    [node, "--check", str(tmp_path)],
                    text=True,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                    check=False,
                )
                if proc.returncode != 0:
                    rel = path.relative_to(ROOT)
                    failures.append(f"{rel}:{name}\n{proc.stdout.strip()}")
            finally:
                tmp_path.unlink(missing_ok=True)

    if checked_assets + checked_embedded == 0:
        print("[FAIL] no AI Studio JavaScript assets or DOCUMENT_START blocks found", file=sys.stderr)
        return 3

    required_bootstrap = "app/src/main/assets/aistudio/live/production_bootstrap.js"
    if required_bootstrap not in checked_paths:
        print(
            f"[FAIL] production Live bootstrap JavaScript was not syntax-checked: {required_bootstrap}",
            file=sys.stderr,
        )
        return 4

    if failures:
        print(f"[FAIL] JavaScript syntax errors: {len(failures)}", file=sys.stderr)
        for failure in failures:
            print("\n" + failure, file=sys.stderr)
        return 1

    print(
        f"[OK] JavaScript syntax: {checked_assets} asset files in assets/aistudio/"
        f" + {checked_embedded} embedded DOCUMENT_START blocks"
    )
    print(f"[OK] Production bootstrap syntax checked: {required_bootstrap}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
