#!/usr/bin/env bash
# 本机 Docker 部署 dev 或 staging（一期 AWS 就绪前）。合并到 main 后由自托管 runner 的 deploy-dev 工作流执行，
# 每周四由 deploy-staging 工作流部署 staging；也可手动执行。
# 流程：按当前提交构建镜像（标签 = git 短 sha，便于回滚）→ 执行迁移 → 重启 web / worker / 前端 / 网关 → 冒烟。
#
#   scripts/deploy-dev-local.sh                       # 部署当前检出的提交到 dev（通常先 git switch main && git pull）
#   OBS=1 scripts/deploy-dev-local.sh                 # 同时启动可观测性与告警（Grafana；staging 同样可用，端口见 env 文件）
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

# 告警联系点（迭代 4 用户决定 #2）：secrets 文件里配置了 ALERT_WEBHOOK_URL 时告警发到该 webhook，否则发到本环境 Mailpit
# （docs/runbook/alerting.md）。webhook 地址视同密钥，只放在仓库外的 secrets 文件
if [ -n "${ALERT_WEBHOOK_URL:-}" ]; then
  export ALERT_RECEIVER=${ALERT_RECEIVER:-shop-webhook}
fi

# 已部署版本记录（每行一个标签，最新在末尾）：镜像清理保留每个环境最近两次部署的标签（当前 N 与回滚用的 N−1），
# 回滚与回滚演练从这里取 N−1（docs/runbook/release.md、scripts/ops/rollback-drill.sh）
RELEASES_FILE=$SECRETS_DIR/${DEPLOY_ENV}.releases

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
elif docker ps --format '{{.Names}}' | grep -qx "${COMPOSE_PROJECT_NAME}-lgtm-1"; then
  # 之前用 OBS=1 起过可观测性：普通部署（合并自动部署、每周 staging 发布）不停它，链路导出也保持开启
  export OTEL_SDK_DISABLED=false
fi

# 记录本次部署的标签（与上一条相同则不重复记录），只保留最近 10 条
record_release() {
  local tag=$1
  touch "$RELEASES_FILE"
  if [ "$(tail -n 1 "$RELEASES_FILE")" != "$tag" ]; then
    echo "$tag" >> "$RELEASES_FILE"
  fi
  tail -n 10 "$RELEASES_FILE" > "$RELEASES_FILE.tmp" && mv "$RELEASES_FILE.tmp" "$RELEASES_FILE"
}

# 清理旧镜像（每次部署都会构建新标签，曾把 Docker 虚拟机磁盘占满，OpenSearch 因磁盘水位拒绝写入）。保留：
#   - 每个仓库最近构建的 3 个标签；
#   - 正在被容器使用的镜像（按镜像 id 判断：同一提交在另一环境重建会把标签挪走，容器只剩 id）；
#   - 每个环境（dev、staging 共用镜像仓库）已部署记录的最近两个标签：N 与回滚用的 N−1。dev 一天部署多次，只按“最近 3 个”
#     会把每周发布一次的 staging 的 N−1 清掉（迭代 4 设计变更 #66）
cleanup_images() {
  local keep_ids keep_tags
  keep_ids=$(docker ps -a --format '{{.Image}}' | sort -u | while read -r ref; do
    docker image inspect --format '{{.Id}}' "$ref" 2>/dev/null || true
  done)
  keep_tags=$(for f in "$SECRETS_DIR"/*.releases; do if [ -f "$f" ]; then tail -n 2 "$f"; fi; done | sort -u)
  for repo in shop-app shop-buyer-web shop-admin-web; do
    docker images "$repo" --format '{{.Tag}} {{.CreatedAt}}' | sort -k2 -r | awk 'NR>3{print $1}' \
      | while read -r tag; do
          [ "$tag" = "<none>" ] && continue
          echo "$keep_tags" | grep -qx "$tag" && continue
          id=$(docker image inspect --format '{{.Id}}' "$repo:$tag" 2>/dev/null || true)
          [ -n "$id" ] && echo "$keep_ids" | grep -qx "$id" && continue
          docker rmi "$repo:$tag" >/dev/null 2>&1 || true
        done
  done
  docker image prune -f >/dev/null 2>&1 || true
}

echo "==> [${DEPLOY_ENV}] 构建镜像（标签 ${TAG}，compose 项目 ${COMPOSE_PROJECT_NAME}）"
# easypost-mock 是本仓库构建的镜像（不同于拉取的 stripe-mock）：随部署重建，server.mjs 的改动才会生效
docker compose "${PROFILES[@]}" build migrate buyer-web admin-web easypost-mock

echo "==> 启动依赖并执行迁移"
docker compose up -d mysql redis opensearch mailpit minio stripe-mock easypost-mock
docker compose "${PROFILES[@]}" run --rm migrate

if [ "${OBS:-0}" = "1" ]; then
  # 先起采集端，应用启动后的第一批链路就能送达。告警规则、看板与 alloy 配置是单文件挂载（更新换 inode，内容变化
  # 也不触发重建），强制重建才能加载新版本；数据在 lgtm-data 卷里，不丢
  docker compose "${PROFILES[@]}" up -d --no-build --force-recreate lgtm alloy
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
    record_release "$TAG"
    cleanup_images
    exit 0
  fi
  sleep 5
done
echo "冒烟失败，查看日志：COMPOSE_PROJECT_NAME=${COMPOSE_PROJECT_NAME} docker compose --profile app logs --tail=200 web buyer-web gateway" >&2
exit 1
