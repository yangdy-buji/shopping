#!/usr/bin/env bash
# 从任意一台能 ssh 到构建机（vs）的机器（通常是开发机上的 dev-local runner）触发“构建生产镜像并传到生产主机”。
# 同步方式与 staging 部署相同（scripts/deploy-remote.sh：推到远端 refs/deploy/head 后检出，远端不需要 GitHub 凭证），
# 构建机与目录见 deploy/env/prod-build.env。本地须是完整克隆且检出的就是 --sha。
#
#   REGISTRY=<ECR 地址> scripts/release/build-ship-remote.sh --sha <40 位 sha>
#   scripts/release/build-ship-remote.sh --sha <40 位 sha> <ssh 目标>
#
# 只透传 REGISTRY、PROD_REHEARSAL、SHIP_MODE；可发布密钥由构建机自己的 ~/.config/yuanyuan/prod.secrets 提供（build-prod-images.sh）。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

SHA=""
ARGS=()
while [ $# -gt 0 ]; do
  case "$1" in
    --sha) SHA=${2:-}; shift 2 ;;
    -h|--help) sed -n '2,10p' "$0"; exit 2 ;;
    *) ARGS+=("$1"); shift ;;
  esac
done
[[ $SHA =~ ^[0-9a-f]{40}$ ]] || { echo "--sha 须为完整的 40 位提交 sha" >&2; exit 2; }
[ "$(git rev-parse HEAD)" = "$SHA" ] || { echo "拒绝：当前检出 $(git rev-parse HEAD)，不是 ${SHA}" >&2; exit 2; }

envs=()
for v in REGISTRY PROD_REHEARSAL SHIP_MODE; do
  if [ -n "${!v:-}" ]; then envs+=("$v=${!v}"); fi
done
exec bash scripts/deploy-remote.sh prod-build run env ${envs[@]+"${envs[@]}"} bash scripts/release/build-ship.sh --sha "$SHA" ${ARGS[@]+"${ARGS[@]}"}
