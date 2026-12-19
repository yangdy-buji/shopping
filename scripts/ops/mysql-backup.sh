#!/usr/bin/env bash
# MySQL 备份（Docker 部署阶段；docs/runbook/prod-docker.md“备份与恢复”；非功能与安全基线 §9：RPO ≤ 5 分钟、RTO ≤ 2 小时）。
#
#   scripts/ops/mysql-backup.sh full   [--env prod | --project NAME] [--dir DIR] [--retention-days N]
#   scripts/ops/mysql-backup.sh binlog [--env prod | --project NAME] [--dir DIR]
#
# full：每日全量。mysqldump --single-transaction（InnoDB 一致性快照，不锁表）--source-data=2（在转储里记录 binlog 位置，
#       供时间点恢复从该位置重放）--routines --triggers --events --hex-blob，gzip 压缩，写 .sha256 校验文件，
#       删除超过保留天数的全量与 binlog 副本。
# binlog：每 5 分钟。FLUSH BINARY LOGS 关闭当前 binlog，把所有已关闭、尚未复制的 binlog 文件复制到 {dir}/binlog/（只增不改）；
#       与上传钩子一起把数据丢失窗口控制在 5 分钟内（主机整体损坏时仍可用异地副本 + 全量做时间点恢复）。
#
# 参数与环境变量：
#   --env NAME          读 deploy/env/NAME.env（取 COMPOSE_PROJECT_NAME、BACKUP_DIR、BACKUP_RETENTION_DAYS）与 secrets 文件（BACKUP_UPLOAD_CMD）
#   --project NAME      直接指定 compose 项目（容器 NAME-mysql-1）；演练用
#   --dir DIR           输出目录（缺省 BACKUP_DIR，再缺省 ./backups/{项目}）
#   --retention-days N  全量与 binlog 副本保留天数（缺省 BACKUP_RETENTION_DAYS，再缺省 14；MySQL 侧 binlog 保留须 ≥ N + 1 天）
#   BACKUP_UPLOAD_CMD   可选上传钩子（S3 兼容存储等），每个新文件调用一次，文件路径作为最后一个参数追加，例如
#                       BACKUP_UPLOAD_CMD='aws s3 cp --only-show-errors --sse AES256 --endpoint-url https://… {} s3://bucket/shop-prod/'
#                       （含 {} 时替换为文件路径，否则追加在末尾）。钩子失败时脚本退出码为 1，本地备份保留。
# root 密码只在容器内使用（容器环境变量 MYSQL_ROOT_PASSWORD），不出现在宿主机进程参数里。
# 定时：见 runbook（cron：每日 10:30 UTC full、每 5 分钟 binlog）。退出码：0 成功；1 失败；2 参数错误。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"

CMD=${1:-}
[ $# -gt 0 ] && shift
ENV_NAME=""
PROJECT=""
DIR=""
RETENTION=""
usage() { sed -n '2,25p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --env) ENV_NAME=$2; shift 2 ;;
    --project) PROJECT=$2; shift 2 ;;
    --dir) DIR=$2; shift 2 ;;
    --retention-days) RETENTION=$2; shift 2 ;;
    -h|--help) usage ;;
    *) echo "未知参数：$1" >&2; usage ;;
  esac
done
case "$CMD" in full|binlog) ;; *) usage ;; esac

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
DIR=${DIR:-${BACKUP_DIR:-backups/$PROJECT}}
RETENTION=${RETENTION:-${BACKUP_RETENTION_DAYS:-14}}
[[ $RETENTION =~ ^[0-9]+$ ]] || { echo "--retention-days 须为整数" >&2; exit 2; }
CONTAINER=${PROJECT}-mysql-1
docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null | grep -qx true || { echo "容器 ${CONTAINER} 未运行" >&2; exit 1; }

mkdir -p "$DIR/full" "$DIR/binlog"
chmod 700 "$DIR"
umask 077

