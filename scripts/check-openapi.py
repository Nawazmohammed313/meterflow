#!/usr/bin/env python3
"""Verify the committed OpenAPI spec matches the controllers in this repo.

Java mode (default): scans every ``@RestController`` under the given
``--java-roots`` for ``@RequestMapping`` + ``@Get/Post/Put/Delete/PatchMapping``
and compares the (method, path) set with ``paths`` in ``--spec`` (YAML).

FastAPI mode (``--fastapi``): scans ``@app.get/post/...`` decorators in a
FastAPI module and compares with ``paths`` in ``--spec`` (JSON).

Fails (exit 1) when an endpoint is in the code but missing from the spec,
or in the spec but not in the code. ``--allow-extra`` lists spec paths
that are deliberately documented although no controller serves them
(e.g. ``/actuator/health``).

Usage:
  python3 scripts/check-openapi.py --spec docs/openapi.yaml --java-roots src
  python3 scripts/check-openapi.py --spec docs/openapi.yaml --java-roots src \\
      --allow-extra GET /actuator/health
  python3 scripts/check-openapi.py --spec invoice-parser/openapi.json \\
      --fastapi invoice-parser/app/main.py
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

import yaml

HTTP_METHODS = ("get", "post", "put", "delete", "patch")

# @RestController, but not @RestControllerAdvice (no word boundary there).
REST_CONTROLLER_RE = re.compile(r"@RestController\b")
# Class-level mapping: first @RequestMapping("...") / @RequestMapping(value = "...").
CLASS_MAPPING_RE = re.compile(r"@RequestMapping\(\s*(?:value\s*=\s*)?\"([^\"]*)\"")
# Method mappings: @GetMapping, @GetMapping("/x"), @GetMapping(value = "/x", ...).
METHOD_MAPPING_RE = re.compile(
    r"@(Get|Post|Put|Delete|Patch)Mapping\s*"
    r"(?:\(\s*(?:value\s*=\s*)?\"([^\"]*)\"[^)]*)?"
)
FASTAPI_ROUTE_RE = re.compile(r"@app\.(get|post|put|delete|patch)\(\s*\"([^\"]+)\"")


def _join(base: str, sub: str) -> str:
    path = (base.rstrip("/") + "/" + sub.lstrip("/")).rstrip("/")
    return path or "/"


def java_routes(roots: list[Path]) -> set[tuple[str, str]]:
    routes: set[tuple[str, str]] = set()
    for root in roots:
        for path in sorted(root.rglob("*.java")):
            text = path.read_text(encoding="utf-8")
            if not REST_CONTROLLER_RE.search(text):
                continue
            class_match = CLASS_MAPPING_RE.search(text)
            base = class_match.group(1) if class_match else ""
            for m in METHOD_MAPPING_RE.finditer(text):
                method = m.group(1).lower()
                sub = m.group(2) or ""
                routes.add((method, _join(base, sub)))
    return routes


def fastapi_routes(module: Path) -> set[tuple[str, str]]:
    text = module.read_text(encoding="utf-8")
    return {(m.group(1), m.group(2)) for m in FASTAPI_ROUTE_RE.finditer(text)}


def spec_routes(spec_path: Path) -> set[tuple[str, str]]:
    if spec_path.suffix == ".json":
        spec = json.loads(spec_path.read_text(encoding="utf-8"))
    else:
        spec = yaml.safe_load(spec_path.read_text(encoding="utf-8"))
    if not isinstance(spec, dict) or "paths" not in spec:
        raise SystemExit(f"{spec_path}: not an OpenAPI document (no top-level 'paths')")
    routes: set[tuple[str, str]] = set()
    for path, item in (spec.get("paths") or {}).items():
        if not isinstance(item, dict):
            continue
        for method in HTTP_METHODS:
            if method in item:
                routes.add((method, path))
    return routes


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--spec", required=True, help="committed OpenAPI spec (YAML or JSON)")
    parser.add_argument("--java-roots", nargs="*", default=[],
                        help="directories to scan for @RestController classes")
    parser.add_argument("--fastapi", default=None,
                        help="FastAPI module to scan for @app routes")
    parser.add_argument("--allow-extra", nargs="*", default=[],
                        metavar="METHOD /path",
                        help="spec endpoints allowed without a controller "
                             "(e.g. GET /actuator/health); pass as METHOD path pairs")
    args = parser.parse_args()

    allowed_extra: set[tuple[str, str]] = set()
    if len(args.allow_extra) % 2 != 0:
        parser.error("--allow-extra takes METHOD path pairs")
        return 2
    for i in range(0, len(args.allow_extra), 2):
        allowed_extra.add((args.allow_extra[i].lower(), args.allow_extra[i + 1]))

    spec_path = Path(args.spec)
    if not spec_path.is_file():
        print(f"spec not found: {spec_path}", file=sys.stderr)
        return 1
    if args.fastapi:
        code = fastapi_routes(Path(args.fastapi))
    elif args.java_roots:
        code = java_routes([Path(r) for r in args.java_roots])
    else:
        parser.error("need --java-roots or --fastapi")
        return 2

    spec = spec_routes(spec_path)
    missing = sorted(code - spec)
    extra = sorted((spec - code) - allowed_extra)
    if allowed_extra - spec:
        print(f"{spec_path}: --allow-extra entries not in the spec (stale allowlist): "
              f"{sorted(allowed_extra - spec)}")
    if missing:
        print(f"{spec_path}: {len(missing)} endpoint(s) in code but missing from spec:")
        for method, path in missing:
            print(f"  MISSING  {method.upper():6} {path}")
    if extra:
        print(f"{spec_path}: {len(extra)} endpoint(s) in spec but not in code:")
        for method, path in extra:
            print(f"  EXTRA    {method.upper():6} {path}")
    if missing or extra:
        return 1
    print(f"OK: spec matches code — {len(code)} endpoint(s) in {spec_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
