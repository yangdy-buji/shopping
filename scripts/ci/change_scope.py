#!/usr/bin/env python3
"""门禁按改动范围的模式判定（用户 2026-11-19 批准；设计变更 platform-spi #80）。

用法：change_scope.py <基线分支>，在仓库根目录执行。比对 `git diff --name-status -z -M <基线>...HEAD`，
第一行输出模式：`frontend`（仅前端）、`backend`（仅后端）或 `full`（全量），其后几行是理由；退出 0。
git 出错等无法判定时退出 2（调用方一律按全量处理）。纯文档另由同目录的 docs_only.py 判定，local-ci 先判纯文档、再用本脚本。

每个改动路径归为四类之一：
- 文档：docs_only.is_doc_path 为真，不影响模式；
- 前端：frontend/ 下（含 frontend/ 下的 .md）；
- 后端：其余一切（Java、pom、db、scripts、deploy、.github、根目录配置……）；
- 两端：改了会让对方的测试或门禁结果变化的文件，直接全量：
  · 后端测试读取的前端文件 FRONTEND_READ_BY_BACKEND（OpenAPI 快照由 AppIntegrationTest 比对；admin-web 菜单由
    MenuPermissionAlignmentTest 比对）。改了对外接口必然改 OpenAPI 快照，因此“改了对外接口”一律全量；
  · 前端测试读取的后端文件 backend_read_by_frontend（buyer-web 的政策页测试读 db/migration 里政策页迁移）；
  · 门禁自身 GATE_FILES（scripts/ci/ 与 diff-coverage.sh：改了会改变各道的执行方式）。
新增、修改、复制看目标路径，删除看被删路径，重命名两端都算；类型变更（T）等其他状态一律全量。
全部是前端（可夹文档）为仅前端；全部是后端（可夹文档）为仅后端；其余（两边都有、有“两端”文件、空 diff、全是文档）为全量。

各模式跳过的门禁由 local-ci.sh / merge-check.sh 定义：仅前端跳过 backend-verify、diff-coverage-backend；
仅后端跳过 frontend、diff-coverage-frontend。test_change_scope.py 另有守护：后端测试与前端测试里读对方目录的文件
都须在上面的清单里，新增这类读取而忘了登记会让脚本自测失败。
"""
from __future__ import annotations

import importlib.util
import subprocess
import sys
from pathlib import Path, PurePosixPath

_spec = importlib.util.spec_from_file_location("docs_only", Path(__file__).resolve().parent / "docs_only.py")
docs_only = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(docs_only)

DOC, FRONTEND, BACKEND, BOTH = "doc", "frontend", "backend", "both"

# 后端测试读取的前端文件（前缀匹配）
FRONTEND_READ_BY_BACKEND = (
    "frontend/api-client/openapi/",  # AppIntegrationTest：已提交的 OpenAPI 快照须与代码一致
    "frontend/admin-web/src/menu.tsx",  # MenuPermissionAlignmentTest：后台菜单与权限码对齐
)
# 门禁自身
GATE_FILES = ("scripts/ci/", "scripts/diff-coverage.sh")


def backend_read_by_frontend(path: str) -> bool:
    """前端测试读取的后端文件：buyer-web 政策页测试（policy-cms、policy-seed.generate）读 db/migration 下的政策页迁移。"""
    p = PurePosixPath(path)
    return p.parts[:2] == ("db", "migration") and "policy" in p.name


def classify_path(path: str) -> str:
    if docs_only.is_doc_path(path):
        return DOC
    if any(path == g or (g.endswith("/") and path.startswith(g)) for g in GATE_FILES):
        return BOTH
    if path.startswith("frontend/"):
        return BOTH if any(path.startswith(f) for f in FRONTEND_READ_BY_BACKEND) else FRONTEND
    return BOTH if backend_read_by_frontend(path) else BACKEND


def scope(entries: list[tuple[str, list[str]]]) -> tuple[str, list[str]]:
    """返回 (模式, 理由)。模式为 frontend / backend / full。"""
    if not entries:
        return "full", ["没有改动（空 diff 按全量）"]
    kinds: dict[str, list[str]] = {DOC: [], FRONTEND: [], BACKEND: [], BOTH: []}
    for status, paths in entries:
        kind = status[:1]
        if kind in ("A", "M", "D"):
            checked = [paths[0]]
        elif kind == "R":
            checked = paths
        elif kind == "C":
            checked = [paths[1]]
        else:  # T、U、X 等
            kinds[BOTH].append(f"{status}\t" + " -> ".join(paths))
            continue
        for p in checked:
            kinds[classify_path(p)].append(f"{status}\t{p}")
    if kinds[BOTH]:
        return "full", ["以下改动同时影响前后端或门禁自身："] + kinds[BOTH][:20]
    if kinds[FRONTEND] and kinds[BACKEND]:
        return "full", [f"前端 {len(kinds[FRONTEND])} 项、后端 {len(kinds[BACKEND])} 项都有改动"]
    if kinds[FRONTEND]:
        return "frontend", [f"仅前端：{len(kinds[FRONTEND])} 个前端文件、{len(kinds[DOC])} 个文档"]
    if kinds[BACKEND]:
        return "backend", [f"仅后端：{len(kinds[BACKEND])} 个后端文件、{len(kinds[DOC])} 个文档"] + kinds[BACKEND][:5]
    return "full", ["只有文档（应由 docs_only.py 判为纯文档），按全量"]


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print("用法：change_scope.py <基线分支>", file=sys.stderr)
        return 2
    try:
        raw = subprocess.run(
            ["git", "diff", "--name-status", "-z", "-M", f"{argv[1]}...HEAD"], check=True, capture_output=True
        ).stdout
        entries = docs_only.parse_name_status(raw)
    except (subprocess.CalledProcessError, ValueError) as e:
        print(f"无法判定，按全量门禁处理：{e}", file=sys.stderr)
        return 2
    mode, why = scope(entries)
    print(mode)
    for line in why:
        print("  " + line)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
