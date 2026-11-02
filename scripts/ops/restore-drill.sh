#!/usr/bin/env bash
# 恢复演练（docs/runbook/prod-docker.md“备份与恢复”；非功能与安全基线 §9：上线前一次、之后每季度一次）。
# 把 scripts/ops/mysql-backup.sh 的全量备份（可选再重放 binlog 做时间点恢复）恢复到一个临时 MySQL 容器并逐表校验行数，
# 不碰任何正在运行的环境。
#
#   scripts/ops/restore-drill.sh --backup backups/shop-prod/full/shop-prod-20261102T103000Z.sql.gz
#   scripts/ops/restore-drill.sh --backup FILE --binlog-dir backups/shop-prod/binlog [--until "2026-11-02 11:00:00"]
#   scripts/ops/restore-drill.sh --backup FILE --binlog-dir DIR --compare-live shop-prod     # 再与线上库逐表精确比对（演练时源库须静止）
#
# 参数：
#   --backup FILE        全量备份（.sql.gz；同目录有 .sha256 时先校验）
#   --binlog-dir DIR     重放 binlog：从转储记录的 SOURCE_LOG_FILE / POS 开始，依次应用 DIR 里该文件及之后的 binlog（只应用 shop 库）
#   --until "UTC 时间"   时间点恢复：mysqlbinlog --stop-datetime（UTC，格式 YYYY-MM-DD HH:MM:SS）
#   --compare-live NAME  与 compose 项目 NAME 的线上库逐表 COUNT(*) 精确比对（以及 Flyway 最高版本）
#   --name NAME          临时容器名（缺省 restore-drill-{时间}）
#   --keep               结束后保留临时容器（人工核对数据；用完 docker rm -f）
# 校验：表集合与转储一致；未重放 binlog 时每张表 COUNT(*) 等于转储中的行数（scripts/ops/dump_row_counts.py）；重放后行数 ≥ 转储；
# 输出 Flyway 最高版本与恢复耗时（对照 RTO ≤ 2 小时）。退出码：0 通过；1 校验失败；2 参数错误。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"

BACKUP=""
BINLOG_DIR=""
UNTIL=""
LIVE=""
NAME="restore-drill-$(date -u +%Y%m%d%H%M%S)"
KEEP=0
# 官方镜像不含 mysqlbinlog：使用同版本加 mysqlbinlog 的 shop-mysql-tools（deploy/docker/mysql-tools，缺失时自动构建）
MYSQL_IMAGE=${MYSQL_IMAGE:-shop-mysql-tools:8.4.13}
usage() { sed -n '2,21p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --backup) BACKUP=$2; shift 2 ;;
    --binlog-dir) BINLOG_DIR=$2; shift 2 ;;
    --until) UNTIL=$2; shift 2 ;;
    --compare-live) LIVE=$2; shift 2 ;;
    --name) NAME=$2; shift 2 ;;
    --keep) KEEP=1; shift ;;
    -h|--help) usage ;;
    *) echo "未知参数：$1" >&2; usage ;;
  esac
done
[ -n "$BACKUP" ] && [ -f "$BACKUP" ] || { echo "缺少 --backup 文件" >&2; usage; }
case "$NAME" in shop-*|shop) echo "临时容器名不能以 shop- 开头（避免与环境容器混淆）" >&2; exit 2 ;; esac

WORK=$(mktemp -d)
cleanup() {
  rm -rf "$WORK"
  if [ "$KEEP" = 0 ]; then docker rm -f "$NAME" >/dev/null 2>&1 || true; else echo "保留临时容器 ${NAME}（docker rm -f ${NAME}）"; fi
}
trap cleanup EXIT
T_START=$SECONDS
FAIL=0
bad() { echo "  [FAIL] $1"; FAIL=1; }

if [ -f "$BACKUP.sha256" ]; then
  # coreutils sha256sum（Linux）或 perl shasum（macOS），输出格式相同
  sumfile=$(basename "$BACKUP").sha256
  if command -v sha256sum >/dev/null; then check=(sha256sum -c); else check=(shasum -a 256 -c); fi
  (cd "$(dirname "$BACKUP")" && "${check[@]}" "$sumfile" >/dev/null) || { echo "校验和不符：${BACKUP}" >&2; exit 1; }
  echo "  [OK]   sha256 校验"
fi

