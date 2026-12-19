#!/usr/bin/env bash
# 生产镜像 build（build → ship → run 的第一步，docs/runbook/prod-images.md）：在能解析内网 repo.yangdy.com 的构建机（vs）上构建
# 后端、买家站、管理后台三个镜像（缺省 linux/arm64，与 AWS t4g 生产主机一致），按提交打标签。之后用 scripts/ship-images.sh
# 经 SSH（Tailscale）传到生产主机，主机 NO_BUILD=1 scripts/deploy-prod.sh 只用已有镜像部署。
#
#   scripts/build-prod-images.sh --sha <40 位 sha>      # 要求检出的就是该 sha 且工作区干净
#
# 镜像名见 scripts/lib/prod-images.sh（与 deploy-prod.sh、ship-images.sh 共用），标签 = git rev-parse --short=12。
# 中国站：PROD_ENV_FILE=deploy/env/cn-prod.env（SHOP_SITE_LOCALE=zh-CN，买家站镜像名带 -zh-cn；不接 Stripe）。
# 买家站镜像在构建期写入 Stripe 可发布密钥（不是秘密）与站点语言，所以构建参数取生产环境文件与 secrets（与 deploy-prod.sh 同一来源）：
#   PROD_ENV_FILE     环境文件（缺省 deploy/env/prod.env）：SHOP_SITE_LOCALE、ALPINE_MIRROR、MAVEN_MIRROR_URL 等
#   SHOP_SECRETS_DIR  secrets 目录（缺省 ~/.config/yuanyuan）：只读 {SHOP_ENV}.secrets 里的 STRIPE_PUBLISHABLE_KEY、PROD_REHEARSAL
#                     （构建机上只需要这两项；也可以直接用环境变量给）
#   IMAGE_PLATFORM    缺省 linux/arm64
#   BUILD_NO_CACHE    设为 1 时不用构建缓存（核对可复现构建用）
# Pandora SAR：有 ~/.pandora/mw.sar 时校验后打进后端镜像（stage-pandora-sar.sh）。
# 退出码：0 成功；1 构建失败；2 参数错误；3 构建参数不合规（可发布密钥与彩排开关不匹配等）。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

SHA=""
usage() { sed -n '2,20p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --sha) SHA=${2:-}; shift 2 ;;
    -h|--help) usage ;;
    *) echo "未知参数：$1" >&2; usage ;;
  esac
done
[[ $SHA =~ ^[0-9a-f]{40}$ ]] || { echo "--sha 须为完整的 40 位提交 sha" >&2; exit 2; }
HEAD_SHA=$(git rev-parse HEAD)
[ "$HEAD_SHA" = "$SHA" ] || { echo "拒绝：当前检出 ${HEAD_SHA}，不是要构建的 ${SHA}" >&2; exit 2; }
[ -z "$(git status --porcelain)" ] || { echo "拒绝：工作区有未提交的改动（生产镜像只从干净的提交构建）" >&2; exit 2; }

ENV_FILE=${PROD_ENV_FILE:-deploy/env/prod.env}
[ -f "$ENV_FILE" ] || { echo "缺少环境文件 ${ENV_FILE}" >&2; exit 2; }
# 调用时显式给的环境变量优先（构建机可以直接用环境变量给可发布密钥）
PRESET_PK=${STRIPE_PUBLISHABLE_KEY:-}
PRESET_REHEARSAL=${PROD_REHEARSAL:-}
set -a
# shellcheck source=/dev/null
. "$ENV_FILE"
set +a
SECRETS_FILE=${SHOP_SECRETS_DIR:-$HOME/.config/yuanyuan}/${SHOP_ENV:-prod}.secrets
# secrets 文件只取这两项，不整个读入（构建机不需要、也不应有其他生产密钥）
secret_value() {
  [ -f "$SECRETS_FILE" ] || return 0
  sed -n -E "s/^[[:space:]]*(export[[:space:]]+)?$1=//p" "$SECRETS_FILE" | tail -n 1 | tr -d "\"' "
}
STRIPE_PUBLISHABLE_KEY=${PRESET_PK:-$(secret_value STRIPE_PUBLISHABLE_KEY)}
REHEARSAL=${PRESET_REHEARSAL:-$(secret_value PROD_REHEARSAL)}
case "${REHEARSAL:-0}" in
  0|false|"") REHEARSAL=0 ;;
  1|true) REHEARSAL=1 ;;
  *) echo "PROD_REHEARSAL 只能是 1 或 0（当前 '${REHEARSAL}'）" >&2; exit 2 ;;
