#!/usr/bin/env python3
"""统计 mysqldump 转储（.sql 或 .sql.gz）里每张表的行数，供恢复演练逐表校验（scripts/ops/restore-drill.sh）。

    scripts/ops/dump_row_counts.py backups/full/shop-prod-20261102T103000Z.sql.gz      # 输出：表名<TAB>行数（含 0 行的表）

做法：mysqldump 每条 INSERT 占一行（`INSERT INTO `t` VALUES (...),(...);`）。先去掉单引号字符串字面量（反斜杠转义），剩下的
左括号只可能是行元组的开头（值只会是数字、NULL、0x 十六进制与字符串），左括号个数即行数。CREATE TABLE 出现的表即使没有数据也输出 0。
只用标准库；按字节处理，不解码。
"""

from __future__ import annotations

import gzip
import re
import sys

CREATE = re.compile(rb"^CREATE TABLE `([^`]+)`")
INSERT = re.compile(rb"^INSERT INTO `([^`]+)` VALUES ")
STRING = re.compile(rb"'(?:[^'\\]|\\.)*'", re.S)


def count_rows(path: str) -> dict[str, int]:
    opener = gzip.open if path.endswith(".gz") else open
    counts: dict[str, int] = {}
    with opener(path, "rb") as f:
        for line in f:
            m = CREATE.match(line)
            if m:
                counts.setdefault(m.group(1).decode(), 0)
                continue
            m = INSERT.match(line)
            if m:
                table = m.group(1).decode()
                values = STRING.sub(b"''", line[m.end():])
                counts[table] = counts.get(table, 0) + values.count(b"(")
    return counts


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    for table, n in sorted(count_rows(sys.argv[1]).items()):
        print(f"{table}\t{n}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
