#!/usr/bin/env bash
# dev 环境一键重置（工程与交付规范 §6）：清空本机 dev 的 MySQL、Redis、OpenSearch 数据，
# 重新部署（迁移从空库执行），再按文件名顺序导入 db/seed/dev/*.sql 的演示数据。
#
#   scripts/dev-reset.sh          # 交互确认
#   scripts/dev-reset.sh --yes    # 不确认（自动化测试用）
#
# 只作用于 compose 项目 shop（本机 dev）；staging 用 COMPOSE_PROJECT_NAME=shop-staging，不会被本脚本动到。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

PROJECT=shop
CALLER_MOCKS_HOST=${MOCKS_HOST-}
if [ "${COMPOSE_PROJECT_NAME:-$PROJECT}" != "$PROJECT" ]; then
  echo "拒绝执行：本脚本只重置本机 dev（compose 项目 $PROJECT）" >&2
  exit 2
fi

if [ "${1:-}" != "--yes" ]; then
  read -r -p "将删除本机 dev 的全部数据（MySQL、Redis、OpenSearch）。输入 reset 确认: " answer
  [ "$answer" = "reset" ] || { echo "已取消"; exit 1; }
fi

echo "==> 停止并删除 dev 容器与数据卷"
docker compose -p "$PROJECT" --profile app --profile mocks down --volumes --remove-orphans
# 模拟服务在 vs 上时（deploy/env/dev.env 的 MOCKS_HOST，platform-spi #920）一并清空远端 shop-mocks（paypal-mock 落盘状态）
(
  set -a; . deploy/env/dev.env
  # shellcheck source=/dev/null
  [ -f "${SHOP_SECRETS_DIR:-$HOME/.config/yuanyuan}/dev.local.env" ] && . "${SHOP_SECRETS_DIR:-$HOME/.config/yuanyuan}/dev.local.env"
  set +a
  . scripts/lib/deploy-common.sh
  MOCKS_HOST=${CALLER_MOCKS_HOST:-$MOCKS_HOST} derive_mocks
  if [ "$MOCKS_REMOTE" = "1" ]; then
    echo "==> 清空远端模拟服务（${MOCKS_DOCKER_HOST}，项目 ${MOCKS_PROJECT}）"
    mocks_remote_compose down --volumes
  fi
)

echo "==> 重新部署（迁移从空库执行）"
scripts/deploy-dev-local.sh

shopt -s nullglob
seeds=(db/seed/dev/*.sql)
if [ ${#seeds[@]} -gt 0 ]; then
  echo "==> 导入演示数据"
  for f in "${seeds[@]}"; do
    echo "    $f"
    docker compose -p "$PROJECT" exec -T mysql sh -c 'mysql -ushop -p"$MYSQL_PASSWORD" shop' < "$f"
  done
fi
echo "dev 已重置"
