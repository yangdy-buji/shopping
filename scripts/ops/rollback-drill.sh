#!/usr/bin/env bash
# 回滚演练（迭代 4 切片 3；docs/runbook/release.md“回滚演练”）：部署指定版本 N → 冒烟 → 回滚到 N−1（不回滚数据库）→ 冒烟
# → 核实 N−1 在 N 版 schema 上正常（web / worker 就绪、N−1 的 migrate 角色 Flyway 校验通过）→ 默认再前滚回 N 并冒烟。
# 与 Docker Compose 部署（dev / staging / 临时项目）配套；ECS 等环境按 runbook 的同名步骤执行。
#
#   scripts/ops/rollback-drill.sh --env staging --to <N 标签> [--from <N−1 标签>] --confirm shop-staging
#   scripts/ops/rollback-drill.sh --env-file /path/drill.env --secrets /path/drill.secrets --to i4ops-n --from 0a15ce5
#
# 参数：
#   --env NAME          读 deploy/env/NAME.env 与 ~/.config/yuanyuan/NAME.secrets（与部署脚本相同）
#   --env-file / --secrets  直接指定（临时演练项目）
#   --to TAG            版本 N 的镜像标签（shop-app / shop-buyer-web / shop-admin-web 同一标签；前端缺该标签时沿用 --front-tag）
#   --from TAG          版本 N−1；缺省取 {env}.releases 中 N 之前的最后一条（部署脚本记录）
#   --front-tag TAG     前端镜像标签（缺省与后端相同；本切片演练前端无变化时可指定 N−1 的标签）
#   --confirm PROJECT   compose 项目名为 shop-staging 时必须显式确认；项目名为 shop（dev）时拒绝执行（dev 上请由协调人手动按 runbook）
#   --no-roll-forward   演练结束停在 N−1（缺省前滚回 N）
#   --skip-deploy       N 已部署（如刚由部署脚本发布），从冒烟开始
# 镜像须已在本机（部署脚本按 git 短 sha 打标签并保留每个环境最近两次部署）；设了 REGISTRY 时先 docker pull。
# 每次切换版本都按该版本 admin-web / buyer-web 镜像的 ExposedPorts 设置网关上游端口并强制重建网关（admin-web 80 ↔ 8080）。
# 回滚后任一步失败（未加 --no-roll-forward）时先尝试前滚恢复到 N 再退出，并打印恢复命令。
# 输出每步耗时，退出码 0 表示演练成功。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"
# shellcheck source=../lib/deploy-common.sh
. scripts/lib/deploy-common.sh

ENV_NAME=""
ENV_FILE=""
SECRETS_FILE=""
TO=""
FROM=""
FRONT_TAG=""
CONFIRM=""
ROLL_FORWARD=1
SKIP_DEPLOY=0

usage() { sed -n '2,25p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --env) ENV_NAME=$2; shift 2 ;;
    --env-file) ENV_FILE=$2; shift 2 ;;
    --secrets) SECRETS_FILE=$2; shift 2 ;;
    --to) TO=$2; shift 2 ;;
    --from) FROM=$2; shift 2 ;;
    --front-tag) FRONT_TAG=$2; shift 2 ;;
    --confirm) CONFIRM=$2; shift 2 ;;
    --no-roll-forward) ROLL_FORWARD=0; shift ;;
    --skip-deploy) SKIP_DEPLOY=1; shift ;;
    -h|--help) usage ;;
    *) echo "未知参数：$1" >&2; usage ;;
  esac
done

SECRETS_DIR=${SHOP_SECRETS_DIR:-$HOME/.config/yuanyuan}
if [ -n "$ENV_NAME" ]; then
  ENV_FILE=${ENV_FILE:-deploy/env/${ENV_NAME}.env}
  SECRETS_FILE=${SECRETS_FILE:-$SECRETS_DIR/${ENV_NAME}.secrets}
fi
[ -n "$ENV_FILE" ] && [ -f "$ENV_FILE" ] || { echo "缺少环境文件（--env 或 --env-file）" >&2; usage; }
[ -n "$TO" ] || { echo "缺少 --to" >&2; usage; }

set -a
# shellcheck source=/dev/null
. "$ENV_FILE"
if [ -n "$SECRETS_FILE" ] && [ -f "$SECRETS_FILE" ]; then
  # shellcheck source=/dev/null
  . "$SECRETS_FILE"
