#!/usr/bin/env bash
# MinIO（对象存储：商品图片、售后凭证、面单、发品上传、发券名单）备份（Docker 部署阶段；docs/runbook/prod-docker.md“备份与恢复”；
# 非功能与安全基线 §9；一期收尾切片 O，变更 iteration-4 #390）。
#
#   scripts/ops/minio-backup.sh mirror [--env prod | --project NAME] [--target DEST] [--bucket NAME]
#   scripts/ops/minio-backup.sh check  [--env prod | --project NAME] [--target DEST] [--bucket NAME]
#
# mirror：每日增量镜像。用 rclone（与 mc mirror --overwrite 同义：只复制新增与变化的对象，源端已删除的对象在备份里保留，
#         防误删；MinIO 官方已停止发布 mc 二进制与镜像，dl.min.io 返回 410，故用 rclone，镜像固定版本）把桶复制到目标：
#           - 缺省目标：本机目录 {BACKUP_DIR}/minio/{bucket}（BACKUP_DIR 缺省 ./backups/{项目}），写 last-mirror.json（时间、对象数、字节数）；
#             之后对本次新写入的每个文件调用一次 BACKUP_UPLOAD_CMD（与 mysql-backup.sh 同一个钩子）
#           - --target / MINIO_BACKUP_TARGET 为 rclone 远端（含冒号，例如 ':s3,provider=AWS,env_auth=true:bucket/shop-prod/minio'）：
#             直接复制到远端（S3 兼容存储，桶建议开版本控制），不调用钩子
# check：逐对象比对源桶与备份（rclone check --one-way：源端每个对象在备份中存在且大小 / 校验和一致），用于巡检与恢复前核对。
#
# 参数与环境变量：
#   --env NAME        读 deploy/env/NAME.env（COMPOSE_PROJECT_NAME、BACKUP_DIR）与 secrets 文件（MINIO_ROOT_USER / PASSWORD、BACKUP_UPLOAD_CMD、MINIO_BACKUP_TARGET）
#   --project NAME    直接指定 compose 项目（容器 NAME-minio-1、网络 NAME_default）；演练用
#   --target DEST     本机目录或 rclone 远端；缺省 MINIO_BACKUP_TARGET，再缺省 {BACKUP_DIR}/minio
#   --bucket NAME     缺省 S3_BUCKET，再缺省 shop-media
#   BACKUP_UPLOAD_CMD 可选上传钩子（只对本机目录目标），每个新文件调用一次：{} 替换为文件路径、{rel} 替换为相对桶目录的路径
#                     （对象 key，保持目录结构），例如 'aws s3 cp --only-show-errors --sse AES256 {} s3://bucket/shop-prod/minio/{rel}'；
#                     不含 {} 时文件路径追加在末尾。钩子失败时退出码为 1，本地副本保留。
# MinIO 凭证只经环境变量传给 rclone 容器（docker run -e NAME，不带值），不出现在进程参数里。
# 定时：见 runbook（cron：每日 11:10 UTC mirror）。退出码：0 成功；1 失败；2 参数错误。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"

CMD=${1:-}
[ $# -gt 0 ] && shift
ENV_NAME=""
PROJECT=""
TARGET=""
BUCKET=""
usage() { sed -n '2,29p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --env) ENV_NAME=$2; shift 2 ;;
    --project) PROJECT=$2; shift 2 ;;
    --target) TARGET=$2; shift 2 ;;
    --bucket) BUCKET=$2; shift 2 ;;
    -h|--help) usage ;;
    *) echo "未知参数：$1" >&2; usage ;;
  esac
done
case "$CMD" in mirror|check) ;; *) usage ;; esac

if [ -n "$ENV_NAME" ]; then
  [ -f "deploy/env/${ENV_NAME}.env" ] || { echo "缺少 deploy/env/${ENV_NAME}.env" >&2; exit 2; }
  set -a
  # shellcheck source=/dev/null
  . "deploy/env/${ENV_NAME}.env"
  SECRETS_FILE=${SHOP_SECRETS_DIR:-$HOME/.config/yuanyuan}/${ENV_NAME}.secrets
  # shellcheck source=/dev/null
  if [ -f "$SECRETS_FILE" ]; then . "$SECRETS_FILE"; fi
  set +a
  PROJECT=${PROJECT:-$COMPOSE_PROJECT_NAME}
fi
[ -n "$PROJECT" ] || { echo "须指定 --env 或 --project" >&2; usage; }
BUCKET=${BUCKET:-${S3_BUCKET:-shop-media}}
[[ $BUCKET =~ ^[a-z0-9][a-z0-9.-]{1,62}$ ]] || { echo "--bucket 不合法：${BUCKET}" >&2; exit 2; }
TARGET=${TARGET:-${MINIO_BACKUP_TARGET:-${BACKUP_DIR:-backups/$PROJECT}/minio}}
CONTAINER=${PROJECT}-minio-1
NETWORK=${MINIO_NETWORK:-${PROJECT}_default}
RCLONE_IMAGE=${RCLONE_IMAGE:-rclone/rclone:1.71.2}
docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null | grep -qx true || { echo "容器 ${CONTAINER} 未运行" >&2; exit 1; }

