#!/usr/bin/env bash
# 把镜像里 Pandora SAR 带漏洞的依赖换成应用自己的那份（platform-spi #947）：
#   httpclient5 5.6.1  CVE-2026-71290（异步客户端不校验 TLS 主机名），5.6.4 修复
#   spring-* 7.0.8     CVE-2026-59282（spring-beans 数据绑定拒绝服务），7.0.9 修复；五个 Spring jar 要同版本，整组换
# 由 app/Dockerfile 在构建阶段调用；只改镜像里的副本，构建机的 ~/.pandora/mw.sar（vs 上的 Octopus 也在用）与
# deploy/pandora/manifest.sha256 都不动。应用的版本由 Spring Boot BOM 管理（4.1.2 为 5.6.5 与 7.0.10），已随应用下载，不另外联网。
#
#   scripts/patch-pandora-sar.sh <SAR 目录> <应用依赖 jar 目录>
#
# 只认上面的旧版本：atlas-mw 重建 SAR 升级后，这里自动不再替换，届时删掉本脚本与 Dockerfile 里的调用。
# SAR 目录为空（没有暂存 SAR）时什么都不做。应用升级这些依赖后，先按 docs/runbook/b2b-api.md 重跑一次 RPC 接线用例。
set -euo pipefail
SAR=${1:?usage: patch-pandora-sar.sh <sar-dir> <app-lib-dir>}
LIB=${2:?usage: patch-pandora-sar.sh <sar-dir> <app-lib-dir>}
shopt -s nullglob

# replace <artifact> <SAR 里的旧版本> <最低修复版本>
replace() {
  local artifact=$1 old=$2 min=$3 jars version
  if [ ! -f "$SAR/shared/$artifact-$old.jar" ]; then
    echo "patch-pandora-sar: SAR 里没有 $artifact-$old.jar，不用替换"
    return 0
  fi
  jars=("$LIB/$artifact"-[0-9]*.jar)
  if [ "${#jars[@]}" -ne 1 ]; then
    echo "patch-pandora-sar: ${LIB} 里应恰好有一个 $artifact jar，实际 ${#jars[@]} 个" >&2
    return 1
  fi
  version=$(basename "${jars[0]}" .jar)
  version=${version#"$artifact"-}
  if [ "$(printf '%s\n%s\n' "$min" "$version" | sort -V | head -1)" != "$min" ]; then
    echo "patch-pandora-sar: 应用的 $artifact ${version} 低于修复版 ${min}" >&2
    return 1
  fi
  cp "${jars[0]}" "$SAR/shared/"
  rm "$SAR/shared/$artifact-$old.jar"
  echo "patch-pandora-sar: SAR 的 $artifact $old → ${version}"
}

replace httpclient5 5.6.1 5.6.4
for module in aop beans context core expression; do
  replace "spring-$module" 7.0.8 7.0.9
done
