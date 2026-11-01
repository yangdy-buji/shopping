#!/usr/bin/env python3
"""表归属校验（工程与交付规范 §2）。

规则：
  1. 迁移脚本名必须为 V{版本}__{owner}__{描述}.sql，owner 必须是已登记的归属方；
     脚本中 CREATE / ALTER / DROP / RENAME 的表必须归属于该 owner。
  2. 迁移中出现的每张表都必须在 db/table-owners.yml 登记，且只登记一次。
  3. 各模块源码（Java、Mapper XML）中以 SQL 方式引用的表必须归属本模块（禁止跨模块访问表、跨模块 join）。
  4. dev 演示数据 db/seed/dev/{序号}_{owner}_{描述}.sql 只能写 owner 自己的表。

只依赖 Python 标准库；退出码非 0 表示失败。
"""
from __future__ import annotations

import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
MIGRATIONS = ROOT / "db" / "migration"
OWNERS_FILE = ROOT / "db" / "table-owners.yml"
SEEDS = ROOT / "db" / "seed" / "dev"
SEED_NAME = re.compile(r"^\d{2}_([a-z][a-z0-9-]*)_[A-Za-z0-9_]+\.sql$")

MIGRATION_NAME = re.compile(r"^V\d+(?:[._]\d+)*__([a-z][a-z0-9-]*)__[A-Za-z0-9_]+\.sql$")
DDL_TABLE = re.compile(
    r"\b(?:CREATE\s+TABLE(?:\s+IF\s+NOT\s+EXISTS)?|ALTER\s+TABLE|DROP\s+TABLE(?:\s+IF\s+EXISTS)?|"
    r"RENAME\s+TABLE|CREATE\s+(?:UNIQUE\s+)?INDEX\s+\w+\s+ON|INSERT\s+INTO|UPDATE|DELETE\s+FROM)\s+`?(\w+)`?",
    re.IGNORECASE,
)
SQL_REF = re.compile(
    r"(?:@TableName\(\s*(?:value\s*=\s*)?\"(\w+)\"|"
    r"\b(?:FROM|JOIN|INTO|UPDATE|TABLE)\s+`?(\w+)`?)",
    re.IGNORECASE,
)
MODULE_ID = re.compile(r"@(?:org\.springframework\.modulith\.)?ApplicationModule\(\s*id\s*=\s*\"([\w-]+)\"")
# SQL 关键字或常见英文词，避免把注释里的 "from the ..." 当成表名
STOPWORDS = {"the", "a", "an", "dual", "select", "where", "set", "values", "if", "exists", "not"}


def strip_sql_comments(sql: str) -> str:
    sql = re.sub(r"/\*.*?\*/", " ", sql, flags=re.S)
    return re.sub(r"--[^\n]*", " ", sql)


def load_owners() -> tuple[dict[str, str], list[str]]:
    """极简 YAML 解析：只支持 'owner:' 加 '  - table' 两级结构。"""
    errors: list[str] = []
    owners: dict[str, str] = {}
    current = None
    for lineno, raw in enumerate(OWNERS_FILE.read_text(encoding="utf-8").splitlines(), 1):
        line = raw.split("#", 1)[0].rstrip()
        if not line.strip():
            continue
        if not line.startswith(" ") and line.endswith(":"):
            current = line[:-1].strip()
        elif line.strip().startswith("- ") and current:
            table = line.strip()[2:].strip()
            if table in owners:
                errors.append(f"table-owners.yml:{lineno}: table '{table}' registered twice")
            owners[table] = current
        else:
            errors.append(f"table-owners.yml:{lineno}: cannot parse '{raw}'")
    return owners, errors


def module_dirs() -> dict[str, list[pathlib.Path]]:
    """Modulith 模块 id → 源码目录；infra 对应 common 与 app。"""
    result: dict[str, list[pathlib.Path]] = {"infra": [ROOT / "common" / "src" / "main", ROOT / "app" / "src" / "main"]}
    for info in ROOT.glob("*/**/src/main/java/**/package-info.java"):
        m = MODULE_ID.search(info.read_text(encoding="utf-8"))
        if m:
            src_main = next(p for p in info.parents if p.name == "main")
            result.setdefault(m.group(1), []).append(src_main)
    return result


def main() -> int:
    owners, errors = load_owners()
    known_owners = set(owners.values()) | set(module_dirs().keys())

    # 规则 1、2：迁移脚本
    for f in sorted(MIGRATIONS.glob("*.sql")):
        m = MIGRATION_NAME.match(f.name)
        if not m:
            errors.append(f"{f.name}: migration name must be V<version>__<owner>__<desc>.sql")
            continue
        owner = m.group(1)
        if owner not in known_owners:
            errors.append(f"{f.name}: unknown owner '{owner}'")
        for table in DDL_TABLE.findall(strip_sql_comments(f.read_text(encoding="utf-8"))):
            table = table.lower()
            if table in STOPWORDS:
                continue
            registered = owners.get(table)
            if registered is None:
                errors.append(f"{f.name}: table '{table}' is not registered in db/table-owners.yml")
            elif registered != owner:
                errors.append(f"{f.name}: table '{table}' belongs to '{registered}', not '{owner}'")

    # 规则 4：dev 演示数据
    for f in sorted(SEEDS.glob("*.sql")) if SEEDS.exists() else []:
        m = SEED_NAME.match(f.name)
        if not m:
            errors.append(f"seed {f.name}: name must be NN_<owner>_<desc>.sql")
            continue
        owner = m.group(1)
        for table in DDL_TABLE.findall(strip_sql_comments(f.read_text(encoding="utf-8"))):
            table = table.lower()
            if table in STOPWORDS:
                continue
            registered = owners.get(table)
            if registered is None:
                errors.append(f"seed {f.name}: table '{table}' is not registered in db/table-owners.yml")
            elif registered != owner:
                errors.append(f"seed {f.name}: table '{table}' belongs to '{registered}', not '{owner}'")

    # 规则 3：模块源码中的表引用
    for module, dirs in module_dirs().items():
        for d in dirs:
            for src in list(d.rglob("*.java")) + list(d.rglob("*.xml")):
                text = src.read_text(encoding="utf-8")
                for m in SQL_REF.finditer(text):
                    table = (m.group(1) or m.group(2) or "").lower()
                    registered = owners.get(table)
                    if registered is not None and registered != module:
                        rel = src.relative_to(ROOT)
                        errors.append(f"{rel}: module '{module}' accesses table '{table}' owned by '{registered}'")

    if errors:
        print("Table ownership check FAILED:")
        for e in errors:
            print("  - " + e)
        return 1
    print(f"Table ownership check passed ({len(owners)} tables).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