# 凭证：优先 secrets 文件，其次读 MinIO 容器自身的环境变量（compose 默认值的 dev 环境）
if [ -z "${MINIO_ROOT_USER:-}" ] || [ -z "${MINIO_ROOT_PASSWORD:-}" ]; then
  MINIO_ROOT_USER=$(docker exec "$CONTAINER" printenv MINIO_ROOT_USER)
  MINIO_ROOT_PASSWORD=$(docker exec "$CONTAINER" printenv MINIO_ROOT_PASSWORD)
fi
# 源端为 rclone 环境变量形式的远端 src（S3 兼容、路径风格），凭证经 -e 传入
export RCLONE_CONFIG_SRC_TYPE=s3 RCLONE_CONFIG_SRC_PROVIDER=Minio RCLONE_CONFIG_SRC_ENDPOINT=http://minio:9000 \
  RCLONE_CONFIG_SRC_ACCESS_KEY_ID=$MINIO_ROOT_USER RCLONE_CONFIG_SRC_SECRET_ACCESS_KEY=$MINIO_ROOT_PASSWORD \
  RCLONE_CONFIG_SRC_FORCE_PATH_STYLE=true
ENV_ARGS=(-e RCLONE_CONFIG_SRC_TYPE -e RCLONE_CONFIG_SRC_PROVIDER -e RCLONE_CONFIG_SRC_ENDPOINT
  -e RCLONE_CONFIG_SRC_ACCESS_KEY_ID -e RCLONE_CONFIG_SRC_SECRET_ACCESS_KEY -e RCLONE_CONFIG_SRC_FORCE_PATH_STYLE)
# 远端目标可能用 AWS 凭证链（env_auth）：有则一并传入（只传名字）
for v in AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN AWS_REGION; do
  if [ -n "${!v:-}" ]; then ENV_ARGS+=(-e "$v"); fi
done

LOCAL=1
case "$TARGET" in *:*) LOCAL=0 ;; esac
VOLUME_ARGS=()
DEST=$TARGET
if [ "$LOCAL" = 1 ]; then
  mkdir -p "$TARGET/$BUCKET"
  chmod 700 "$TARGET"
  TARGET=$(cd "$TARGET" && pwd)
  VOLUME_ARGS=(-v "$TARGET:/backup")
  DEST=/backup/$BUCKET
else
  DEST=${TARGET%/}/$BUCKET
fi
# 以当前用户运行，写出的文件属主不是 root（本机目录）
rclone() { docker run --rm --network "$NETWORK" --user "$(id -u):$(id -g)" "${ENV_ARGS[@]}" "${VOLUME_ARGS[@]}" "$RCLONE_IMAGE" --config /dev/null "$@"; }

UPLOAD_FAILED=0
upload() {
  local f=$1 rel=$2
  [ -n "${BACKUP_UPLOAD_CMD:-}" ] || return 0
  local cmd=$BACKUP_UPLOAD_CMD
  cmd=${cmd//\{rel\}/$(printf '%q' "$rel")}
  if [[ $cmd == *"{}"* ]]; then cmd=${cmd//\{\}/$(printf '%q' "$f")}; else cmd="$cmd $(printf '%q' "$f")"; fi
  if ! bash -c "$cmd"; then
    echo "上传失败：${f}（本地副本保留）" >&2
    UPLOAD_FAILED=1
  fi
}

mirror() {
  local t0=$SECONDS marker
  echo "==> 镜像 ${CONTAINER} 桶 ${BUCKET} → ${TARGET}$([ "$LOCAL" = 1 ] && echo "/${BUCKET}")"
  if [ "$LOCAL" = 1 ]; then
    marker=$(mktemp "$TARGET/.mirror-start.XXXXXX")
  fi
  # copy（不删除目标多出的对象）；--checksum 用 MD5 / ETag 判断变化，避免只看修改时间漏掉同秒覆盖
  rclone copy "src:${BUCKET}" "$DEST" --checksum --transfers 8 --stats-one-line --stats 0 -q
  if [ "$LOCAL" = 1 ]; then
    local size
    size=$(rclone size "$DEST" --json)
    printf '{"at":"%s","bucket":"%s","size":%s}\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$BUCKET" "$size" > "$TARGET/last-mirror.json"
    local n=0 f
    while IFS= read -r -d '' f; do
      upload "$f" "${f#"$TARGET/$BUCKET/"}"
      n=$((n + 1))
    done < <(find "$TARGET/$BUCKET" -type f -cnewer "$marker" -print0)
    rm -f "$marker"
    echo "完成：本次新写入 ${n} 个文件；备份合计 ${size}；耗时 $((SECONDS - t0)) 秒"
  else
    echo "完成：耗时 $((SECONDS - t0)) 秒"
  fi
}

check() {
  echo "==> 比对 ${CONTAINER} 桶 ${BUCKET} 与备份 ${DEST}"
  rclone check "src:${BUCKET}" "$DEST" --one-way --checksum -q
  echo "一致：源桶的每个对象都在备份中且内容相同"
}

case "$CMD" in
  mirror) mirror ;;
  check) check ;;
esac
[ "$UPLOAD_FAILED" = 0 ]