echo "==> 统计转储中的行数"
python3 scripts/ops/dump_row_counts.py "$BACKUP" > "$WORK/dump.tsv"
echo "  转储含 $(wc -l < "$WORK/dump.tsv" | tr -d ' ') 张表、$(awk -F'\t' '{s+=$2} END {print s+0}' "$WORK/dump.tsv") 行"

if ! docker image inspect "$MYSQL_IMAGE" >/dev/null 2>&1 && [ "$MYSQL_IMAGE" = "shop-mysql-tools:8.4.13" ]; then
  echo "==> 构建 ${MYSQL_IMAGE}（deploy/docker/mysql-tools）"
  docker build -q -t "$MYSQL_IMAGE" deploy/docker/mysql-tools >/dev/null
fi
echo "==> 启动临时容器 ${NAME}（${MYSQL_IMAGE}，不映射端口）"
ROOT_PW=$(openssl rand -hex 16)
docker run -d --name "$NAME" --memory 1g -e MYSQL_ROOT_PASSWORD="$ROOT_PW" -e TZ=UTC "$MYSQL_IMAGE" \
  --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci --default-time-zone=+00:00 \
  --innodb-buffer-pool-size=256M >/dev/null
# 初始化期间的临时服务器不监听 TCP：按 TCP 探活，等到正式服务器就绪
for _ in $(seq 1 90); do
  docker exec -e MYSQL_PWD="$ROOT_PW" "$NAME" mysqladmin ping -h 127.0.0.1 -uroot --silent >/dev/null 2>&1 && break
  sleep 2
done
docker exec -e MYSQL_PWD="$ROOT_PW" "$NAME" mysqladmin ping -h 127.0.0.1 -uroot --silent >/dev/null || { echo "临时 MySQL 未就绪" >&2; exit 1; }
tmysql() { docker exec -i -e MYSQL_PWD="$ROOT_PW" "$NAME" mysql -uroot "$@"; }

echo "==> 导入全量备份"
T0=$SECONDS
gzip -dc "$BACKUP" | tmysql
echo "  导入耗时 $((SECONDS - T0)) 秒"

if [ -n "$BINLOG_DIR" ]; then
  pos_line=$(gzip -dc "$BACKUP" | head -n 100 | grep -m1 -o "SOURCE_LOG_FILE='[^']*', SOURCE_LOG_POS=[0-9]*" || true)
  [ -n "$pos_line" ] || { echo "转储里没有 binlog 位置（须用 --source-data=2 备份）" >&2; exit 1; }
  start_file=$(echo "$pos_line" | sed -E "s/SOURCE_LOG_FILE='([^']*)'.*/\1/")
  start_pos=$(echo "$pos_line" | sed -E 's/.*SOURCE_LOG_POS=([0-9]+)/\1/')
  files=$(find "$BINLOG_DIR" -maxdepth 1 -type f -name 'binlog.[0-9]*' ! -name '*.partial' -exec basename {} \; | sort \
    | awk -v s="$start_file" '$0 >= s')
  [ -n "$files" ] || { echo "${BINLOG_DIR} 里没有 ${start_file} 及之后的 binlog" >&2; exit 1; }
  echo "==> 重放 binlog：从 ${start_file}:${start_pos} 起 $(echo "$files" | wc -l | tr -d ' ') 个文件${UNTIL:+，截止 ${UNTIL} UTC}"
  echo "$files" | head -n 1 | grep -qx "$start_file" || { echo "缺少起始 binlog ${start_file}（副本不连续，不能做时间点恢复）" >&2; exit 1; }
  docker exec "$NAME" mkdir -p /tmp/binlog
  for f in $files; do docker cp -q "$BINLOG_DIR/$f" "$NAME:/tmp/binlog/$f"; done
  args=(--database=shop --start-position="$start_pos")
  [ -n "$UNTIL" ] && args+=(--stop-datetime="$UNTIL")
  T1=$SECONDS
  # 第一个文件从转储位置开始，之后的文件整段应用；mysqlbinlog 一次处理多个文件时 --start-position 只作用于第一个
  paths=()
  for f in $files; do paths+=("/tmp/binlog/$f"); done
  docker exec "$NAME" mysqlbinlog "${args[@]}" "${paths[@]}" | tmysql
  echo "  重放耗时 $((SECONDS - T1)) 秒"
