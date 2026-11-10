#!/usr/bin/env python3
"""表归属校验（工程与交付规范 §2）。

规则：
  1. 迁移脚本名必须为 V{版本}__{owner}__{描述}.sql，owner 必须是已登记的归属方；
     脚本中 CREATE / ALTER / DROP / RENAME 的表必须归属于该 owner。
  2. 迁移中出现的每张表都必须在 db/table-owners.yml 登记，且只登记一次。
  3. 各模块源码（Java、Mapper XML）中以 SQL 方式引用的表必须归属本模块（禁止跨模块访问表、跨模块 join）。
  4. dev 演示数据 db/seed/dev/{序号}_{owner}_{描述}.sql 只能写 owner 自己的表。
  5. 跨模块只读例外（用户决定 #4，db/readonly-exceptions.yml）：只允许 report 模块；只在
     com/yuanyuan/report/infrastructure/readonly/ 包内、只读登记的表、不得出现写语句。其他模块与 report 的其余代码仍按规则 3。

用法：check-table-owners.py [仓库根目录]（缺省为脚本所在仓库；参数供自测 fixture 使用）。

只依赖 Python 标准库；退出码非 0 表示失败。
"""
from __future__ import annotations

import pathlib
import re
import sys

ROOT = pathlib.Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else pathlib.Path(__file__).resolve().parent.parent
MIGRATIONS = ROOT / "db" / "migration"
OWNERS_FILE = ROOT / "db" / "table-owners.yml"
EXCEPTIONS_FILE = ROOT / "db" / "readonly-exceptions.yml"
SEEDS = ROOT / "db" / "seed" / "dev"
# 只读例外：唯一允许的模块与其只读包（用户决定 #4）
READONLY_MODULE = "report"
READONLY_PACKAGE = "com/yuanyuan/report/infrastructure/readonly/"
# 只读包中字符串常量里不得出现的写 / 加锁语句（SQL 关键字按仓库约定大写）
WRITE_SQL = re.compile(r"\b(INSERT|UPDATE|DELETE|REPLACE|TRUNCATE|ALTER|DROP|CREATE|GRANT|LOCK|MERGE|UPSERT)\b")
STRING_LITERAL = re.compile(r'"""(.*?)"""|"((?:[^"\\\n]|\\.)*)"', re.S)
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
    """去掉注释与字符串字面量（一次扫描，互不误伤）：政策页正文这类种子文本里的 “update this statement” 不是 SQL。"""
    return re.sub(r"'(?:[^']|'')*'|--[^\n]*|/\*.*?\*/", " ", sql, flags=re.S)


def load_owners(path: pathlib.Path = OWNERS_FILE) -> tuple[dict[str, str], list[str]]:
    """极简 YAML 解析：只支持 'owner:' 加 '  - table' 两级结构（# 之后为注释）。"""
    errors: list[str] = []
    owners: dict[str, str] = {}
    current = None
    if not path.exists():
        return owners, errors
    for lineno, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        line = raw.split("#", 1)[0].rstrip()
        if not line.strip():
            continue
        if not line.startswith(" ") and line.endswith(":"):
            current = line[:-1].strip()
        elif line.strip().startswith("- ") and current:
            table = line.strip()[2:].strip()
            if table in owners:
                errors.append(f"{path.name}:{lineno}: table '{table}' registered twice")
            owners[table] = current
        else:
            errors.append(f"{path.name}:{lineno}: cannot parse '{raw}'")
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


def load_readonly_exceptions(owners: dict[str, str]) -> tuple[set[str], list[str]]:
    """规则 5：读取只读例外清单，返回 report 可只读的其他模块表。"""
    entries, errors = load_owners(EXCEPTIONS_FILE)
    allowed: set[str] = set()
    for table, module in entries.items():
        if module != READONLY_MODULE:
            errors.append(f"readonly-exceptions.yml: only module '{READONLY_MODULE}' may have read-only exceptions, found '{module}'")
            continue
        registered = owners.get(table)
        if registered is None:
            errors.append(f"readonly-exceptions.yml: table '{table}' is not registered in db/table-owners.yml")
        elif registered == READONLY_MODULE:
            errors.append(f"readonly-exceptions.yml: table '{table}' already belongs to '{READONLY_MODULE}'")
        else:
            allowed.add(table)
    return allowed, errors


def readonly_write_statements(text: str) -> list[str]:
    """只读包源码中字符串常量里的写 / 加锁语句关键字。"""
    found: list[str] = []
    for m in STRING_LITERAL.finditer(text):
        literal = m.group(1) if m.group(1) is not None else m.group(2)
        found.extend(WRITE_SQL.findall(literal or ""))
    return found


def main() -> int:
    owners, errors = load_owners()
    readonly_tables, exception_errors = load_readonly_exceptions(owners)
    errors.extend(exception_errors)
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
                rel = src.relative_to(ROOT)
                in_readonly = module == READONLY_MODULE and READONLY_PACKAGE in src.as_posix()
                if in_readonly:
                    for keyword in sorted(set(readonly_write_statements(text))):
                        errors.append(f"{rel}: read-only package must not contain write statement '{keyword}'")
                for m in SQL_REF.finditer(text):
                    table = (m.group(1) or m.group(2) or "").lower()
                    registered = owners.get(table)
                    if registered is None or registered == module:
                        continue
                    if in_readonly and table in readonly_tables:
                        continue
                    hint = " (not in db/readonly-exceptions.yml)" if in_readonly else ""
                    errors.append(f"{rel}: module '{module}' accesses table '{table}' owned by '{registered}'{hint}")

    if errors:
        print("Table ownership check FAILED:")
        for e in errors:
            print("  - " + e)
        return 1
    print(f"Table ownership check passed ({len(owners)} tables, {len(readonly_tables)} read-only exceptions for report).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
