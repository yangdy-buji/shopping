#!/usr/bin/env bash
# 收集业务包产物（平台 SPI 计划 R2）：把 plugins/<模块>/target/plugin/<code>-<版本>/ 拷到目标目录，供镜像（/app/plugins）
# 与本机运行（SHOP_PLUGINS_DIR）使用。先构建：./mvnw -B -DskipTests package（或 -pl plugins/<模块> -am）。
#
#   scripts/collect-plugins.sh <目标目录>
#
# 收 plugins/ 下的包与 scenes/ 下的场景包（平台 SPI 计划 R4），没有 BusinessPlugin 服务登记的模块（接入包公共库）跳过；spi/test-plugins 是测试包，不收。每个包模块必须恰好有一个产物目录，
# 否则失败（防止镜像里悄悄少了包）。目标目录先清空。
set -euo pipefail
cd "$(dirname "$0")/.."

OUT=${1:?usage: collect-plugins.sh <target-dir>}
mkdir -p "$OUT"
find "$OUT" -mindepth 1 -maxdepth 1 -exec rm -rf {} +

count=0
for pom in plugins/*/pom.xml scenes/*/pom.xml; do
  [ -f "$pom" ] || continue
  module=$(dirname "$pom")
  # 只收包模块（有 bmf BusinessPlugin 服务登记，与 plugins/pom.xml 打包 profile 的激活条件一致）；接入包公共库 shop-plugin-kit 不是包（#843）
  [ -f "$module/src/main/resources/META-INF/services/com.yuanyuan.bmf.plugin.BusinessPlugin" ] || continue
  built=()
  for d in "$module"/target/plugin/*/; do
    [ -f "${d}plugin-manifest.json" ] && built+=("${d%/}")
  done
  if [ "${#built[@]}" -ne 1 ]; then
    echo "collect-plugins: ${module} 应有且只有一个产物目录 target/plugin/<code>-<版本>/，实际 ${#built[@]} 个（先 ./mvnw package）" >&2
    exit 1
  fi
  cp -R "${built[0]}" "$OUT/"
  echo "collect-plugins: $(basename "${built[0]}")"
  count=$((count + 1))
done
echo "collect-plugins: ${count} 个包 → ${OUT}"
