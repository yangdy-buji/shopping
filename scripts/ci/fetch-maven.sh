#!/usr/bin/env bash
# CI 作业开头先把 Maven 发行包取下来（Maven Wrapper 自己不重试）。直连中央仓库失败 3 次后改走镜像源：GitHub 托管 runner 的个别出口会被
# 中央仓库限流、几分钟内一律失败，只重试没用（2026-12-23 一天遇到两次，platform-spi #944）。
# 走镜像源时把 MVNW_REPOURL 写进 GITHUB_ENV：Wrapper 按下载地址区分安装目录，后续步骤的 mvnw 要用同一个地址才能找到它。
#
# 环境变量（测试用）：MAVEN_FALLBACK_URL（镜像源）、FETCH_MAVEN_WAIT（重试间隔基数，秒）。在仓库根目录运行。
set -uo pipefail
MIRROR=${MAVEN_FALLBACK_URL:-https://maven-central.storage-download.googleapis.com/maven2}
WAIT=${FETCH_MAVEN_WAIT:-10}
for i in 1 2 3; do
  ./mvnw -v -q > /dev/null && exit 0
  echo "从中央仓库下载 Maven 失败（第 $i 次）"; sleep $((i * WAIT))
done
export MVNW_REPOURL=$MIRROR
for i in 1 2 3; do
  if ./mvnw -v -q > /dev/null; then
    echo "改从 $MIRROR 下载成功"
    [ -z "${GITHUB_ENV:-}" ] || echo "MVNW_REPOURL=$MIRROR" >> "$GITHUB_ENV"
    exit 0
  fi
  echo "从 $MIRROR 下载 Maven 失败（第 $i 次）"; sleep $((i * WAIT))
done
exit 1