fi
set +a
# 域名方式开启时网关重建须带上推导出的主机名（docs/runbook/domains.md）；演练冒烟仍走旧端口方式（staging 保留）
derive_domains
# 模拟服务位置与浏览器主机名（platform-spi #920）：与部署脚本同一套推导，重建 web / worker / 网关时地址不变
# （staging 在 vs 上：在 vs 的部署目录执行，scripts/deploy-remote.sh staging run scripts/ops/rollback-drill.sh …）
derive_mocks
derive_public_host
# 业务包凭证 SHOP_SECRET_*：重建 web / worker 时同样经 env_file 注入（docs/runbook/spi-plugins.md），否则回滚后包拿不到凭证
if [ -n "$SECRETS_FILE" ] && [ -f "$SECRETS_FILE" ]; then
  export_spi_secrets "${ENV_NAME:-${COMPOSE_PROJECT_NAME:-drill}}"
fi

PROJECT=${COMPOSE_PROJECT_NAME:?环境文件缺少 COMPOSE_PROJECT_NAME}
# 安全闸：compose.yaml 的默认项目名是 shop（dev）。所有 compose 命令显式带 -p，且拒绝 dev、staging 需确认
case "$PROJECT" in
  shop) echo "拒绝对 dev（compose 项目 shop）执行演练：dev 由合并自动部署，演练请用 staging 或临时项目" >&2; exit 2 ;;
  shop-staging) [ "$CONFIRM" = "shop-staging" ] || { echo "对 staging 演练须加 --confirm shop-staging" >&2; exit 2; } ;;
esac

if [ -z "$FROM" ] && [ -n "$ENV_NAME" ] && [ -f "$SECRETS_DIR/${ENV_NAME}.releases" ]; then
  FROM=$(grep -vx "$TO" "$SECRETS_DIR/${ENV_NAME}.releases" | tail -n 1 || true)
fi
[ -n "$FROM" ] || { echo "无法确定 N−1：请用 --from 指定（{env}.releases 没有更早的部署记录）" >&2; exit 2; }
[ "$FROM" != "$TO" ] || { echo "--from 与 --to 相同" >&2; exit 2; }
FRONT_TAG=${FRONT_TAG:-}

BUYER_URL=http://localhost:${BUYER_PORT}
ADMIN_URL=http://localhost:${ADMIN_PORT}
DC=(docker compose -p "$PROJECT" --profile app)
START=$(date +%s)
LOG_STEPS=()

step() { printf '\n==> [%s +%ss] %s\n' "$PROJECT" "$(($(date +%s) - START))" "$1"; LOG_STEPS+=("+$(($(date +%s) - START))s $1"); }

images_for() {
  local tag=$1 front=${FRONT_TAG:-$1} buyer_repo=shop-buyer-web
  # 生产的买家站镜像带 live 可发布密钥，单独的仓库名（scripts/deploy-prod.sh）
  [ "${SHOP_ENV:-}" = "prod" ] && buyer_repo=shop-buyer-web-prod
  export SHOP_IMAGE=${REGISTRY:+$REGISTRY/}shop-app:$tag
  export BUYER_WEB_IMAGE=${REGISTRY:+$REGISTRY/}$buyer_repo:$front
  export ADMIN_WEB_IMAGE=${REGISTRY:+$REGISTRY/}shop-admin-web:$front
  for img in "$SHOP_IMAGE" "$BUYER_WEB_IMAGE" "$ADMIN_WEB_IMAGE"; do
    if ! docker image inspect "$img" >/dev/null 2>&1; then
      if [ -n "${REGISTRY:-}" ]; then docker pull -q "$img" >/dev/null; else echo "本机没有镜像 $img" >&2; exit 1; fi
    fi
  done
}

wait_ready() {
  local _
  for _ in $(seq 1 60); do
    if [ "$(docker inspect -f '{{.State.Health.Status}}' "${PROJECT}-web-1" 2>/dev/null)" = healthy ] \
      && [ "$(docker inspect -f '{{.State.Running}}' "${PROJECT}-worker-1" 2>/dev/null)" = true ]; then
      return 0
    fi
    sleep 5
  done
  echo "web 未就绪或 worker 未运行" >&2
  "${DC[@]}" logs --tail=80 web worker >&2 || true
  return 1
}

worker_started() {
  # worker 无 HTTP 健康检查端口映射：以启动完成日志判断（Spring Boot “Started ShopApplication”），且容器未重启
  local _
  for _ in $(seq 1 60); do
    if docker logs "${PROJECT}-worker-1" 2>&1 | grep -q 'Started ShopApplication'; then
      [ "$(docker inspect -f '{{.RestartCount}}' "${PROJECT}-worker-1")" = 0 ] && return 0
    fi
    sleep 5
  done
  echo "worker 未完成启动" >&2
  docker logs --tail=80 "${PROJECT}-worker-1" >&2 || true
  return 1
}

smoke() {
  scripts/ops/smoke.sh --buyer "$BUYER_URL" --admin "$ADMIN_URL" --retries 5
}

