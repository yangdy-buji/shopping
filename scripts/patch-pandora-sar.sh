#!/usr/bin/env bash
# 把镜像里 Pandora SAR 的 httpclient5 5.6.1 换成应用自己的那份（platform-spi #947，CVE-2026-71290：异步客户端不校验 TLS 主机名，5.6.4 修复）。
# 由 app/Dockerfile 在构建阶段调用；只改镜像里的副本，构建机的 ~/.pandora/mw.sar（vs 上的 Octopus 也在用）与
# deploy/pandora/manifest.sha256 都不动。应用的 httpclient5 版本由 Spring Boot BOM 管理（4.1.2 为 5.6.5），已随应用下载，不另外联网。
#
#   scripts/patch-pandora-sar.sh <SAR 目录> <应用依赖 jar 目录>
#
# 只认 5.6.1 这一个版本：atlas-mw 重建 SAR 升级 httpclient5 后，这里自动不再替换，届时删掉本脚本与 Dockerfile 里的调用。
# SAR 目录为空（没有暂存 SAR）时什么都不做。
set -euo pipefail
SAR=${1:?usage: patch-pandora-sar.sh <sar-dir> <app-lib-dir>}
LIB=${2:?usage: patch-pandora-sar.sh <sar-dir> <app-lib-dir>}
VULNERABLE="$SAR/shared/httpclient5-5.6.1.jar"
FIXED_MIN=5.6.4

if [ ! -f "$VULNERABLE" ]; then
  echo "patch-pandora-sar: SAR 里没有 httpclient5-5.6.1.jar，不用替换"
  exit 0
fi
shopt -s nullglob
jars=("$LIB"/httpclient5-[0-9]*.jar)
if [ "${#jars[@]}" -ne 1 ]; then
  echo "patch-pandora-sar: ${LIB} 里应恰好有一个 httpclient5 jar，实际 ${#jars[@]} 个" >&2
  exit 1
fi
name=$(basename "${jars[0]}")
version=${name#httpclient5-}
version=${version%.jar}
if [ "$(printf '%s\n%s\n' "$FIXED_MIN" "$version" | sort -V | head -1)" != "$FIXED_MIN" ]; then
  echo "patch-pandora-sar: 应用的 httpclient5 ${version} 低于修复版 ${FIXED_MIN}" >&2
  exit 1
fi
cp "${jars[0]}" "$SAR/shared/$name"
rm "$VULNERABLE"
echo "patch-pandora-sar: SAR 的 httpclient5 5.6.1 → ${version}"
