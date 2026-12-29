#!/usr/bin/env bash
# 依赖与镜像漏洞扫描（非功能与安全基线 §10“依赖漏洞扫描、镜像扫描，高危阻断发布”；迭代 4 切片 2）。与 CI 的 security 作业同一口径：
#   scripts/security/trivy-scan.sh fs              # 文件系统：Maven / npm 锁文件、Dockerfile 等（HIGH / CRITICAL 且已有修复版本才失败）
#   scripts/security/trivy-scan.sh image <镜像>    # 镜像：系统包与应用依赖
# 已知误报或暂不可修的条目写在仓库根的 .trivyignore（每条必须写理由与复核日期）。结果写到 target/security/。
# 用 docker 运行固定版本的 trivy，不需要本机安装。漏洞库缓存（约 1.6G）放在 worktree 之外、各 worktree 共用：
# 缺省 ~/.cache/shop-ci/trivy-cache，可用 TRIVY_CACHE_DIR 覆盖（2026-11-18 起；此前每个 worktree 的 target/trivy-cache 各存一份）。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

MODE=${1:?usage: trivy-scan.sh fs|image <image>}
TRIVY_IMAGE=${TRIVY_IMAGE:-aquasec/trivy:0.67.2}
OUT=target/security
CACHE=${TRIVY_CACHE_DIR:-$HOME/.cache/shop-ci/trivy-cache}
mkdir -p "$OUT" "$CACHE"
ROOT="$(pwd)"

# shellcheck disable=SC2054  # HIGH,CRITICAL 是 trivy 的单个参数值（逗号分隔），不是数组分隔
common=(--severity HIGH,CRITICAL --ignore-unfixed --exit-code 1 --ignorefile /repo/.trivyignore)

# 漏洞库够新时不联网更新（2026-12-14 门禁提速）：库约 150 MB，门禁机 m6 外网慢时下载要半小时以上、曾超时记失败。
# 缓存里的库下载于 TRIVY_DB_MAX_AGE_HOURS（缺省 168，即 7 天）以内就加 --skip-db-update；每晚全量在 nym6 上设
# TRIVY_DB_MAX_AGE_HOURS=0 强制更新。库不存在、元数据读不出或已超龄时照常下载。
db_fresh() {
  local meta="$CACHE/db/metadata.json" max=${TRIVY_DB_MAX_AGE_HOURS:-168} at
  [ "$max" -gt 0 ] && [ -f "$meta" ] || return 1
  at=$(python3 -c 'import json,sys,datetime as d
t=json.load(open(sys.argv[1]))["DownloadedAt"][:19]
print(int((d.datetime.utcnow()-d.datetime.strptime(t,"%Y-%m-%dT%H:%M:%S")).total_seconds()//3600))' "$meta" 2>/dev/null) || return 1
  [ "$at" -lt "$max" ]
}
if db_fresh; then
  common+=(--skip-db-update)
  [ -d "$CACHE/java-db" ] && common+=(--skip-java-db-update)
fi

case "$MODE" in
  fs)
    docker run --rm \
      -v "$ROOT":/repo:ro -v "$ROOT/$OUT":/out -v "$CACHE":/root/.cache/trivy -w /repo \
      "$TRIVY_IMAGE" fs --scanners vuln,misconfig "${common[@]}" \
      --skip-dirs 'frontend/node_modules' --skip-dirs 'frontend/buyer-web/node_modules' \
      --skip-dirs 'frontend/admin-web/node_modules' --skip-dirs 'frontend/seller-web/node_modules' --skip-dirs 'frontend/api-client/node_modules' \
      --skip-dirs 'frontend/buyer-web/.next' --skip-dirs 'infra' \
      --skip-files 'compose.yaml' \
      --format table --output /out/trivy-fs.txt .
    ;;
  image)
    IMAGE=${2:?usage: trivy-scan.sh image <image>}
    name=$(echo "$IMAGE" | tr '/:' '__')
    docker run --rm \
      -v /var/run/docker.sock:/var/run/docker.sock \
      -v "$ROOT":/repo:ro -v "$ROOT/$OUT":/out -v "$CACHE":/root/.cache/trivy \
      "$TRIVY_IMAGE" image --scanners vuln "${common[@]}" \
      --format table --output /out/trivy-image-"$name".txt "$IMAGE"
    ;;
  *)
    echo "unknown mode: $MODE" >&2
    exit 2
    ;;
esac
