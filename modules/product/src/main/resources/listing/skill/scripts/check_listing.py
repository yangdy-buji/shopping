#!/usr/bin/env python3
"""Local self-check for a Listing Markdown document (listing-md/v1).

Usage: python3 check_listing.py listing.md [schema.json | spec-response.json]

Checks the front matter against a JSON Schema (needs PyYAML and jsonschema; without them
only basic checks run), the section order, GTIN check digits and template placeholders.
By default the generic schema in reference/ is used. For category-specific checks (allowed
values, required attributes and compliance fields) pass the spec's `frontmatterSchema`
saved as a file, or the whole spec response JSON.
The platform's validator is the source of truth: always run validate before submit.
"""
import json
import os
import re
import sys

SECTIONS = ["Title", "Key Features", "Description", "Specifications", "In the Box", "Sources"]
REQUIRED = {"Title", "Key Features", "Description", "Sources"}


def gtin_ok(g):
    if not re.fullmatch(r"\d{12}|\d{13}|\d{14}", g):
        return False
    total = 0
    for i, ch in enumerate(reversed(g[:-1])):
        total += int(ch) * (3 if i % 2 == 0 else 1)
    return (10 - total % 10) % 10 == int(g[-1])


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    text = open(sys.argv[1], encoding="utf-8").read().replace("\r\n", "\n")
    problems = []
    m = re.match(r"\s*---\n(.*?)\n---\n(.*)", text, re.S)
    if not m:
        print("ERROR MD_PARSE_ERROR: front matter must be enclosed in --- lines")
        return 1
    front, body = m.group(1), m.group(2)
    for n, line in enumerate(front.split("\n"), start=2):
        if re.search(r"<[^<>\n]+>", line.split("#", 1)[0]):
            problems.append(f"ERROR placeholder on line {n}: replace <...> with a value from your sources")

    headings = re.findall(r"^##\s+(.+?)\s*$", body, re.M)
    last = -1
    for h in headings:
        if h not in SECTIONS:
            problems.append(f"ERROR SECTION_ORDER: unknown section '{h}'")
            continue
        idx = SECTIONS.index(h)
        if idx < last:
            problems.append(f"ERROR SECTION_ORDER: '{h}' is out of order")
        last = max(last, idx)
    for r in sorted(REQUIRED - set(headings)):
        problems.append(f"ERROR SECTION_MISSING: ## {r}")

    try:
        import yaml  # type: ignore
    except ImportError:
        yaml = None
    if yaml is None:
        for g in re.findall(r"gtin:\s*\"?(\w+)\"?", front):
            if not gtin_ok(g):
                problems.append(f"ERROR GTIN_CHECKSUM_INVALID: {g}")
        print("note: install PyYAML and jsonschema for the full front-matter check")
    else:
        data = yaml.safe_load(front) or {}
        for i, v in enumerate(data.get("variants") or []):
            g = v.get("gtin") if isinstance(v, dict) else None
            if g is not None and not isinstance(g, str):
                problems.append(f"ERROR FIELD_TYPE variants[{i}].gtin: write gtin as a quoted string")
            elif g is not None and not gtin_ok(g):
                problems.append(f"ERROR GTIN_CHECKSUM_INVALID variants[{i}].gtin")
        schema_path = sys.argv[2] if len(sys.argv) > 2 else os.path.join(
            os.path.dirname(__file__), "..", "reference", "listing-md-v1.schema.json")
        try:
            import jsonschema  # type: ignore
            schema = json.load(open(schema_path, encoding="utf-8"))
            if isinstance(schema, dict) and "frontmatterSchema" in schema:
                schema = schema["frontmatterSchema"]  # a saved spec response
            for err in jsonschema.Draft202012Validator(schema).iter_errors(data):
                path = ".".join(str(p) for p in err.absolute_path)
                problems.append(f"ERROR schema {path or '(root)'}: {err.message}")
        except ImportError:
            print("note: install jsonschema for the JSON Schema check")
        except OSError:
            print(f"note: schema not found at {schema_path}")

    for p in problems:
        print(p)
    if not problems:
        print("OK: no local problems found; run validate on the platform next")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
