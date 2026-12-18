#!/usr/bin/env bash
# 生产镜像 ship（build → ship → run 的第二步，docs/runbook/prod-images.md）：把构建机上 scripts/build-prod-images.sh 构建好的三个镜像
# 推到 Amazon ECR（正式机缺省，主机部署时自己拉），或经 SSH 直接传到主机（docker save | zstd | ssh、docker pussh；SSH 走 Tailscale）。
#
#   REGISTRY=<账号>.dkr.ecr.us-east-1.amazonaws.com scripts/ship-images.sh --sha <40 位 sha>   # 推 ECR（栈输出 Registry）
#   scripts/ship-images.sh --sha <40 位 sha> <ssh 目标>     # SSH 直传，如 ubuntu@shop-prod（Tailscale 机器名）
#   PROD_REHEARSAL=1 …                                       # 彩排镜像（*-rehearsal）
#   PROD_ENV_FILE=deploy/env/cn-prod.env …                   # 中国站（买家站镜像名带 -zh-cn，scripts/lib/prod-images.sh）
#
# 主机上已有同一镜像（各层内容哈希 RootFS.Layers 相同）的跳过；传完在主机上逐层核对。不比镜像 id：主机开了 containerd 镜像存储时
# 同一镜像的 id 是清单哈希，和构建机上的配置哈希不同。传输后打印实际传了多少（save：压缩后字节数；pussh：主机缺的层数）。之后在主机上：
#   NO_BUILD=1 scripts/deploy-prod.sh --sha <40 位 sha>      （回滚：NO_BUILD=1 scripts/deploy-prod.sh --rollback <12 位标签>）
# 主机每次部署后保留每个镜像最近 3 个标签与最近两次部署的标签（deploy-common.sh cleanup_images），可直接回滚。
#   SSH_OPTS   额外的 ssh 参数（如 "-p 2222"），按空格拆分（只用于 save 模式与核对）
#   SHIP_MODE  auto（缺省）：设了 REGISTRY 用 ecr；否则构建机装了 docker pussh 就用 pussh，否则退回 save；
#              ecr：aws ecr 登录后 docker push（ECR 只收缺的层；仓库标签不可变，已有的标签跳过），要 aws CLI 与
#              推送账号 shop-ecr-push 的 profile（SHIP_AWS_PROFILE，缺省 shop-ecr-push）。之后主机上
#              REGISTRY=… scripts/deploy-prod.sh --sha <sha>（实例角色只读拉取）；
#              pussh：按层增量，用开源 unregistry 的 docker pussh（构建机装 docker-pussh 插件），经 SSH 只传主机缺的层
#              （2026-12-17 验证机实测：改一行后端代码只缺 1/37 层、约 14 MB，docs/runbook/prod-images.md 第 5 节）；
#              save：docker save | zstd | ssh 'zstd -d | docker load'，每次传镜像的全部层，作后备。
# 需要：两端都有 docker（save 模式另要 zstd），SSH 用户在主机上能直接执行 docker（docker 组）。
# 退出码：0 成功；1 传输或核对失败；2 参数错误；3 本机缺镜像或工具。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

SHA=""
TARGET=""
usage() { sed -n '2,20p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --sha) SHA=${2:-}; shift 2 ;;
    -h|--help) usage ;;
    -*) echo "未知参数：$1" >&2; usage ;;
    *) [ -z "$TARGET" ] || { echo "只能有一个 ssh 目标" >&2; usage; }; TARGET=$1; shift ;;
  esac
done
[[ $SHA =~ ^[0-9a-f]{40}$ ]] || { echo "--sha 须为完整的 40 位提交 sha" >&2; exit 2; }
MODE=${SHIP_MODE:-auto}
case "$MODE" in auto|ecr|pussh|save) ;; *) echo "SHIP_MODE 只能是 auto、ecr、pussh 或 save" >&2; exit 2 ;; esac
[ "$MODE" = auto ] && [ -n "${REGISTRY:-}" ] && MODE=ecr
if [ "$MODE" = ecr ]; then
  [[ ${REGISTRY:-} =~ ^[0-9]{12}\.dkr\.ecr\.([a-z0-9-]+)\.amazonaws\.com$ ]] \
    || { echo "ecr 模式须设 REGISTRY=<账号>.dkr.ecr.<区域>.amazonaws.com（正式机栈输出 Registry）" >&2; exit 2; }
  ECR_REGION=${BASH_REMATCH[1]}
  [ -z "$TARGET" ] || { echo "ecr 模式不需要 ssh 目标" >&2; usage; }
