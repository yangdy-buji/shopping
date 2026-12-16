#!/usr/bin/env bash
# 生产镜像 ship（build → ship → run 的第二步，docs/runbook/prod-images.md）：把构建机上 scripts/build-prod-images.sh 构建好的三个镜像
# 经 SSH 直接传到生产主机（docker save | zstd | ssh 主机 'zstd -d | docker load'），不经镜像仓库。SSH 走 Tailscale，主机不开公网 22。
#
#   scripts/ship-images.sh --sha <40 位 sha> <ssh 目标>     # 如 ubuntu@shop-prod（Tailscale 机器名）
#   PROD_REHEARSAL=1 scripts/ship-images.sh --sha <sha> <ssh 目标>   # 彩排镜像（*-rehearsal）
#
# 主机上已有同一镜像（镜像 id 相同）的跳过；传完在主机上核对镜像 id。之后在主机上：
#   NO_BUILD=1 scripts/deploy-prod.sh --sha <40 位 sha>      （回滚：NO_BUILD=1 scripts/deploy-prod.sh --rollback <12 位标签>）
# 主机每次部署后保留每个镜像最近 3 个标签与最近两次部署的标签（deploy-common.sh cleanup_images），可直接回滚。
#   SSH_OPTS  额外的 ssh 参数（如 "-p 2222"），按空格拆分
# 需要：两端都有 docker 与 zstd，SSH 用户在主机上能直接执行 docker（docker 组）。
# 退出码：0 成功；1 传输或核对失败；2 参数错误；3 本机缺镜像或工具。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

SHA=""
TARGET=""
usage() { sed -n '2,14p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --sha) SHA=${2:-}; shift 2 ;;
    -h|--help) usage ;;
    -*) echo "未知参数：$1" >&2; usage ;;
    *) [ -z "$TARGET" ] || { echo "只能有一个 ssh 目标" >&2; usage; }; TARGET=$1; shift ;;
  esac
done
[[ $SHA =~ ^[0-9a-f]{40}$ ]] || { echo "--sha 须为完整的 40 位提交 sha" >&2; exit 2; }
[ -n "$TARGET" ] || { echo "缺少 ssh 目标（如 ubuntu@shop-prod）" >&2; usage; }
git cat-file -e "${SHA}^{commit}" 2>/dev/null || { echo "本仓库没有提交 ${SHA}（先 git fetch）" >&2; exit 2; }

TAG=$(git rev-parse --short=12 "$SHA")
case "${PROD_REHEARSAL:-0}" in
  1|true) IMAGES=("shop-app:$TAG" "shop-buyer-web-rehearsal:$TAG" "shop-admin-web-rehearsal:$TAG") ;;
  0|false|"") IMAGES=("shop-app:$TAG" "shop-buyer-web-prod:$TAG" "shop-admin-web:$TAG") ;;
  *) echo "PROD_REHEARSAL 只能是 1 或 0" >&2; exit 2 ;;
esac
# shellcheck disable=SC2206
SSH=(ssh -o BatchMode=yes ${SSH_OPTS:-} "$TARGET")

command -v zstd >/dev/null || { echo "本机没有 zstd（apt install zstd / brew install zstd）" >&2; exit 3; }
local_id() { docker image inspect -f '{{.Id}}' "$1" 2>/dev/null; }
for img in "${IMAGES[@]}"; do
  [ -n "$(local_id "$img")" ] || { echo "本机没有镜像 ${img}：先 scripts/build-prod-images.sh --sha ${SHA}" >&2; exit 3; }
done
# 主机：能连上、有 docker 与 zstd（一次连接里检查）
if ! "${SSH[@]}" 'command -v zstd >/dev/null && docker version -f "{{.Server.Version}}" >/dev/null' 2>/dev/null; then
  echo "连不上 ${TARGET}，或主机上没有 zstd / SSH 用户不能执行 docker（加入 docker 组）。Tailscale 是否已连上？" >&2
  exit 1
fi

remote_id() { "${SSH[@]}" "docker image inspect -f '{{.Id}}' '$1' 2>/dev/null || true"; }
SEND=()
for img in "${IMAGES[@]}"; do
  if [ "$(remote_id "$img")" = "$(local_id "$img")" ]; then echo "  [SKIP] ${img}（主机上已有同一镜像）"
  else SEND+=("$img"); fi
done
if [ "${#SEND[@]}" -gt 0 ]; then
  echo "==> 传 ${#SEND[@]} 个镜像到 ${TARGET}：${SEND[*]}"
  docker save "${SEND[@]}" | zstd -q -T0 -3 | "${SSH[@]}" 'zstd -q -d | docker load -q' >/dev/null
fi
# 核对：主机上的镜像 id 与本机一致
for img in "${IMAGES[@]}"; do
  [ "$(remote_id "$img")" = "$(local_id "$img")" ] || { echo "核对失败：主机上的 ${img} 与本机不同或不存在" >&2; exit 1; }
  echo "  [OK]   ${img}"
done
echo "传输完成。主机上检出 ${SHA} 后：$([ "${PROD_REHEARSAL:-0}" = 1 ] && echo "PROD_REHEARSAL=1 ")NO_BUILD=1 scripts/deploy-prod.sh --sha ${SHA}"
