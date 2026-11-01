#!/usr/bin/env bash
# 新代码覆盖率门禁（工程与交付规范 §5：新代码行覆盖率 ≥ 70%）：只统计相对基线分支新增或修改的行。
#
#   scripts/diff-coverage.sh backend  [基线分支]   # 先 ./mvnw verify（生成 app/target/site/jacoco-aggregate/jacoco.xml）
#   scripts/diff-coverage.sh frontend [基线分支]   # 先 cd frontend && npm run test:coverage（生成各包 coverage/lcov.info）
#
# 基线分支默认 origin/main；阈值可用 DIFF_COVER_FAIL_UNDER 覆盖。
#
# 后端不计入：各模块的契约包（*/api/*.java）与事件契约库（events/）。它们是按设计先行生成、供并行实现依赖的接口、DTO、
# 枚举与事件（迭代 2 设计变更 #32），行为由实现模块的测试覆盖；契约包中含逻辑的类型（状态迁移判定等）须由实现模块单测。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

MODE=${1:?usage: diff-coverage.sh backend|frontend [compare-branch]}
BASE=${2:-origin/main}
FAIL_UNDER=${DIFF_COVER_FAIL_UNDER:-70}
VERSION=10.6.0
OUT=target/diff-coverage
mkdir -p "$OUT"

if command -v uvx >/dev/null; then
  DIFF_COVER=(uvx -q --from "diff-cover==$VERSION" diff-cover)
else
  DIFF_COVER=(pipx run --spec "diff-cover==$VERSION" diff-cover)
fi

case "$MODE" in
  backend)
    REPORT=app/target/site/jacoco-aggregate/jacoco.xml
    [ -f "$REPORT" ] || { echo "missing $REPORT: run ./mvnw verify first" >&2; exit 1; }
    ROOTS=()
    while IFS= read -r d; do ROOTS+=("$d"); done < <(ls -d */src/main/java */*/src/main/java 2>/dev/null)
    "${DIFF_COVER[@]}" "$REPORT" --compare-branch="$BASE" --src-roots "${ROOTS[@]}" \
      --exclude '*/api/*.java' '*/yuanyuan/events/*' \
      --fail-under="$FAIL_UNDER" --format "markdown:$OUT/backend.md"
    ;;
  frontend)
    # vitest 的 lcov 路径相对各包目录，改写为相对仓库根，才能与 git diff 的路径对上
    COMBINED=$OUT/frontend.lcov
    : > "$COMBINED"
    for f in frontend/*/coverage/lcov.info; do
      pkg=$(dirname "$(dirname "$f")")
      sed "s#^SF:\(.*\)#SF:$pkg/\1#" "$f" >> "$COMBINED"
    done
    [ -s "$COMBINED" ] || { echo "no lcov reports: run npm run test:coverage in frontend/ first" >&2; exit 1; }
    "${DIFF_COVER[@]}" "$COMBINED" --compare-branch="$BASE" \
      --fail-under="$FAIL_UNDER" --format "markdown:$OUT/frontend.md"
    ;;
  *)
    echo "unknown mode: $MODE" >&2
    exit 2
    ;;
esac
