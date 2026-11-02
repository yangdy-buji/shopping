#!/usr/bin/env bash
# 本机 Docker 部署 dev 或 staging（一期 AWS 就绪前）。合并到 main 后由自托管 runner 的 deploy-dev 工作流执行，
# 每周四由 deploy-staging 工作流部署 staging；也可手动执行。
# 流程：按当前提交构建镜像（标签 = git 短 sha，便于回滚）→ 执行迁移 → 重启 web / worker / 前端 / 网关 → 冒烟。
#
#   scripts/deploy-dev-local.sh                       # 部署当前检出的提交到 dev（通常先 git switch main && git pull）
#   OBS=1 scripts/deploy-dev-local.sh                 # dev 同时启动可观测性（Grafana 等）
#   DEPLOY_ENV=staging scripts/deploy-dev-local.sh    # 部署到 staging（端口 9000 / 9001，独立数据）
#
# 环境差异只在 deploy/env/{dev,staging}.env（compose 项目名、端口、SHOP_ENV），不放密钥。
# 回滚见 docs/runbook/rollback.md。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"

DEPLOY_ENV=${DEPLOY_ENV:-dev}
ENV_FILE=deploy/env/${DEPLOY_ENV}.env
[ -f "$ENV_FILE" ] || { echo "未知环境 ${DEPLOY_ENV}：缺少 ${ENV_FILE}" >&2; exit 2; }
set -a
# shellcheck source=/dev/null
. "$ENV_FILE"
set +a
# 密钥与初始管理员密码：首次部署时生成，存在仓库外（本机手动部署与自托管 runner 共用同一份）
SECRETS_DIR=${SHOP_SECRETS_DIR:-$HOME/.config/yuanyuan}
SECRETS_FILE=$SECRETS_DIR/${DEPLOY_ENV}.secrets
if [ ! -f "$SECRETS_FILE" ]; then
  mkdir -p "$SECRETS_DIR" && chmod 700 "$SECRETS_DIR"
  umask 077
  {
    echo "SHOP_DATA_KEY=$(openssl rand -base64 32)"
    echo "SHOP_HMAC_KEY=$(openssl rand -base64 32)"
    echo "BOOTSTRAP_ADMIN_EMAIL=admin@example.test"
    echo "BOOTSTRAP_ADMIN_PASSWORD=$(openssl rand -base64 18 | tr -d '/+=' | cut -c1-20)"
  } > "$SECRETS_FILE"
  echo "已生成 ${DEPLOY_ENV} 的密钥与初始管理员密码：${SECRETS_FILE}（管理后台首次登录用其中的邮箱与密码，并绑定 TOTP）"
fi
# 后加入的密钥：已有的 secrets 文件缺哪项补哪项（只追加，不改已有值）
if ! grep -q '^MINIO_ROOT_USER=' "$SECRETS_FILE"; then
  umask 077
  {
    echo "MINIO_ROOT_USER=shop-${DEPLOY_ENV}"
    echo "MINIO_ROOT_PASSWORD=$(openssl rand -base64 24 | tr -d '/+=' | cut -c1-32)"
  } >> "$SECRETS_FILE"
  echo "已为 ${DEPLOY_ENV} 生成对象存储（MinIO）凭证：${SECRETS_FILE}"
fi
if ! grep -q '^STRIPE_WEBHOOK_SECRET=' "$SECRETS_FILE"; then
  # stripe-mock 阶段的 webhook 签名密钥（演示脚本据此自签 payment_intent.succeeded）；切换真实 Stripe 测试环境时改为
  # stripe listen / Dashboard 给出的 whsec_…，并同时设 STRIPE_BASE_URL 与 STRIPE_API_KEY（docs/runbook/stripe-test-mode.md）
  umask 077
  echo "STRIPE_WEBHOOK_SECRET=whsec_$(openssl rand -hex 24)" >> "$SECRETS_FILE"
  echo "已为 ${DEPLOY_ENV} 生成 Stripe webhook 签名密钥：${SECRETS_FILE}"
