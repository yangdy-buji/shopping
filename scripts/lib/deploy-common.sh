# shellcheck shell=bash
# 部署脚本公共函数（scripts/deploy-dev-local.sh 与 scripts/deploy-prod.sh 共用）。由调用方 source；调用前须设置：
#   SECRETS_DIR    仓库外的密钥目录（默认 ~/.config/yuanyuan）
#   SECRETS_FILE   本环境 secrets 文件
#   RELEASES_FILE  本环境已部署版本记录（每行一个标签，最新在末尾）

# 内部随机密钥：secrets 文件缺哪项补哪项（只追加，不改已有值）。用法：ensure_secret KEY "值" "说明"
ensure_secret() {
  local key=$1 value=$2 desc=${3:-$1}
  if ! grep -q "^${key}=" "$SECRETS_FILE" 2>/dev/null; then
    (umask 077; echo "${key}=${value}" >> "$SECRETS_FILE")
    echo "已生成 ${desc}：${SECRETS_FILE}（${key}）"
  fi
}

rand_b64() { openssl rand -base64 "$1"; }
# 只含字母数字（可安全放进 SQL 字面量与 URL）
rand_alnum() { openssl rand -base64 $(($1 * 2)) | tr -d '/+=\n' | cut -c1-"$1"; }

# 告警联系点与 Grafana SMTP（docs/runbook/alerting.md）：
#   - 配置了 ALERT_WEBHOOK_URL → 邮件 + webhook（shop-email-webhook），否则只发邮件（shop-email，compose 默认）；
#   - 配置了 GF_SMTP_HOST（外部 SMTP）→ 校验证书；未配置时 compose 默认投递到本环境 Mailpit。
configure_alerting() {
  if [ -n "${ALERT_WEBHOOK_URL:-}" ]; then
    export ALERT_RECEIVER=${ALERT_RECEIVER:-shop-email-webhook}
  fi
  if [ -n "${GF_SMTP_HOST:-}" ]; then
    export GF_SMTP_SKIP_VERIFY=${GF_SMTP_SKIP_VERIFY:-false}
  fi
}

# 前端镜像监听的端口，网关模板据此转发（deploy/docker/nginx/templates/gateway.conf.template）。取镜像 ExposedPorts 中最大的 tcp 端口：
# admin-web 新镜像同时带基础镜像 nginx 继承的 80 与自己声明的 8080（实际监听 8080），旧镜像只有 80；buyer-web 只有 3000。
# 用法：frontend_port 镜像 缺省端口。镜像不在本机或未声明端口时输出缺省端口
frontend_port() {
  local port
  port=$(docker image inspect --format '{{range $p, $_ := .Config.ExposedPorts}}{{$p}} {{end}}' "$1" 2>/dev/null \
    | tr ' ' '\n' | sed -n 's|^\([0-9][0-9]*\)/tcp$|\1|p' | sort -n | tail -n 1)
  echo "${port:-$2}"
}

# 按将要运行的前端镜像设置网关上游端口（admin-web 迭代 4 切片 2 起 8080，之前 80；buyer-web 3000）。调用后须强制重建网关
export_gateway_ports() {
  ADMIN_WEB_PORT=$(frontend_port "$ADMIN_WEB_IMAGE" 8080)
  BUYER_WEB_PORT=$(frontend_port "$BUYER_WEB_IMAGE" 3000)
  export ADMIN_WEB_PORT BUYER_WEB_PORT
  echo "网关上游端口：admin-web ${ADMIN_WEB_PORT}、buyer-web ${BUYER_WEB_PORT}（取自 ${ADMIN_WEB_IMAGE}、${BUYER_WEB_IMAGE}）"
}

# 记录本次部署的标签（与上一条相同则不重复记录），只保留最近 10 条
record_release() {
  local tag=$1
  touch "$RELEASES_FILE"
  if [ "$(tail -n 1 "$RELEASES_FILE")" != "$tag" ]; then
    echo "$tag" >> "$RELEASES_FILE"
  fi
  tail -n 10 "$RELEASES_FILE" > "$RELEASES_FILE.tmp" && mv "$RELEASES_FILE.tmp" "$RELEASES_FILE"
}

# 上一次成功部署的标签（排除给定标签），没有则输出空
previous_release() {
  local current=${1:-}
  [ -f "$RELEASES_FILE" ] || return 0
  if [ -n "$current" ]; then grep -vx "$current" "$RELEASES_FILE" | tail -n 1 || true; else tail -n 1 "$RELEASES_FILE"; fi
}

# 清理旧镜像（每次部署都会构建新标签，曾把 Docker 虚拟机磁盘占满，OpenSearch 因磁盘水位拒绝写入）。保留：
#   - 每个仓库最近构建的 3 个标签；
#   - 正在被容器使用的镜像（按镜像 id 判断：同一提交在另一环境重建会把标签挪走，容器只剩 id）；
#   - 每个环境（dev、staging、prod 共用镜像仓库名）已部署记录的最近两个标签：N 与回滚用的 N−1。dev 一天部署多次，只按“最近 3 个”
#     会把每周发布一次的 staging 的 N−1 清掉（迭代 4 设计变更 #66）
cleanup_images() {
  local keep_ids keep_tags
  keep_ids=$(docker ps -a --format '{{.Image}}' | sort -u | while read -r ref; do
    docker image inspect --format '{{.Id}}' "$ref" 2>/dev/null || true
  done)
  keep_tags=$(for f in "$SECRETS_DIR"/*.releases; do if [ -f "$f" ]; then tail -n 2 "$f"; fi; done | sort -u)
  for repo in shop-app shop-buyer-web shop-buyer-web-prod shop-admin-web; do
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
