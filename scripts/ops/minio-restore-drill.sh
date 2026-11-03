#!/usr/bin/env bash
# MinIO 恢复演练（docs/runbook/prod-docker.md“备份与恢复”；非功能与安全基线 §9：上线前一次、之后每季度一次；变更 iteration-4 #390）。
# 把 scripts/ops/minio-backup.sh 的本机镜像目录恢复到一个临时 MinIO 容器（独立网络、随机凭证），逐对象比对内容，
# 不碰任何正在运行的环境。
#
#   scripts/ops/minio-restore-drill.sh --backup backups/shop-prod/minio [--bucket shop-media]
#   scripts/ops/minio-restore-drill.sh --backup DIR --compare-live shop-prod      # 再确认线上桶的每个对象都在恢复结果中（演练时源端须静止）
#
# 参数：
#   --backup DIR         minio-backup.sh 的本机目标目录（其下 {bucket}/ 为对象，last-mirror.json 为上次镜像摘要）
#   --bucket NAME        缺省 shop-media
#   --compare-live NAME  与 compose 项目 NAME 的 MinIO（容器 NAME-minio-1）比对：线上每个对象在恢复结果中存在且内容一致
#   --name NAME          临时容器与网络名（缺省 minio-restore-drill-{时间}）
#   --keep               结束后保留临时容器（人工核对；用完 docker rm -f NAME && docker network rm NAME）
# 校验：恢复后对象数 = 备份目录文件数；rclone check 备份目录 ↔ 恢复桶逐对象一致；输出耗时（对照 RTO ≤ 2 小时）。
# 退出码：0 通过；1 校验失败；2 参数错误。真实恢复：把备份复制回线上桶（见 runbook），先在本演练核对。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"

BACKUP=""
BUCKET=shop-media
LIVE=""
NAME="minio-restore-drill-$(date -u +%Y%m%d%H%M%S)"
KEEP=0
MINIO_IMAGE=${MINIO_IMAGE:-alpine/minio:RELEASE.2025-10-15T17-29-55Z}
RCLONE_IMAGE=${RCLONE_IMAGE:-rclone/rclone:1.71.2}
usage() { sed -n '2,19p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --backup) BACKUP=$2; shift 2 ;;
    --bucket) BUCKET=$2; shift 2 ;;
    --compare-live) LIVE=$2; shift 2 ;;
    --name) NAME=$2; shift 2 ;;
    --keep) KEEP=1; shift ;;
    -h|--help) usage ;;
    *) echo "未知参数：$1" >&2; usage ;;
  esac
done
if [ -z "$BACKUP" ] || [ ! -d "$BACKUP/$BUCKET" ]; then echo "缺少备份目录 ${BACKUP}/${BUCKET}" >&2; usage; fi
[[ $BUCKET =~ ^[a-z0-9][a-z0-9.-]{1,62}$ ]] || { echo "--bucket 不合法：${BUCKET}" >&2; exit 2; }
BACKUP=$(cd "$BACKUP" && pwd)

cleanup() {
  if [ "$KEEP" = 0 ]; then
    docker rm -f "$NAME" >/dev/null 2>&1 || true
    docker network rm "$NAME" >/dev/null 2>&1 || true
  else
    echo "保留临时容器 ${NAME}（docker rm -f ${NAME} && docker network rm ${NAME}）"
  fi
}
trap cleanup EXIT

t0=$SECONDS
# 临时 MinIO：随机凭证只在本进程与临时容器的环境变量里
DRILL_USER="drill$(openssl rand -hex 4)"
DRILL_PASSWORD=$(openssl rand -hex 16)
export DRILL_USER DRILL_PASSWORD
docker network create "$NAME" >/dev/null
docker run -d --name "$NAME" --network "$NAME" --network-alias minio \
  -e MINIO_ROOT_USER="$DRILL_USER" -e MINIO_ROOT_PASSWORD="$DRILL_PASSWORD" \
  "$MINIO_IMAGE" server /home/minio/data >/dev/null
echo "==> 临时 MinIO ${NAME} 启动中"

export RCLONE_CONFIG_DST_TYPE=s3 RCLONE_CONFIG_DST_PROVIDER=Minio RCLONE_CONFIG_DST_ENDPOINT=http://minio:9000 \
  RCLONE_CONFIG_DST_ACCESS_KEY_ID=$DRILL_USER RCLONE_CONFIG_DST_SECRET_ACCESS_KEY=$DRILL_PASSWORD \
  RCLONE_CONFIG_DST_FORCE_PATH_STYLE=true
