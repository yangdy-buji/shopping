#!/usr/bin/env python3
"""迁移前向兼容检查（工程与交付规范 §5“只允许前向兼容的变更”；上线 runbook docs/runbook/release.md 第 2 节）。

N−1 版本的应用要能在 N 版 schema 上运行（回滚不回滚数据库），因此一次发布内禁止：删除 / 重命名表或列、改列类型（MODIFY / CHANGE）、
给已有表加 NOT NULL 且无默认值的列、修改已合并的迁移文件。本脚本检查相对基线分支新增 / 修改的 db/migration/*.sql：

    scripts/ops/check-migrations.py                 # 与 origin/main 比较
    scripts/ops/check-migrations.py origin/main

确属安全的例外（如删除从未被任何已发布版本使用的列、改同一合并请求中新建的表）在该语句上一行写注释
`-- migration-compat: allow <原因>`。只用标准库；退出码 0 通过，1 有违规。
"""

from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
ALLOW = re.compile(r"--\s*migration-compat:\s*allow\b", re.I)

TABLE_RULES = [
    (re.compile(r"^\s*DROP\s+(TABLE|VIEW)\b", re.I), "删除表"),
    (re.compile(r"^\s*RENAME\s+TABLE\b|^\s*ALTER\s+TABLE\s+\S+\s+RENAME\s+(TO|AS)\b", re.I), "重命名表"),
]
# 只对 ALTER TABLE 语句检查（INSERT 等语句的字符串里可能出现 change / drop 等词）
ALTER_RULES = [
    (re.compile(r"\bDROP\s+(COLUMN\s+)?(?!INDEX\b|KEY\b|PRIMARY\b|FOREIGN\b|CHECK\b|CONSTRAINT\b)`?\w+`?\s*(,|;|$)", re.I), "删除列"),
    (re.compile(r"\bRENAME\s+COLUMN\b", re.I), "重命名列"),
    (re.compile(r"\b(MODIFY|CHANGE)\s+(COLUMN\s+)?`?\w+", re.I), "修改列定义（类型 / 长度 / 约束）"),
]
ADD_COLUMN = re.compile(r"\bADD\s+(COLUMN\s+)?`?(\w+)`?\s+([^,;]*)", re.I)


def git(*args: str) -> str:
    return subprocess.run(["git", *args], cwd=REPO, capture_output=True, text=True, check=True).stdout


def statements(sql: str):
    """按分号切分语句，保留每条语句前的注释（用于例外标记）。"""
    buf: list[str] = []
    for line in sql.splitlines():
        buf.append(line)
        if line.rstrip().endswith(";"):
            yield "\n".join(buf)
            buf = []
    if any(x.strip() for x in buf):
        yield "\n".join(buf)


def check_sql(name: str, sql: str) -> list[str]:
    problems = []
    for stmt in statements(sql):
        if ALLOW.search(stmt):
            continue
        code = "\n".join(l for l in stmt.splitlines() if not l.strip().startswith("--"))
        if not code.strip():
            continue
        if re.match(r"\s*CREATE\s+TABLE\b", code, re.I):
            continue  # 新表内部的列定义不受限制
        head = " ".join(code.split())[:120]
        for pattern, label in TABLE_RULES:
            if pattern.search(code):
                problems.append(f"{name}: {label}：{head}")
        if re.match(r"\s*ALTER\s+TABLE\b", code, re.I) and not re.match(r"\s*ALTER\s+TABLE\s+\S+\s+RENAME\s+(TO|AS)\b", code, re.I):
            for pattern, label in ALTER_RULES:
                if pattern.search(code):
                    problems.append(f"{name}: {label}：{head}")
            for m in ADD_COLUMN.finditer(code):
                if m.group(2).upper() in ("INDEX", "KEY", "UNIQUE", "PRIMARY", "CONSTRAINT", "FOREIGN", "FULLTEXT", "SPATIAL"):
                    continue
                definition = m.group(3)
                if re.search(r"\bNOT\s+NULL\b", definition, re.I) and not re.search(r"\bDEFAULT\b|\bAUTO_INCREMENT\b|\bAS\s*\(", definition, re.I):
                    problems.append(f"{name}: 给已有表加 NOT NULL 且无默认值的列 {m.group(2)}")
    return problems


def version_of(path: str):
    m = re.match(r"V(\d+)__", path.rsplit("/", 1)[-1])
    return int(m.group(1)) if m else None


def max_version(listing: str):
    versions = [v for v in (version_of(line.strip()) for line in listing.splitlines()) if v is not None]
    return max(versions) if versions else None


def main() -> int:
    base = sys.argv[1] if len(sys.argv) > 1 else "origin/main"
    try:
        merge_base = git("merge-base", base, "HEAD").strip()
        diff = git("diff", "--name-status", merge_base, "HEAD", "--", "db/migration/")
    except subprocess.CalledProcessError as e:
        print(f"无法与 {base} 比较：{e.stderr.strip()}", file=sys.stderr)
        return 1
    problems: list[str] = []
    checked = 0
    # 版本必须高于目标分支当前的最大版本：并行分支先后合并时，晚合并的低版本迁移会被 Flyway 拒绝（outOfOrder 关闭）
    base_max = max_version(git("ls-tree", "--name-only", base, "db/migration/"))
    for line in diff.splitlines():
        status, *paths = line.split("\t")
        path = paths[-1]
        if not path.endswith(".sql"):
            continue
        if status.startswith(("M", "R", "D")):
            problems.append(f"{path}: 已合并的迁移文件不能修改、重命名或删除（新建一个更高版本的迁移）")
            continue
        checked += 1
        v = version_of(path)
        if v is not None and base_max is not None and v <= base_max:
            problems.append(f"{path}: 版本 {v} 不高于 {base} 上已有的最大版本 {base_max}，请改号为更高版本")
        problems += check_sql(path, (REPO / path).read_text())
    for p in problems:
        print(f"  [FAIL] {p}")
    print(f"迁移前向兼容检查：新增 {checked} 个文件，违规 {len(problems)} 处"
          + ("（确属安全时在语句上一行加 `-- migration-compat: allow <原因>`）" if problems else ""))
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
