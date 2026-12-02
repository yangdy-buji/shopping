#!/usr/bin/env bash
# 镜像漏洞扫描（只报告、不阻断；用户 2026-12-01 同意，platform-spi #933）：local-ci 的 images 道在 SHOP_GATE_IMAGE_SCAN=1 时
# 于删除镜像前调用（每晚全量 nightly-full.sh 设置），逐个镜像跑 scripts/security/trivy-scan.sh image（HIGH / CRITICAL、
# 只报有修复版本的、按 .trivyignore 忽略），明细在 target/security/trivy-image-*.txt，汇总写 <out>/image-scan.md。
# 汇总首行：「镜像扫描：无高危」或「镜像扫描：高危 N 条」或「镜像扫描：未完成」。总是 exit 0。
#
#   scripts/ci/image-scan.sh <out 目录> <镜像> [<镜像> …]
# 环境变量：SHOP_IMAGE_SCAN_TRIVY（替换扫描命令，自测用）；TRIVY_CACHE_DIR 缺省 ~/.cache/shop-gate/trivy-image-cache
# （与轻量段 trivy-fs 的缓存分开，避免与并行的 PR 门禁同时写漏洞库）。
set -uo pipefail
OUT=${1:?usage: image-scan.sh <out> <image>…}; shift
cd "$(git rev-parse --show-toplevel)" || exit 0
mkdir -p "$OUT" target/security
export TRIVY_CACHE_DIR=${TRIVY_CACHE_DIR:-$HOME/.cache/shop-gate/trivy-image-cache}
SCAN=${SHOP_IMAGE_SCAN_TRIVY:-scripts/security/trivy-scan.sh image}
total=0; incomplete=0; rows=""
for img in "$@"; do
  name=$(echo "$img" | tr '/:' '__'); txt="target/security/trivy-image-$name.txt"; rm -f "$txt"
  if ! docker image inspect "$img" >/dev/null 2>&1; then rows+="| $img | 未构建，未扫描 |"$'\n'; incomplete=1; continue; fi
  $SCAN "$img" > "target/security/.scan-$name.log" 2>&1; rc=$?
  n=$(grep -hoE 'Total: [0-9]+' "$txt" 2>/dev/null | awk '{s+=$2} END {print s+0}')
  if [ ! -f "$txt" ] || { [ $rc != 0 ] && [ "$n" = 0 ]; }; then
    rows+="| $img | 扫描失败（target/security/.scan-$name.log） |"$'\n'; incomplete=1
  elif [ "$n" = 0 ]; then rows+="| $img | 无 |"$'\n'
  else rows+="| $img | 高危 $n 条（${txt}） |"$'\n'; total=$((total + n)); fi
done
{
  if [ $total -gt 0 ]; then echo "镜像扫描：高危 $total 条"; elif [ $incomplete = 1 ]; then echo "镜像扫描：未完成"; else echo "镜像扫描：无高危"; fi
  echo; echo "| 镜像 | HIGH / CRITICAL（有修复版本） |"; echo "| --- | --- |"; printf '%s' "$rows"
  for img in "$@"; do f="target/security/trivy-image-$(echo "$img" | tr '/:' '__').txt"
    grep -qE 'Total: [1-9]' "$f" 2>/dev/null && { echo; echo "### $img"; echo '```'; head -c 20000 "$f"; echo '```'; }
  done
} > "$OUT/image-scan.md"
head -n 1 "$OUT/image-scan.md"
exit 0