fi
if ! grep -q '^EASYPOST_WEBHOOK_SECRET=' "$SECRETS_FILE"; then
  # easypost-mock 阶段的 webhook 签名密钥（模拟服务据此给轨迹 webhook 签名，后端据此验签）；切换真实 EasyPost 测试环境时
  # 改为创建 webhook 时设置的 webhook_secret，并同时设 EASYPOST_BASE_URL 与 EASYPOST_API_KEY（docs/runbook/easypost-test-mode.md）
  umask 077
  echo "EASYPOST_WEBHOOK_SECRET=$(openssl rand -hex 32)" >> "$SECRETS_FILE"
  echo "已为 ${DEPLOY_ENV} 生成 EasyPost webhook 签名密钥：${SECRETS_FILE}"
fi
if ! grep -q '^SUPPORT_TOOL_STUB_SECRET=' "$SECRETS_FILE"; then
  # 外部客服工具通用桩的共享密钥（webhook 与侧栏请求 HMAC 验签）；选定 Gorgias / Zendesk 后改为对应工具的密钥（迭代 3 决定 #3）
  umask 077
  echo "SUPPORT_TOOL_STUB_SECRET=$(openssl rand -hex 32)" >> "$SECRETS_FILE"
  echo "已为 ${DEPLOY_ENV} 生成客服工具桩共享密钥：${SECRETS_FILE}"
fi
set -a
# shellcheck source=/dev/null
. "$SECRETS_FILE"
set +a

if [ "${OBS:-0}" = "1" ] && [ "$DEPLOY_ENV" != "dev" ]; then
  echo "可观测性栈（OBS=1）只在 dev 上启动" >&2
  exit 2
fi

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

echo "==> [${DEPLOY_ENV}] 构建镜像（标签 ${TAG}，compose 项目 ${COMPOSE_PROJECT_NAME}）"
# easypost-mock 是本仓库构建的镜像（不同于拉取的 stripe-mock）：随部署重建，server.mjs 的改动才会生效
docker compose "${PROFILES[@]}" build migrate buyer-web admin-web easypost-mock

echo "==> 启动依赖并执行迁移"
docker compose up -d mysql redis opensearch mailpit minio stripe-mock easypost-mock
docker compose "${PROFILES[@]}" run --rm migrate

if [ "${OBS:-0}" = "1" ]; then
  # 先起采集端，应用启动后的第一批链路就能送达
  docker compose "${PROFILES[@]}" up -d --no-build lgtm alloy
fi

echo "==> 重启应用"
docker compose "${PROFILES[@]}" up -d --no-build web worker buyer-web admin-web
# 网关配置是单文件挂载：git 更新文件会换 inode，运行中的容器仍看到旧文件（nginx -s reload 读不到新配置），
# 内容变化也不会触发 compose 重建，所以每次部署强制重建网关（无状态，秒级）
docker compose "${PROFILES[@]}" up -d --no-build --force-recreate gateway

echo "==> 冒烟"
for _ in $(seq 1 30); do
  if curl -fs "http://localhost:${BUYER_PORT}/healthz" >/dev/null && curl -fs "http://localhost:${BUYER_PORT}/" >/dev/null \
    && curl -fs "http://localhost:${ADMIN_PORT}/" >/dev/null \
    && curl -fs "http://localhost:${BUYER_PORT}/.well-known/agent-skills.json" >/dev/null; then
    echo "部署完成：${DEPLOY_ENV} ${TAG}  买家站 http://localhost:${BUYER_PORT}  管理后台 http://localhost:${ADMIN_PORT}"
    # 清理旧镜像：每个仓库保留最近 3 个标签与正在使用的镜像（每次部署都会构建新标签，曾把 Docker 虚拟机磁盘占满，
    # OpenSearch 因磁盘水位拒绝写入）。dev 与 staging 共用镜像仓库，正在使用的不会被删除
    in_use=$(docker ps -a --format '{{.Image}}' | sort -u)
    for repo in shop-app shop-buyer-web shop-admin-web; do
      docker images "$repo" --format '{{.Repository}}:{{.Tag}} {{.CreatedAt}}' | sort -k2 -r | awk 'NR>3{print $1}' \
        | while read -r img; do echo "$in_use" | grep -qx "$img" || docker rmi "$img" >/dev/null 2>&1 || true; done
    done
    docker image prune -f >/dev/null 2>&1 || true
    exit 0
  fi
  sleep 5
done
echo "冒烟失败，查看日志：COMPOSE_PROJECT_NAME=${COMPOSE_PROJECT_NAME} docker compose --profile app logs --tail=200 web buyer-web gateway" >&2
exit 1