else
  [ -n "$TARGET" ] || { echo "缺少 ssh 目标（如 ubuntu@shop-prod），或设 REGISTRY 推 ECR" >&2; usage; }
fi
git cat-file -e "${SHA}^{commit}" 2>/dev/null || { echo "本仓库没有提交 ${SHA}（先 git fetch）" >&2; exit 2; }

TAG=$(git rev-parse --short=12 "$SHA")
case "${PROD_REHEARSAL:-0}" in
  1|true) SHIP_REHEARSAL=1 ;;
  0|false|"") SHIP_REHEARSAL=0 ;;
  *) echo "PROD_REHEARSAL 只能是 1 或 0" >&2; exit 2 ;;
esac
# 买家站镜像名带站点语言（中国站 PROD_ENV_FILE=deploy/env/cn-prod.env → -zh-cn）：只从环境文件读 SHOP_SITE_LOCALE 这一项
if [ -z "${SHOP_SITE_LOCALE:-}" ] && [ -f "${PROD_ENV_FILE:-deploy/env/prod.env}" ]; then
  SHOP_SITE_LOCALE=$(sed -n 's/^SHOP_SITE_LOCALE=//p' "${PROD_ENV_FILE:-deploy/env/prod.env}" | tail -n 1)
fi
# shellcheck source=lib/prod-images.sh
. scripts/lib/prod-images.sh
prod_image_names "$TAG" "$SHIP_REHEARSAL"
IMAGES=("$SHOP_IMAGE" "$BUYER_WEB_IMAGE" "$ADMIN_WEB_IMAGE")
for img in "${IMAGES[@]}"; do
  docker image inspect "$img" >/dev/null 2>&1 \
    || { echo "本机没有镜像 ${img}：先 scripts/build-prod-images.sh --sha ${SHA}" >&2; exit 3; }
done

if [ "$MODE" = ecr ]; then
  command -v aws >/dev/null || { echo "本机没有 aws CLI（brew install awscli）" >&2; exit 3; }
  AWS=(aws --region "$ECR_REGION" --profile "${SHIP_AWS_PROFILE:-shop-ecr-push}")
  "${AWS[@]}" ecr get-login-password | docker login --username AWS --password-stdin "$REGISTRY" >/dev/null \
    || { echo "登录 ECR 失败：检查 aws profile ${SHIP_AWS_PROFILE:-shop-ecr-push}（shop-ecr-push 的访问密钥）" >&2; exit 1; }
  START=$(date +%s)
  for img in "${IMAGES[@]}"; do
    repo=${img%%:*}
    if "${AWS[@]}" ecr describe-images --repository-name "$repo" --image-ids "imageTag=$TAG" >/dev/null 2>&1; then
      echo "  [SKIP] ${img}（ECR 已有该标签，标签不可变）"; continue
    fi
    echo "==> 推 ${REGISTRY}/${img}（只传 ECR 缺的层）"
    docker tag "$img" "$REGISTRY/$img"
    docker push -q "$REGISTRY/$img" >/dev/null || { echo "推送失败：${img}" >&2; exit 1; }
    docker rmi "$REGISTRY/$img" >/dev/null 2>&1 || true
  done
  for img in "${IMAGES[@]}"; do
    "${AWS[@]}" ecr describe-images --repository-name "${img%%:*}" --image-ids "imageTag=$TAG" >/dev/null 2>&1 \
      || { echo "核对失败：ECR 上没有 ${img}" >&2; exit 1; }
    echo "  [OK]   ${REGISTRY}/${img}"
  done
  echo "  耗时 $(( $(date +%s) - START )) 秒"
  echo "推送完成。主机上检出 ${SHA} 后：$([ "${PROD_REHEARSAL:-0}" = 1 ] && echo "PROD_REHEARSAL=1 ")REGISTRY=${REGISTRY} scripts/deploy-prod.sh --sha ${SHA}"
  exit 0
fi

# shellcheck disable=SC2206
SSH=(ssh -o BatchMode=yes ${SSH_OPTS:-} "$TARGET")

if [ "$MODE" = auto ]; then
  if docker pussh --help >/dev/null 2>&1; then MODE=pussh
  else MODE=save; echo "  本机没有 docker pussh，退回 save（全量传输）" >&2; fi