running_image() { docker inspect -f '{{.Config.Image}}' "${PROJECT}-$1-1" 2>/dev/null || echo "-"; }

schema_version() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD:-shop}" "${PROJECT}-mysql-1" \
    mysql -ushop -N -B shop -e "SELECT MAX(version) FROM flyway_schema_history WHERE success = 1" 2>/dev/null || echo "?"
}

up_app() {
  # 网关上游端口按本版本前端镜像推导（admin-web 迭代 4 切片 2 之前监听 80，之后 8080），随网关强制重建生效
  export_gateway_ports
  "${DC[@]}" up -d --no-build --no-deps web worker buyer-web admin-web
  "${DC[@]}" up -d --no-build --no-deps --force-recreate gateway
}

echo "回滚演练：项目 ${PROJECT}，N = ${TO}，N−1 = ${FROM}${FRONT_TAG:+，前端 ${FRONT_TAG}}"
echo "当前运行：web $(running_image web)，worker $(running_image worker)；schema $(schema_version)"

if [ "$SKIP_DEPLOY" = 0 ]; then
  step "部署 N（${TO}）：迁移 → 重启应用"
  images_for "$TO"
  "${DC[@]}" run --rm migrate
  up_app
  wait_ready
  worker_started
fi
SCHEMA_N=$(schema_version)
step "冒烟 N（schema ${SCHEMA_N}）"
smoke

# 回滚之后任一步失败：先尝试前滚恢复到 N（--no-roll-forward 时只打印恢复命令），不把环境停在半途
ROLLED_BACK=0
recover_on_failure() {
  local rc=$? env_cmd
  [ "$rc" -ne 0 ] && [ "$ROLLED_BACK" = 1 ] || return 0
  trap - EXIT
  set +e
  images_for "$TO"
  ADMIN_WEB_PORT=$(frontend_port "$ADMIN_WEB_IMAGE" 8080)
  BUYER_WEB_PORT=$(frontend_port "$BUYER_WEB_IMAGE" 3000)
  env_cmd="set -a; . ${ENV_FILE}${SECRETS_FILE:+; . $SECRETS_FILE}; set +a"
  {
    echo
    echo "演练失败（退出码 ${rc}），环境处于回滚后的 N−1（${FROM}）。手动前滚到 N（不需要迁移）："
    echo "  (${env_cmd}; export SHOP_IMAGE=${SHOP_IMAGE} BUYER_WEB_IMAGE=${BUYER_WEB_IMAGE} ADMIN_WEB_IMAGE=${ADMIN_WEB_IMAGE} ADMIN_WEB_PORT=${ADMIN_WEB_PORT} BUYER_WEB_PORT=${BUYER_WEB_PORT};"
    echo "   docker compose -p ${PROJECT} --profile app up -d --no-build --no-deps web worker buyer-web admin-web &&"
    echo "   docker compose -p ${PROJECT} --profile app up -d --no-build --no-deps --force-recreate gateway)"
  } >&2
  if [ "$ROLL_FORWARD" = 1 ]; then
    echo "==> 自动前滚恢复到 N（${TO}）" >&2
    if up_app && wait_ready && smoke; then
      echo "前滚恢复成功：${PROJECT} 运行 ${TO}" >&2
    else
      echo "前滚恢复失败：按上面的命令与 docs/runbook/release.md 第 5 节手动处理" >&2
    fi
  fi
  exit "$rc"
}
trap recover_on_failure EXIT

step "回滚到 N−1（${FROM}）：只切换应用镜像，不执行迁移、不回滚数据库"
ROLLED_BACK=1
images_for "$FROM"
T0=$(date +%s)
up_app
wait_ready
worker_started
echo "回滚耗时 $(($(date +%s) - T0)) 秒（切换镜像到 web 就绪）"
step "核实 N−1 运行在 N 的 schema 上：web $(running_image web)，worker $(running_image worker)，schema $(schema_version)"
[ "$(schema_version)" = "$SCHEMA_N" ] || { echo "schema 版本变化（不应发生）" >&2; exit 1; }
step "N−1 的 migrate 角色对 N 版 schema 执行 Flyway（库里有 N−1 不认识的更高版本迁移，应校验通过、无迁移可执行）"
"${DC[@]}" run --rm migrate
step "冒烟 N−1"
smoke

if [ "$ROLL_FORWARD" = 1 ]; then
  step "前滚回 N（${TO}）"
  images_for "$TO"
  "${DC[@]}" run --rm migrate
  up_app
  wait_ready
  worker_started
  step "冒烟 N"
  smoke
fi
ROLLED_BACK=0

step "演练成功"
printf '%s\n' "${LOG_STEPS[@]}"
