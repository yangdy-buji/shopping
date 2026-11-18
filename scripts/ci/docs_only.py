#!/usr/bin/env python3
"""门禁纯文档快速通道的判定（用户 2026-11-18 批准；设计变更 platform-spi #95）。

用法：docs_only.py <基线分支>，在仓库根目录执行。比对 `git diff <基线>...HEAD`：
每个改动文件都在文档白名单内时退出 0（纯文档），否则退出 1；git 出错等无法判定时退出 2。
local-ci.sh 与 merge-check.sh 都只把退出 0 当作纯文档，其余一律按全量门禁处理。

白名单（其余一律不算文档）：
- docs/ 下的 *.md；docs/design/images/ 下另允许 *.png 与 *.jsx（设计图与其交互版源码）；
- 其他位置的 *.md（含各模块 CLAUDE.md），但不含：frontend/、scripts/、.github/、.semgrep/、db/、deploy/ 下的，
  以及路径中带 src/、resources/、target/、node_modules/ 的（这些 .md 会被打包或被测试读取，如发品技能包）。
改动类型：新增 / 修改 / 复制须目标路径在白名单；删除须被删路径在白名单；重命名须新旧路径都在白名单；
类型变更（T）与其他状态一律不算。空 diff 不算纯文档（按全量处理）。
"""
from __future__ import annotations

import subprocess
import sys
from pathlib import PurePosixPath

DENIED_TOP = {"frontend", "scripts", ".github", ".semgrep", "db", "deploy"}
DENIED_SEGMENTS = {"src", "resources", "target", "node_modules"}
DESIGN_IMAGES = ("docs", "design", "images")


def is_doc_path(path: str) -> bool:
    """单个路径是否属于文档白名单。"""
    p = PurePosixPath(path)
    parts = p.parts
    if not parts or any(part in ("", ".", "..") for part in parts):
        return False
    suffix = p.suffix
    dirs = parts[:-1]
    if parts[0] == "docs":
        if suffix == ".md":
            return True
        return dirs[: len(DESIGN_IMAGES)] == DESIGN_IMAGES and len(dirs) == len(DESIGN_IMAGES) and suffix in (".png", ".jsx")
    if suffix != ".md":
        return False
    if parts[0] in DENIED_TOP:
        return False
    return not any(part in DENIED_SEGMENTS for part in dirs)


def parse_name_status(raw: bytes) -> list[tuple[str, list[str]]]:
    """解析 `git diff --name-status -z -M` 的输出：状态\\0路径[\\0新路径]\\0…"""
    fields = raw.decode("utf-8", errors="surrogateescape").split("\0")
    if fields and fields[-1] == "":
        fields.pop()
    entries: list[tuple[str, list[str]]] = []
    i = 0
    while i < len(fields):
        status = fields[i]
        n = 2 if status[:1] in ("R", "C") else 1
        paths = fields[i + 1 : i + 1 + n]
        if len(paths) != n:
            raise ValueError(f"无法解析 git diff 输出：{fields[i:]!r}")
        entries.append((status, paths))
        i += 1 + n
    return entries


def violations(entries: list[tuple[str, list[str]]]) -> list[str]:
    """返回不属于纯文档的改动说明；空列表表示纯文档。空 diff 也算违例（按全量处理）。"""
    if not entries:
        return ["没有改动（空 diff 按全量门禁处理）"]
    bad: list[str] = []
    for status, paths in entries:
        kind = status[:1]
        if kind in ("A", "M"):
            ok = is_doc_path(paths[0])
        elif kind == "D":
            ok = is_doc_path(paths[0])
        elif kind == "R":
            ok = is_doc_path(paths[0]) and is_doc_path(paths[1])
        elif kind == "C":
            ok = is_doc_path(paths[1])
        else:  # T（类型变更，如改成符号链接）、U、X 等
            ok = False
        if not ok:
            bad.append(f"{status}\t" + " -> ".join(paths))
    return bad


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print("用法：docs_only.py <基线分支>", file=sys.stderr)
        return 2
    base = argv[1]
    try:
        raw = subprocess.run(
            ["git", "diff", "--name-status", "-z", "-M", f"{base}...HEAD"],
            check=True,
            capture_output=True,
        ).stdout
        entries = parse_name_status(raw)
    except (subprocess.CalledProcessError, ValueError) as e:
        print(f"无法判定，按全量门禁处理：{e}", file=sys.stderr)
        return 2
    bad = violations(entries)
    if bad:
        print("全量：以下改动不在文档白名单内")
        for line in bad[:20]:
            print("  " + line)
        if len(bad) > 20:
            print(f"  …共 {len(bad)} 项")
        return 1
    print(f"纯文档：{len(entries)} 个文件都在文档白名单内")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
