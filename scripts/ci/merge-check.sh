#!/usr/bin/env bash
# 合并前核对门禁汇总：用法 merge-check.sh <worktree> [基线分支，默认 github/main]。
# 不要用后台任务或包装命令的退出码判断门禁结果（2026-11-03 #103 因此带着失败合入）。
# 五种模式（platform-spi #96、#80、#930），按 summary.md 首行：
# - 全量（首行不是下面四种，含没有模式行的旧汇总）：14 道全「通过」、失败 0、没有跳过（images 见下）。
# - 纯文档：执行的 5 道（commitlint、table-owners、migrations、gitleaks、semgrep）全「通过」，跳过的恰好是另外 9 道；
# - 仅前端：跳过的恰好是 backend-verify、diff-coverage-backend，其余全「通过」；
# - 仅后端：跳过的恰好是 frontend、diff-coverage-frontend，其余全「通过」；
# - 相关含前端（#931）：14 道都执行（images 可按需跳过），backend-verify 只跑了相关测试；同「相关」须在当前 HEAD 上跑。
# - 相关：同仅后端（跳过记「跳过（相关）」），backend-verify 只跑了相关测试；另要求汇总是在当前 HEAD 上跑的（选择与提交绑定）。
# images 按需（#930）：除纯文档外，images 可以记「跳过（未改镜像相关）」，但须用基线上的 change_scope.py --images 重新判定仍为 skip。
# 简化模式下失败数为 0，并用基线上的判定脚本（docs_only.py；其余用 change_scope.py）独立重新判定 <基线>...HEAD，防止汇总与实际改动
# 不符（例如简化模式跑完后又提交了别的代码）。允许汇总比实际更严：汇总为仅后端而实际判为相关时放行（跑的是超集），反之拒绝。
s="$1/target/local-ci/summary.md"; BASE=${2:-github/main}
[ -f "$s" ] || { echo "没有 $s"; exit 1; }
ALL="commitlint spotless table-owners migrations script-tests mocks gitleaks trivy-fs semgrep backend-verify images diff-coverage-backend frontend diff-coverage-frontend"
IMAGES_LABEL="跳过（未改镜像相关）"
p=$(grep -c '| 通过 |' "$s"); f=$(grep -c '失败' "$s"); k=$(grep -c '| 跳过（' "$s")
mode=$(head -n 1 "$s")
grep '本地 CI 于' "$s"; echo "${mode} pass=$p skip=$k fail=$f head=$(git -C "$1" rev-parse --short HEAD)"
case "$mode" in
  模式：纯文档*) m=docs; LABEL="跳过（纯文档）"; SKIP="spotless script-tests mocks trivy-fs backend-verify images diff-coverage-backend frontend diff-coverage-frontend" ;;
  模式：仅前端*) m=frontend; LABEL="跳过（仅前端）"; SKIP="backend-verify diff-coverage-backend" ;;
  模式：仅后端*) m=backend; LABEL="跳过（仅后端）"; SKIP="frontend diff-coverage-frontend" ;;
  模式：相关含前端*) m=related-frontend; LABEL=""; SKIP="" ;;
  模式：相关*) m=related; LABEL="跳过（相关）"; SKIP="frontend diff-coverage-frontend" ;;
  *) m=full; LABEL=""; SKIP="" ;;
esac
name=全量; [ $m = full ] || { name=${mode%%（*}; name=${name#模式：}; }
[ "$f" = 0 ] || { echo "${name}模式有失败的道"; exit 1; }
n=$(echo $SKIP | wc -w | tr -d ' ')
images_skipped=0
for g in $ALL; do
  case " $SKIP " in
    *" $g "*) grep -qF "| $g | $LABEL |" "$s" || { echo "${name}模式下只能跳过约定的 $n 道，$g 不符"; exit 1; } ;;
    *)
      if [ $g = images ] && grep -qF "| images | $IMAGES_LABEL |" "$s"; then images_skipped=1; continue; fi
      grep -qF "| $g | 通过 |" "$s" || { echo "${name}模式下 $g 须通过"; exit 1; } ;;
  esac
done
[ "$p" = $((14 - n - images_skipped)) ] && [ "$k" = $((n + images_skipped)) ] \
  || { echo "${name}模式应为 $((14 - n - images_skipped)) 道通过、$((n + images_skipped)) 道跳过、0 失败"; exit 1; }
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
if [ $images_skipped = 1 ]; then
  git -C "$1" show "$BASE:scripts/ci/change_scope.py" > "$tmp/change_scope.py" 2>/dev/null \
    && git -C "$1" show "$BASE:scripts/ci/docs_only.py" > "$tmp/docs_only.py" 2>/dev/null \
    || { echo "基线 $BASE 上没有判定脚本，images 不能跳过"; exit 1; }
  img=$(cd "$1" && python3 "$tmp/change_scope.py" --images "$BASE" 2>/dev/null | head -n 1)
  [ "$img" = skip ] || { echo "重新判定 $BASE...HEAD 需要构建镜像（判定为「${img:-无法判定}」），images 不能跳过：须重跑门禁"; exit 1; }
fi
[ $m = full ] && exit 0
git -C "$1" show "$BASE:scripts/ci/docs_only.py" > "$tmp/docs_only.py" 2>/dev/null || { echo "基线 $BASE 上没有 docs_only.py，不能按${name}合并"; exit 1; }
if [ $m = docs ]; then
  (cd "$1" && python3 "$tmp/docs_only.py" "$BASE") || { echo "重新判定 $BASE...HEAD 不是纯文档：须跑全量门禁"; exit 1; }
  exit 0
fi
git -C "$1" show "$BASE:scripts/ci/change_scope.py" > "$tmp/change_scope.py" 2>/dev/null || { echo "基线 $BASE 上没有 change_scope.py，不能按${name}合并"; exit 1; }
actual=$(cd "$1" && python3 "$tmp/change_scope.py" "$BASE" 2>/dev/null | head -n 1)
if [ $m = related ] || [ $m = related-frontend ]; then
  ran=$(sed -n 's/.*本地 CI 于 .* 在 \([0-9a-f]*\) 上运行.*/\1/p' "$s" | tail -n 1)
  # 之后只追加了文档提交仍可（与其他模式一致）；夹了代码则测试选择可能已变
  docs_since=0
  if [ -n "$ran" ] && git -C "$1" merge-base --is-ancestor "$ran" HEAD 2>/dev/null; then
    (cd "$1" && git diff --name-only -z "$ran" HEAD | python3 -c "
import sys; sys.path.insert(0, '$tmp'); import docs_only
paths = [p for p in sys.stdin.buffer.read().decode('utf-8', 'surrogateescape').split(chr(0)) if p]
sys.exit(0 if all(docs_only.is_doc_path(p) for p in paths) else 1)") && docs_since=1
  fi
  [ $docs_since = 1 ] \
    || { echo "相关模式的汇总须在当前 HEAD 上跑（汇总 ${ran:-无}，HEAD $(git -C "$1" rev-parse --short HEAD)，其间有非文档提交）：测试选择与提交绑定，须重跑门禁"; exit 1; }
fi
ok=0
[ "$actual" = $m ] && ok=1
[ $m = backend ] && [ "$actual" = related ] && ok=1  # 仅后端跑的是相关的超集
[ $m = related-frontend ] && [ "$actual" = related ] && ok=1  # 相关含前端多跑了前端两道，是相关的超集
[ $ok = 1 ] || { echo "重新判定 $BASE...HEAD 为「${actual:-无法判定}」，与汇总的${name}不符：须按实际模式重跑门禁"; exit 1; }
