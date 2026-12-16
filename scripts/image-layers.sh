#!/usr/bin/env bash
# 比较两个镜像的层（docs/runbook/prod-images.md §5）：按层增量传输时，两版之间只有哈希不同的层要传。
# 用来核对可复现构建是否生效（同一提交连构建两次，应全部相同）、以及一次发版实际变了哪几层。
#
#   scripts/image-layers.sh <旧镜像> <新镜像>      # 如 shop-app:aaaaaaaaaaaa shop-app:bbbbbbbbbbbb
#
# 输出每层一行：序号、相同 / 不同、新镜像该层的哈希，以及“相同 x/y 层”的汇总（层按顺序对齐比较）。
# 退出码：0 比较完成；2 参数错误或镜像不存在。
set -euo pipefail
[ $# -eq 2 ] || { sed -n '2,8p' "$0"; exit 2; }
fmt='{{range .RootFS.Layers}}{{println .}}{{end}}'
OLD=$(docker image inspect -f "$fmt" "$1" 2>/dev/null) || { echo "本机没有镜像 $1" >&2; exit 2; }
NEW=$(docker image inspect -f "$fmt" "$2" 2>/dev/null) || { echo "本机没有镜像 $2" >&2; exit 2; }
i=0; same=0; total=0
while IFS= read -r layer; do
  [ -n "$layer" ] || continue
  i=$((i + 1)); total=$((total + 1))
  prev=$(printf '%s\n' "$OLD" | sed -n "${i}p")
  if [ "$prev" = "$layer" ]; then same=$((same + 1)); mark="相同"; else mark="不同"; fi
  printf '%3d  %s  %s\n' "$i" "$mark" "$layer"
done <<< "$NEW"
echo "相同 ${same}/${total} 层（${2} 对比 ${1}）"
