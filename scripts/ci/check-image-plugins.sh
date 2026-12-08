#!/usr/bin/env bash
# 门禁 images 一道（平台 SPI 计划 R2；R4 起含 scenes/ 的场景包）：后端镜像的 /app/plugins 里，plugins/ 与 scenes/ 下每个包模块都有一个带 plugin-manifest.json 的
# <code>-<版本>/ 目录，且没有别的（测试包不进镜像）。用法：scripts/ci/check-image-plugins.sh <镜像>
set -euo pipefail
cd "$(dirname "$0")/../.."
IMAGE=${1:?usage: check-image-plugins.sh <image>}

expected=()
for pom in plugins/*/pom.xml scenes/*/pom.xml; do
  [ -f "$pom" ] || continue
  # 只看包模块（有 bmf BusinessPlugin 服务登记，与 collect-plugins.sh 同口径）；接入包公共库 shop-plugin-kit 不是包（#843）
  [ -f "$(dirname "$pom")/src/main/resources/META-INF/services/com.yuanyuan.bmf.plugin.BusinessPlugin" ] || continue
  code=$(sed -n 's:.*<plugin.code>\(.*\)</plugin.code>.*:\1:p' "$pom" | head -n 1)
  [ -n "$code" ] || { echo "check-image-plugins: $pom 没有 plugin.code" >&2; exit 1; }
  expected+=("$code")
done

actual=$(docker run --rm --entrypoint sh "$IMAGE" -c \
  'cd /app/plugins && for d in */; do [ -f "${d}plugin-manifest.json" ] && echo "${d%/}"; done; true')
echo "check-image-plugins: /app/plugins = $(echo "$actual" | tr '\n' ' ')"

status=0
for code in "${expected[@]}"; do
  echo "$actual" | grep -Eq "^${code}-[0-9]" || { echo "check-image-plugins: 镜像里缺少包 ${code}" >&2; status=1; }
done
n=$(echo "$actual" | grep -c . || true)
if [ "$n" -ne "${#expected[@]}" ]; then
  echo "check-image-plugins: 期望 ${#expected[@]} 个包目录，实际 ${n} 个" >&2
  status=1
fi
exit $status
