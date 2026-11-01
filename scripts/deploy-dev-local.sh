#!/usr/bin/env bash
# 本机 Docker 部署 dev 环境（一期 AWS 就绪前；替代 deploy-dev 工作流的自动部署）。
# 流程：按当前提交构建镜像（标签 = git 短 sha，便于回滚）→ 执行迁移 → 重启 web / worker / 前端 / 网关 → 冒烟。
#
#   scripts/deploy-dev-local.sh            # 部署当前检出的提交（通常先 git switch main && git pull）
#   OBS=1 scripts/deploy-dev-local.sh      # 同时启动可观测性（Grafana 等）
#
# 回滚见 docs/runbook/rollback.md。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"

TAG=$(git rev-parse --short HEAD)
if [ -n "$(git status --porcelain)" ]; then
  TAG="$TAG-dirty"
  echo "警告：工作区有未提交的改动，镜像标签为 ${TAG}" >&2
fi

export SHOP_IMAGE=shop-app:$TAG
export BUYER_WEB_IMAGE=shop-buyer-web:$TAG
export ADMIN_WEB_IMAGE=shop-admin-web:$TAG

PROFILES=(--profile app)
if [ "${OBS:-0}" = "1" ]; then
  PROFILES+=(--profile obs)
  export OTEL_SDK_DISABLED=false
fi

echo "==> 构建镜像（标签 ${TAG}）"
docker compose "${PROFILES[@]}" build migrate buyer-web admin-web

echo "==> 启动依赖并执行迁移"
docker compose up -d mysql redis opensearch
docker compose "${PROFILES[@]}" run --rm migrate

if [ "${OBS:-0}" = "1" ]; then
  # 先起采集端，应用启动后的第一批链路就能送达
  docker compose "${PROFILES[@]}" up -d --no-build lgtm alloy
fi

echo "==> 重启应用"
docker compose "${PROFILES[@]}" up -d --no-build web worker buyer-web admin-web gateway

echo "==> 冒烟"
for _ in $(seq 1 30); do
  if curl -fs http://localhost:8000/healthz >/dev/null && curl -fs http://localhost:8000/ >/dev/null \
    && curl -fs http://localhost:8001/ >/dev/null; then
    echo "部署完成：${TAG}  买家站 http://localhost:8000  管理后台 http://localhost:8001"
    exit 0
  fi
  sleep 5
done
echo "冒烟失败，查看日志：docker compose --profile app logs --tail=200 web buyer-web gateway" >&2
exit 1
