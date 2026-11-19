#!/usr/bin/env bash
# 合并前核对门禁汇总：用法 merge-check.sh <worktree> [基线分支，默认 github/main]。
# 不要用后台任务或包装命令的退出码判断门禁结果（2026-11-03 #103 因此带着失败合入）。
# 四种模式（platform-spi #96、#80），按 summary.md 首行：
# - 全量（首行不是下面三种，含没有模式行的旧汇总）：14 道全「通过」且失败数为 0、没有跳过。
# - 纯文档：执行的 5 道（commitlint、table-owners、migrations、gitleaks、semgrep）全「通过」，跳过的恰好是另外 9 道；
# - 仅前端：跳过的恰好是 backend-verify、diff-coverage-backend，其余 12 道全「通过」；
# - 仅后端：跳过的恰好是 frontend、diff-coverage-frontend，其余 12 道全「通过」。
# 简化模式下失败数为 0，并用基线上的判定脚本（docs_only.py；仅前端 / 仅后端另用 change_scope.py）独立重新判定
# <基线>...HEAD 仍是同一模式，防止汇总与实际改动不符（例如简化模式跑完后又提交了别的代码）。
s="$1/target/local-ci/summary.md"; BASE=${2:-github/main}
[ -f "$s" ] || { echo "没有 $s"; exit 1; }
ALL="commitlint spotless table-owners migrations script-tests mocks gitleaks trivy-fs semgrep backend-verify images diff-coverage-backend frontend diff-coverage-frontend"
p=$(grep -c '| 通过 |' "$s"); f=$(grep -c '失败' "$s"); k=$(grep -c '| 跳过（' "$s")
mode=$(head -n 1 "$s")
grep '本地 CI 于' "$s"; echo "${mode} pass=$p skip=$k fail=$f head=$(git -C "$1" rev-parse --short HEAD)"
case "$mode" in
  模式：纯文档*) m=docs; LABEL="跳过（纯文档）"; SKIP="spotless script-tests mocks trivy-fs backend-verify images diff-coverage-backend frontend diff-coverage-frontend" ;;
  模式：仅前端*) m=frontend; LABEL="跳过（仅前端）"; SKIP="backend-verify diff-coverage-backend" ;;
  模式：仅后端*) m=backend; LABEL="跳过（仅后端）"; SKIP="frontend diff-coverage-frontend" ;;
  *) [ "$p" = 14 ] && [ "$f" = 0 ] && [ "$k" = 0 ]; exit ;;
esac
name=${mode%%（*}; name=${name#模式：}
n=$(echo $SKIP | wc -w | tr -d ' ')
[ "$p" = $((14 - n)) ] && [ "$k" = "$n" ] && [ "$f" = 0 ] || { echo "${name}模式应为 $((14 - n)) 道通过、$n 道跳过、0 失败"; exit 1; }
for g in $ALL; do
  case " $SKIP " in
    *" $g "*) grep -qF "| $g | $LABEL |" "$s" || { echo "${name}模式下只能跳过约定的 $n 道，$g 不符"; exit 1; } ;;
    *) grep -qF "| $g | 通过 |" "$s" || { echo "${name}模式下 $g 须通过"; exit 1; } ;;
  esac
done
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
git -C "$1" show "$BASE:scripts/ci/docs_only.py" > "$tmp/docs_only.py" 2>/dev/null || { echo "基线 $BASE 上没有 docs_only.py，不能按${name}合并"; exit 1; }
if [ $m = docs ]; then
  (cd "$1" && python3 "$tmp/docs_only.py" "$BASE") || { echo "重新判定 $BASE...HEAD 不是纯文档：须跑全量门禁"; exit 1; }
  exit 0
fi
git -C "$1" show "$BASE:scripts/ci/change_scope.py" > "$tmp/change_scope.py" 2>/dev/null || { echo "基线 $BASE 上没有 change_scope.py，不能按${name}合并"; exit 1; }
actual=$(cd "$1" && python3 "$tmp/change_scope.py" "$BASE" 2>/dev/null | head -n 1)
[ "$actual" = $m ] || { echo "重新判定 $BASE...HEAD 为「${actual:-无法判定}」，与汇总的${name}不符：须按实际模式重跑门禁"; exit 1; }