esac
# 与 deploy-prod.sh 预检同一规则：正式镜像只带 live 可发布密钥，彩排镜像只带测试可发布密钥。中国站（SHOP_SITE=cn）不接 Stripe，不带可发布密钥
if [ "${SHOP_SITE:-us}" = cn ]; then
  [ -z "${STRIPE_PUBLISHABLE_KEY:-}" ] || { echo "STRIPE_PUBLISHABLE_KEY：中国站买家站镜像不带 Stripe 可发布密钥" >&2; exit 3; }
elif [ "$REHEARSAL" = "1" ]; then
  [[ ${STRIPE_PUBLISHABLE_KEY:-} =~ ^pk_test_[A-Za-z0-9]+ ]] \
    || { echo "STRIPE_PUBLISHABLE_KEY：彩排镜像须用 Stripe 测试可发布密钥（pk_test_…）" >&2; exit 3; }
else
  [[ ${STRIPE_PUBLISHABLE_KEY:-} =~ ^pk_live_[A-Za-z0-9]+ ]] \
    || { echo "STRIPE_PUBLISHABLE_KEY：生产买家站镜像须用 live 可发布密钥（pk_live_…）；彩排镜像设 PROD_REHEARSAL=1" >&2; exit 3; }
fi
export STRIPE_PUBLISHABLE_KEY
export SHOP_REHEARSAL=$REHEARSAL

PLATFORM=${IMAGE_PLATFORM:-linux/arm64}
TAG=$(git rev-parse --short=12 HEAD)
# shellcheck source=lib/prod-images.sh
. scripts/lib/prod-images.sh
prod_image_names "$TAG" "$REHEARSAL"
IMAGES=("$SHOP_IMAGE" "$BUYER_WEB_IMAGE" "$ADMIN_WEB_IMAGE")
if [ "${BUILD_DRY_RUN:-0}" = "1" ]; then  # 只给测试用：打印将构建的镜像后退出
  printf '%s\n' "${IMAGES[@]}"
  exit 0
fi

echo "==> 构建 ${TAG}（${PLATFORM}$([ "$REHEARSAL" = 1 ] && echo "，彩排镜像")）"
# Pandora SAR 打进后端镜像（来源不对时失败；没有 SAR 时镜像不带，应用照常启动，经 xs 的 B2B 发信不可用）
scripts/stage-pandora-sar.sh
# 只用 compose.yaml 的构建定义（构建参数与 deploy-prod.sh 构建时相同）；不启动任何容器
export DOCKER_DEFAULT_PLATFORM=$PLATFORM
# BUILD_NO_CACHE=1：不用构建缓存（核对可复现构建：同一提交无缓存连构建两次，各层哈希应相同，scripts/image-layers.sh）
NO_CACHE=""; [ "${BUILD_NO_CACHE:-0}" = "1" ] && NO_CACHE="--no-cache"
# shellcheck disable=SC2086
docker compose -f compose.yaml --profile app build $NO_CACHE migrate buyer-web admin-web

want_arch=${PLATFORM#*/}
for img in "${IMAGES[@]}"; do
  arch=$(docker image inspect -f '{{.Architecture}}' "$img")
  [ "$arch" = "$want_arch" ] || { echo "镜像 ${img} 的架构是 ${arch}，不是 ${want_arch}（本机不能跨架构构建时换到同架构的构建机）" >&2; exit 1; }
done
echo "已构建："; printf '  %s\n' "${IMAGES[@]}"
echo "传到生产主机：scripts/ship-images.sh --sha ${SHA} <ssh 目标>$([ "$REHEARSAL" = 1 ] && echo "（加 PROD_REHEARSAL=1）")"