fi
case "$MODE" in
  save) command -v zstd >/dev/null || { echo "本机没有 zstd（apt install zstd / brew install zstd）" >&2; exit 3; } ;;
  pussh) docker pussh --help >/dev/null 2>&1 \
           || { echo "本机没有 docker pussh：按 https://github.com/psviderski/unregistry 安装 docker-pussh 插件" >&2; exit 3; } ;;
  *) echo "SHIP_MODE 只能是 auto、ecr、pussh 或 save" >&2; exit 2 ;;
esac
# 镜像的身份 = 各层未压缩内容的哈希（diff id），与镜像存储方式无关
LAYERS_FMT='{{range .RootFS.Layers}}{{.}} {{end}}'
local_id() { docker image inspect -f "$LAYERS_FMT" "$1" 2>/dev/null; }
# 主机：能连上、有 docker 与 zstd（一次连接里检查）
REMOTE_CHECK='docker version -f "{{.Server.Version}}" >/dev/null'
[ "$MODE" = save ] && REMOTE_CHECK="command -v zstd >/dev/null && $REMOTE_CHECK"
if ! "${SSH[@]}" "$REMOTE_CHECK" 2>/dev/null; then
  echo "连不上 ${TARGET}，或主机上没有 zstd / SSH 用户不能执行 docker（加入 docker 组）。Tailscale 是否已连上？" >&2
  exit 1
fi

remote_id() { "${SSH[@]}" "docker image inspect -f '$LAYERS_FMT' '$1' 2>/dev/null || true"; }
SEND=()
for img in "${IMAGES[@]}"; do
  if [ "$(remote_id "$img")" = "$(local_id "$img")" ]; then echo "  [SKIP] ${img}（主机上已有同一镜像）"
  else SEND+=("$img"); fi
done
if [ "${#SEND[@]}" -gt 0 ]; then
  echo "==> 传 ${#SEND[@]} 个镜像到 ${TARGET}（${MODE}）：${SEND[*]}"
  START=$(date +%s)
  if [ "$MODE" = pussh ]; then
    # 主机上已有的层（所有镜像的 diff id）：算出这次真正要传几层，用来核对增量是否生效
    REMOTE_LAYERS=$("${SSH[@]}" "docker image ls -q --no-trunc | sort -u | xargs docker image inspect -f '{{range .RootFS.Layers}}{{println .}}{{end}}' 2>/dev/null || true" | sort -u)
    TOTAL=0; MISSING=0
    for img in "${SEND[@]}"; do
      for l in $(local_id "$img"); do
        TOTAL=$((TOTAL + 1))
        printf '%s\n' "$REMOTE_LAYERS" | grep -qxF "$l" || MISSING=$((MISSING + 1))
      done
    done
    echo "  主机缺 ${MISSING}/${TOTAL} 层，只传这些"
    # 每个镜像经主机上临时起的 unregistry 推送，主机已有的层不再传
    for img in "${SEND[@]}"; do docker pussh "$img" "$TARGET"; done
  else
    # dd 只为数出压缩后实际传了多少字节（macOS 与 Linux 的 dd 都在 stderr 最后一行写 “… bytes …”）
    DD_LOG=$(mktemp)
    docker save "${SEND[@]}" | zstd -q -T0 -3 | dd bs=1048576 2>"$DD_LOG" | "${SSH[@]}" 'zstd -q -d | docker load -q' >/dev/null
    BYTES=$(grep -E '[0-9]+ bytes' "$DD_LOG" | tail -n 1 | sed -E 's/^([0-9]+) bytes.*/\1/')
    rm -f "$DD_LOG"
    echo "  已传 $((${BYTES:-0} / 1048576)) MB（zstd 压缩后 ${BYTES:-?} 字节）"
  fi
  echo "  耗时 $(( $(date +%s) - START )) 秒"
fi
# 核对：主机上每个镜像的各层哈希与本机一致
for img in "${IMAGES[@]}"; do
  [ "$(remote_id "$img")" = "$(local_id "$img")" ] || { echo "核对失败：主机上的 ${img} 与本机不同或不存在" >&2; exit 1; }
  echo "  [OK]   ${img}"
done
echo "传输完成。主机上检出 ${SHA} 后：$([ "${PROD_REHEARSAL:-0}" = 1 ] && echo "PROD_REHEARSAL=1 ")NO_BUILD=1 scripts/deploy-prod.sh --sha ${SHA}"