# coreutils sha256sum（Linux）或 perl shasum（macOS）；两者输出格式相同，可互相 -c 校验
sha256() { if command -v sha256sum >/dev/null; then sha256sum "$@"; else shasum -a 256 "$@"; fi; }
msql() { docker exec -i "$CONTAINER" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B'; }

UPLOAD_FAILED=0
upload() {
  local f=$1
  [ -n "${BACKUP_UPLOAD_CMD:-}" ] || return 0
  local cmd=$BACKUP_UPLOAD_CMD
  if [[ $cmd == *"{}"* ]]; then cmd=${cmd//\{\}/$(printf '%q' "$f")}; else cmd="$cmd $(printf '%q' "$f")"; fi
  if ! bash -c "$cmd"; then
    echo "上传失败：${f}（本地副本保留）" >&2
    UPLOAD_FAILED=1
  fi
}

full_backup() {
  local ts out tmp
  ts=$(date -u +%Y%m%dT%H%M%SZ)
  out=$DIR/full/${PROJECT}-${ts}.sql.gz
  tmp=$out.partial
  echo "==> 全量备份 ${CONTAINER} → ${out}"
  local t0=$SECONDS
  # --set-gtid-purged=OFF：未启用 GTID；--source-data=2 以注释写入 CHANGE REPLICATION SOURCE TO … SOURCE_LOG_FILE / POS
  docker exec "$CONTAINER" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction --quick \
      --source-data=2 --routines --triggers --events --hex-blob --set-gtid-purged=OFF --default-character-set=utf8mb4 \
      --databases shop' | gzip -6 > "$tmp"
  # 管道里任一步失败（set -o pipefail）都会在上一行退出；再校验转储完整（mysqldump 成功时末尾写 “Dump completed”）
  gzip -dc "$tmp" | tail -n 1 | grep -q '^-- Dump completed' || { echo "转储不完整：${tmp}" >&2; exit 1; }
  mv "$tmp" "$out"
  (cd "$(dirname "$out")" && sha256 "$(basename "$out")" > "$(basename "$out").sha256")
  echo "完成：$(du -h "$out" | cut -f1)，耗时 $((SECONDS - t0)) 秒；binlog 位置：$(gzip -dc "$out" | grep -m1 -o "SOURCE_LOG_FILE='[^']*', SOURCE_LOG_POS=[0-9]*")"
  upload "$out"
  upload "$out.sha256"
  echo "==> 清理 ${RETENTION} 天前的全量与 binlog 副本"
  find "$DIR/full" -maxdepth 1 -type f \( -name '*.sql.gz' -o -name '*.sha256' \) -mtime +"$RETENTION" -print -delete
  find "$DIR/binlog" -maxdepth 1 -type f -name 'binlog.*' -mtime +"$RETENTION" -print -delete
  find "$DIR/full" -maxdepth 1 -type f -name '*.partial' -mmin +120 -delete
}

binlog_copy() {
  local logs current f copied=0
  echo "FLUSH BINARY LOGS;" | msql >/dev/null
  # SHOW BINARY LOGS 的最后一个是当前正在写的文件，其余都已关闭
  logs=$(echo "SHOW BINARY LOGS;" | msql | awk '{print $1}')
  current=$(echo "$logs" | tail -n 1)
  for f in $logs; do
    [ "$f" = "$current" ] && continue
    [ -s "$DIR/binlog/$f" ] && continue
    docker exec "$CONTAINER" cat "/var/lib/mysql/$f" > "$DIR/binlog/$f.partial"
    mv "$DIR/binlog/$f.partial" "$DIR/binlog/$f"
    upload "$DIR/binlog/$f"
    copied=$((copied + 1))
  done
  echo "binlog：复制 ${copied} 个已关闭文件到 ${DIR}/binlog（当前写入 ${current}）"
}

case "$CMD" in
  full) full_backup ;;
  binlog) binlog_copy ;;
esac
[ "$UPLOAD_FAILED" = 0 ] || exit 1

# 成功（含上传）才记“最后成功时间”，供告警 shop-backup-stale（稳定性评估 2026-12-19 第 4 项）：
# {DIR}/metrics/shop_backup_{full|binlog}.prom，node exporter textfile 格式，由 alloy 读取（compose.yaml 把 {BACKUP_DIR}/metrics 挂进 alloy）。
# 先写临时文件再改名，alloy 不会读到半个文件。写失败不影响备份本身的退出码
metrics_dir="$DIR/metrics"
if mkdir -p "$metrics_dir" 2>/dev/null; then
  tmp_prom="$metrics_dir/.shop_backup_${CMD}.prom.$$"
  {
    echo "# HELP shop_backup_last_success_timestamp_seconds 备份脚本最后一次成功（含异地上传）的时间"
    echo "# TYPE shop_backup_last_success_timestamp_seconds gauge"
    echo "shop_backup_last_success_timestamp_seconds{kind=\"${CMD}\"} $(date +%s)"
  } > "$tmp_prom" 2>/dev/null && mv -f "$tmp_prom" "$metrics_dir/shop_backup_${CMD}.prom" \
    || { rm -f "$tmp_prom"; echo "警告：写备份指标失败（${metrics_dir}），告警 shop-backup-stale 会误报" >&2; }
fi