fi

echo "==> 逐表校验行数（COUNT(*) 精确值）"
tables=$(echo "SELECT table_name FROM information_schema.tables WHERE table_schema = 'shop' AND table_type = 'BASE TABLE' ORDER BY 1;" | tmysql -N -B)
count_sql() { local t; for t in $1; do printf "SELECT '%s', COUNT(*) FROM shop.\`%s\`;\n" "$t" "$t"; done; }
count_sql "$tables" | tmysql -N -B | sort > "$WORK/restored.tsv"
cut -f1 "$WORK/dump.tsv" | sort > "$WORK/dump.tables"
cut -f1 "$WORK/restored.tsv" | sort > "$WORK/restored.tables"
if [ -z "$BINLOG_DIR" ]; then
  if ! diff -q "$WORK/dump.tables" "$WORK/restored.tables" >/dev/null; then
    bad "表集合与转储不一致：$(diff "$WORK/dump.tables" "$WORK/restored.tables" | grep '^[<>]' | tr '\n' ' ')"
  fi
else
  # 重放 binlog 后可以多出备份之后新建的表，但不能少
  missing=$(comm -23 "$WORK/dump.tables" "$WORK/restored.tables" | tr '\n' ' ')
  [ -z "$missing" ] || bad "恢复后缺少转储中的表：${missing}"
  added=$(comm -13 "$WORK/dump.tables" "$WORK/restored.tables" | tr '\n' ' ')
  [ -z "$added" ] || echo "  binlog 重放新增的表：${added}"
fi
mismatch=0
while IFS=$'\t' read -r t n; do
  r=$(awk -F'\t' -v t="$t" '$1 == t {print $2}' "$WORK/restored.tsv")
  if [ -z "$BINLOG_DIR" ]; then
    [ "$r" = "$n" ] || { bad "${t}：转储 ${n} 行，恢复后 ${r:-缺表} 行"; mismatch=$((mismatch + 1)); }
  else
    [ -n "$r" ] && [ "$r" -ge 0 ] || { bad "${t}：恢复后缺表"; mismatch=$((mismatch + 1)); }
  fi
done < "$WORK/dump.tsv"
total_dump=$(awk -F'\t' '{s+=$2} END {print s+0}' "$WORK/dump.tsv")
total_restored=$(awk -F'\t' '{s+=$2} END {print s+0}' "$WORK/restored.tsv")
[ "$mismatch" = 0 ] && echo "  [OK]   $(wc -l < "$WORK/restored.tsv" | tr -d ' ') 张表；转储 ${total_dump} 行，恢复后 ${total_restored} 行$([ -n "$BINLOG_DIR" ] && echo "（含 binlog 重放 +$((total_restored - total_dump))）")"
FLYWAY=$(echo "SELECT MAX(version) FROM shop.flyway_schema_history WHERE success = 1;" | tmysql -N -B 2>/dev/null || echo "?")
echo "  Flyway 最高版本：${FLYWAY}"

if [ -n "$LIVE" ]; then
  echo "==> 与线上库 ${LIVE}-mysql-1 逐表精确比对（演练时源库须静止，否则差异来自备份后的写入）"
  count_sql "$tables" | docker exec -i "${LIVE}-mysql-1" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B' | sort > "$WORK/live.tsv"
  if diff "$WORK/live.tsv" "$WORK/restored.tsv" > "$WORK/live.diff"; then
    echo "  [OK]   与线上库逐表行数一致"
  else
    bad "与线上库行数不一致：$(grep '^[<>]' "$WORK/live.diff" | head -n 10 | tr '\n' ' ')"
  fi
  LIVE_FLYWAY=$(echo "SELECT MAX(version) FROM shop.flyway_schema_history WHERE success = 1;" \
    | docker exec -i "${LIVE}-mysql-1" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B')
  [ "$LIVE_FLYWAY" = "$FLYWAY" ] && echo "  [OK]   Flyway 版本一致" || bad "Flyway 版本：线上 ${LIVE_FLYWAY}，恢复 ${FLYWAY}"
fi

echo "==> 恢复演练$([ "$FAIL" = 0 ] && echo 通过 || echo 失败)：总耗时 $((SECONDS - T_START)) 秒（RTO 目标 ≤ 2 小时）"
[ "$FAIL" = 0 ]
