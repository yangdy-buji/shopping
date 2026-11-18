#!/usr/bin/env bash
# 合并前核对门禁汇总：用法 merge-check.sh <worktree> [基线分支，默认 github/main]。
# 不要用后台任务或包装命令的退出码判断门禁结果（2026-11-03 #103 因此带着失败合入）。
# 两种模式（platform-spi #96）：
# - 全量：14 道全「通过」且失败数为 0。
# - 纯文档（summary.md 首行「模式：纯文档」）：执行的 5 道（commitlint、table-owners、migrations、gitleaks、semgrep）全「通过」，
#   跳过的恰好是另外 9 道，失败数为 0；并用基线上的 scripts/ci/docs_only.py 重新判定 <基线>...HEAD 确为纯文档，
#   防止汇总与实际改动不符（例如纯文档模式跑完后又提交了代码）。
s="$1/target/local-ci/summary.md"; BASE=${2:-github/main}
[ -f "$s" ] || { echo "没有 $s"; exit 1; }
p=$(grep -c '| 通过 |' "$s"); f=$(grep -c '失败' "$s"); k=$(grep -c '| 跳过（纯文档） |' "$s")
mode=$(head -n 1 "$s")
grep '本地 CI 于' "$s"; echo "${mode} pass=$p skip=$k fail=$f head=$(git -C "$1" rev-parse --short HEAD)"
if [ "${mode#模式：纯文档}" = "$mode" ]; then
  [ "$p" = 14 ] && [ "$f" = 0 ] && [ "$k" = 0 ]
  exit
fi
RUN="commitlint table-owners migrations gitleaks semgrep"
SKIP="spotless script-tests mocks trivy-fs backend-verify images diff-coverage-backend frontend diff-coverage-frontend"
[ "$p" = 5 ] && [ "$k" = 9 ] && [ "$f" = 0 ] || { echo "纯文档模式应为 5 道通过、9 道跳过、0 失败"; exit 1; }
for g in $RUN; do grep -qF "| $g | 通过 |" "$s" || { echo "纯文档模式下 $g 须通过"; exit 1; }; done
for g in $SKIP; do grep -qF "| $g | 跳过（纯文档） |" "$s" || { echo "纯文档模式下只能跳过约定的 9 道，$g 不符"; exit 1; }; done
tmp=$(mktemp); trap 'rm -f "$tmp"' EXIT
git -C "$1" show "$BASE:scripts/ci/docs_only.py" > "$tmp" 2>/dev/null || { echo "基线 $BASE 上没有 docs_only.py，不能按纯文档合并"; exit 1; }
(cd "$1" && python3 "$tmp" "$BASE") || { echo "重新判定 $BASE...HEAD 不是纯文档：须跑全量门禁"; exit 1; }