rclone() {
  docker run --rm --network "$NAME" --user "$(id -u):$(id -g)" \
    -e RCLONE_CONFIG_DST_TYPE -e RCLONE_CONFIG_DST_PROVIDER -e RCLONE_CONFIG_DST_ENDPOINT \
    -e RCLONE_CONFIG_DST_ACCESS_KEY_ID -e RCLONE_CONFIG_DST_SECRET_ACCESS_KEY -e RCLONE_CONFIG_DST_FORCE_PATH_STYLE \
    -v "$BACKUP:/backup:ro" "$RCLONE_IMAGE" --config /dev/null "$@"
}
for _ in $(seq 1 30); do
  if rclone lsd dst: >/dev/null 2>&1; then break; fi
  sleep 1
done
rclone mkdir "dst:${BUCKET}"

echo "==> 恢复 ${BACKUP}/${BUCKET} → 临时桶 ${BUCKET}"
rclone copy "/backup/${BUCKET}" "dst:${BUCKET}" --transfers 8 -q
expected=$(find "$BACKUP/$BUCKET" -type f | wc -l | tr -d ' ')
restored=$(rclone size "dst:${BUCKET}" --json | python3 -c 'import json,sys; print(json.load(sys.stdin)["count"])')
echo "对象数：备份 ${expected}，恢复 ${restored}"
[ "$expected" = "$restored" ] || { echo "对象数不一致" >&2; exit 1; }
rclone check "/backup/${BUCKET}" "dst:${BUCKET}" --checksum -q || { echo "内容比对不一致" >&2; exit 1; }
echo "备份目录与恢复桶逐对象一致"

if [ -n "$LIVE" ]; then
  # 线上桶 → 恢复桶：用 rclone 的 cross-network 方式需要两边都可达，这里把临时容器临时接入线上网络
  docker network connect --alias minio-restore "${LIVE}_default" "$NAME"
  LIVE_USER=$(docker exec "${LIVE}-minio-1" printenv MINIO_ROOT_USER)
  LIVE_PASSWORD=$(docker exec "${LIVE}-minio-1" printenv MINIO_ROOT_PASSWORD)
  export RCLONE_CONFIG_LIVE_TYPE=s3 RCLONE_CONFIG_LIVE_PROVIDER=Minio RCLONE_CONFIG_LIVE_ENDPOINT=http://minio:9000 \
    RCLONE_CONFIG_LIVE_ACCESS_KEY_ID=$LIVE_USER RCLONE_CONFIG_LIVE_SECRET_ACCESS_KEY=$LIVE_PASSWORD \
    RCLONE_CONFIG_LIVE_FORCE_PATH_STYLE=true RCLONE_CONFIG_DST_ENDPOINT=http://minio-restore:9000
  docker run --rm --network "${LIVE}_default" --user "$(id -u):$(id -g)" \
    -e RCLONE_CONFIG_LIVE_TYPE -e RCLONE_CONFIG_LIVE_PROVIDER -e RCLONE_CONFIG_LIVE_ENDPOINT \
    -e RCLONE_CONFIG_LIVE_ACCESS_KEY_ID -e RCLONE_CONFIG_LIVE_SECRET_ACCESS_KEY -e RCLONE_CONFIG_LIVE_FORCE_PATH_STYLE \
    -e RCLONE_CONFIG_DST_TYPE -e RCLONE_CONFIG_DST_PROVIDER -e RCLONE_CONFIG_DST_ENDPOINT \
    -e RCLONE_CONFIG_DST_ACCESS_KEY_ID -e RCLONE_CONFIG_DST_SECRET_ACCESS_KEY -e RCLONE_CONFIG_DST_FORCE_PATH_STYLE \
    "$RCLONE_IMAGE" --config /dev/null check "live:${BUCKET}" "dst:${BUCKET}" --one-way --checksum -q \
    || { echo "线上桶有对象不在恢复结果中或内容不同" >&2; exit 1; }
  docker network disconnect "${LIVE}_default" "$NAME"
  echo "线上桶 ${LIVE} 的每个对象都在恢复结果中"
fi
echo "演练通过：耗时 $((SECONDS - t0)) 秒"
