#!/usr/bin/env bash
# 中国站镜像推阿里云 ACR（用户 2026-12-13 选“境外 / 内网构建、推 ACR，境内只拉镜像运行”；docs/runbook/cn-image-registry.md）。
# 在 x86_64 构建机上运行（能访问内部制品仓库 repo.yangdy.com；现为 walle），事先 docker login 到 ACR（凭证在 Roo 出海空间，
# 一律 docker login --password-stdin）。构建参数（境内源）取自 env 文件：MAVEN_MIRROR_URL、APT_MIRROR、ALPINE_MIRROR、
# NPM_REGISTRY、BASE_IMAGE_PREFIX（都可选，不设时与美国站构建完全相同）。
#
#   scripts/cn/push-images-acr.sh <env>          # 构建应用与中国站模拟服务镜像，标签 = 当前提交 12 位短 sha，推到 SHOP_IMAGE_REGISTRY
#   scripts/cn/push-images-acr.sh <env> --base   # 只推基础镜像（本机须已有这些上游镜像；名字 = <仓库>/<上游名去掉组织前缀>:<上游标签>）
#
# 部署机的 env 文件设同一个 SHOP_IMAGE_REGISTRY 并叠加 deploy/compose.prebuilt.yaml，scripts/deploy-dev-local.sh 就只拉不构建。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

ENV_NAME=${1:?用法：scripts/cn/push-images-acr.sh <环境> [--base]}
MODE=${2:-app}
ENV_FILE=deploy/env/${ENV_NAME}.env
[ -f "$ENV_FILE" ] || { echo "缺少 ${ENV_FILE}" >&2; exit 2; }
set -a
# shellcheck source=/dev/null
. "$ENV_FILE"
set +a
REG=${SHOP_IMAGE_REGISTRY:?${ENV_FILE} 没有 SHOP_IMAGE_REGISTRY}
# 构建机上只用 compose.yaml（部署机叠加的 compose.prebuilt.yaml 是拉取用的镜像名）
export COMPOSE_FILE=compose.yaml

# 基础镜像：运行期（compose.yaml 的 mysql … gateway）+ 构建期（各 Dockerfile 的 FROM）。升级版本时与 deploy/compose.prebuilt.yaml 一起改
BASE_IMAGES=(mysql:8.4.13 redis:7.4.12-alpine opensearchproject/opensearch:2.19.7 axllent/mailpit:v1.31.6
  alpine/minio:RELEASE.2025-10-15T17-29-55Z nginx:1.30.6-alpine nginx:1.31.7-alpine
  eclipse-temurin:25.0.5.1_2-jdk-noble eclipse-temurin:25.0.5.1_2-jre-noble node:24-alpine node:22.23.4-alpine)
MOCKS=(aliyun-sms-mock kdniao-mock wechatpay-mock alipay-mock nuonuo-mock)

push() { # <本地镜像> <仓库内名字:标签>
  local s; s=$(date +%s)
  docker tag "$1" "$REG/$2"
  docker push -q "$REG/$2" >/dev/null
  printf '%-72s %7s  %ss\n' "$REG/$2" "$(docker image inspect -f '{{.Size}}' "$1" | awk '{printf "%.0fMB", $1/1e6}')" "$(( $(date +%s) - s ))"
}

if [ "$MODE" = "--base" ]; then
  for img in "${BASE_IMAGES[@]}"; do push "$img" "${img##*/}"; done
  exit 0
fi

[ "$(uname -m)" = x86_64 ] || { echo "构建机须是 x86_64（部署机是阿里云 x86_64）" >&2; exit 2; }
[ -z "$(git status --porcelain --untracked-files=no)" ] || { echo "工作区有未提交的改动，镜像标签对不上提交" >&2; exit 2; }
TAG=$(git rev-parse --short=12 HEAD)  # 与 deploy-common.sh derive_prebuilt_images 一致，固定 12 位
export SHOP_IMAGE=shop-app:$TAG ADMIN_WEB_IMAGE=shop-admin-web:$TAG
BUYER_WEB_SUFFIX=$(printf '%s' "${SHOP_SITE_LOCALE:-}" | tr '[:upper:]' '[:lower:]')
export BUYER_WEB_IMAGE=shop-buyer-web${BUYER_WEB_SUFFIX:+-$BUYER_WEB_SUFFIX}:$TAG
profiles=(--profile app --profile cn-mocks)
LOG_DIR=${PUSH_IMAGES_LOG_DIR:-target/push-images}
mkdir -p "$LOG_DIR"
for svc in migrate buyer-web admin-web "${MOCKS[@]}"; do
  s=$(date +%s)
  docker compose "${profiles[@]}" build --progress=plain "$svc" > "$LOG_DIR/$svc.log" 2>&1 \
    || { echo "构建 $svc 失败，日志 $LOG_DIR/$svc.log" >&2; exit 1; }
  echo "构建 $svc $(( $(date +%s) - s ))s"
done
push "$SHOP_IMAGE" "$SHOP_IMAGE"
push "$BUYER_WEB_IMAGE" "$BUYER_WEB_IMAGE"
push "$ADMIN_WEB_IMAGE" "$ADMIN_WEB_IMAGE"
for m in "${MOCKS[@]}"; do push "shop-$m:local" "shop-$m:$TAG"; done
