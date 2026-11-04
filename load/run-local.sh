#!/usr/bin/env bash
# 本机隔离环境压测（迭代 4 用户决定 #6：本机只做场景脚本、在隔离临时环境找瓶颈并修复、防超卖；“压测达标”待类生产环境）。
# 用 docker run 起独立容器（名称前缀 i4load-，独立网络与数据，不碰 compose 项目 shop / shop-staging），结束删除。
# 压测期间独占本机资源：先拿互斥锁 /tmp/shop-full-verify.lock（与全量 ./mvnw verify 互斥），退出（含异常）时释放。
#
#   load/run-local.sh                                   # 默认：准备数据 → 混合场景稳态 → 阶梯加压 → 热门单品抢购 → 查库核对 → 删除
#   IMAGE=shop-app:abc1234 RATE=40 RAMP_RATE=150 HOT_VUS=80 load/run-local.sh
#   KEEP=1 load/run-local.sh                            # 结束后保留容器（排查用；用完 KEEP=0 load/run-local.sh --down）
#   load/run-local.sh --down                            # 只删除 i4load- 容器与网络
#
# 结果写到 target/load/（k6 汇总、慢查询、容器资源、超卖核对），整理后记录到 docs/perf/iteration-4.md。
# 压测专用的风控阈值、待付款配额只写进临时库（risk_config / sys_config），不进迁移、不进任何共享环境。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

IMAGE=${IMAGE:-shop-app:local}
RATE=${RATE:-30}
DURATION=${DURATION:-2m}
RAMP_RATE=${RAMP_RATE:-120}
HOT_VUS=${HOT_VUS:-60}
HOT_STOCK=${HOT_STOCK:-20}
PRODUCTS=${PRODUCTS:-30}
BUYERS=${BUYERS:-160}
K6_IMAGE=${K6_IMAGE:-grafana/k6:1.4.2}
WEB_CPUS=${WEB_CPUS:-2}
WEB_MEM=${WEB_MEM:-1536m}
API_PORT=${API_PORT:-38080}
MAILPIT_PORT=${MAILPIT_PORT:-38025}
NET=i4load-net
OUT=target/load
LOCK=/tmp/shop-full-verify.lock
P=i4load

down() {
  docker rm -f ${P}-k6 ${P}-web ${P}-worker ${P}-mysql ${P}-redis ${P}-opensearch ${P}-mailpit ${P}-stripe-mock >/dev/null 2>&1 || true
  docker network rm $NET >/dev/null 2>&1 || true
}

if [ "${1:-}" = "--down" ]; then
  down
  exit 0
fi

mkdir -p "$OUT"
echo "==> 获取互斥锁 ${LOCK}（等待其他人的全量 verify / 压测结束）"
until mkdir "$LOCK" 2>/dev/null; do sleep 30; done
cleanup() {
  # 应用日志留给排查（JSON 日志，已掩码个人信息）
  docker logs ${P}-web > "$OUT/web.log" 2>&1 || true
  docker logs ${P}-worker > "$OUT/worker.log" 2>&1 || true
  [ "${KEEP:-0}" = 1 ] || down
  rmdir "$LOCK" 2>/dev/null || true
  [ -n "${CLEAR_PID:-}" ] && kill "$CLEAR_PID" 2>/dev/null || true
  [ -n "${MEM_PID:-}" ] && kill "$MEM_PID" 2>/dev/null || true
}
trap cleanup EXIT

down
docker network create $NET >/dev/null
DB_PWD=$(openssl rand -hex 12)
ADMIN_PWD=$(openssl rand -hex 12)

sql() { docker exec -e MYSQL_PWD="$DB_PWD" ${P}-mysql mysql -ushop -N -B shop -e "$1"; }

echo "==> 启动依赖（MySQL 慢查询日志阈值 50 毫秒写表）"
docker run -d --name ${P}-mysql --network $NET -e MYSQL_DATABASE=shop -e MYSQL_USER=shop -e MYSQL_PASSWORD="$DB_PWD" \
  -e MYSQL_ROOT_PASSWORD="$DB_PWD" -e TZ=UTC --memory 1g mysql:8.4.13 \
  --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci --default-time-zone=+00:00 \
  --slow-query-log=ON --long-query-time=0.05 --log-output=TABLE --max-connections=300 >/dev/null
docker run -d --name ${P}-redis --network $NET --memory 256m redis:7.4.12-alpine redis-server --notify-keyspace-events Egx >/dev/null
docker run -d --name ${P}-opensearch --network $NET -e discovery.type=single-node -e DISABLE_SECURITY_PLUGIN=true \
  -e DISABLE_INSTALL_DEMO_CONFIG=true -e OPENSEARCH_JAVA_OPTS="-Xms320m -Xmx320m" --memory 768m \
  opensearchproject/opensearch:2.19.7 >/dev/null
docker run -d --name ${P}-mailpit --network $NET -p 127.0.0.1:${MAILPIT_PORT}:8025 -e MP_MAX_MESSAGES=5000 axllent/mailpit:v1.31.6 >/dev/null
docker run -d --name ${P}-stripe-mock --network $NET --memory 128m stripe/stripe-mock:v0.206.0 >/dev/null
for _ in $(seq 1 60); do
  docker exec ${P}-mysql mysqladmin ping -h 127.0.0.1 -uroot -p"$DB_PWD" --silent >/dev/null 2>&1 && break
  sleep 2
done

APP_ENV=(-e DB_HOST=${P}-mysql -e DB_USERNAME=shop -e DB_PASSWORD="$DB_PWD" -e REDIS_HOST=${P}-redis
  -e OPENSEARCH_URL=http://${P}-opensearch:9200 -e OPENSEARCH_REPLICAS=0 -e SHOP_ENV=staging
  -e SHOP_DATA_KEY="$(openssl rand -base64 32)" -e SHOP_HMAC_KEY="$(openssl rand -base64 32)"
  -e BOOTSTRAP_ADMIN_EMAIL=admin@example.test -e BOOTSTRAP_ADMIN_PASSWORD="$ADMIN_PWD" -e SECURE_COOKIES=false
  -e MAIL_HOST=${P}-mailpit -e MAIL_PORT=1025 -e STRIPE_BASE_URL=http://${P}-stripe-mock:12111 -e STRIPE_API_KEY=sk_test_123
  -e STRIPE_WEBHOOK_SECRET="whsec_$(openssl rand -hex 16)" -e EASYPOST_BASE_URL=http://127.0.0.1:9 -e EASYPOST_API_KEY=mock
  -e OTEL_SDK_DISABLED=true -e DB_POOL_SIZE="${DB_POOL_SIZE:-20}")
# 带内存上限时 JVM 堆 ≈ 上限 × 65%（与 compose 一致）
JAVA_OPTS_APP="-XX:MaxRAMPercentage=55 -XX:MaxMetaspaceSize=320m -XX:ReservedCodeCacheSize=128m -Duser.timezone=UTC -Dfile.encoding=UTF-8"

echo "==> 迁移（${IMAGE}）"
docker run --rm --network $NET "${APP_ENV[@]}" -e SPRING_PROFILES_ACTIVE=migrate -e JAVA_OPTS="$JAVA_OPTS_APP" --memory 1g "$IMAGE" \
  > "$OUT/migrate.log" 2>&1
# 压测专用阈值：只写临时库（发验证码 / 注册频率、待付款配额）
sql "INSERT INTO risk_config (config_key, config_value, updated_by, updated_at) VALUES
  ('velocity.SEND_OTP', JSON_OBJECT('rules', JSON_ARRAY(JSON_OBJECT('dim','IP','window','1h','challengeAt',1000000))), 0, UTC_TIMESTAMP(3)),
  ('velocity.SIGN_UP', JSON_OBJECT('rules', JSON_ARRAY(JSON_OBJECT('dim','IP','window','1h','challengeAt',1000000))), 0, UTC_TIMESTAMP(3))
  ON DUPLICATE KEY UPDATE config_value = VALUES(config_value);
  INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at)
  VALUES ('trade.unpaid-quota', '1000', 'INT', 'load test only', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
  ON DUPLICATE KEY UPDATE config_value = '1000';"

echo "==> 启动 web（${WEB_CPUS} CPU / ${WEB_MEM}）与 worker"
docker run -d --name ${P}-web --network $NET -p 127.0.0.1:${API_PORT}:8080 "${APP_ENV[@]}" -e SPRING_PROFILES_ACTIVE=web \
  -e JAVA_OPTS="$JAVA_OPTS_APP" --cpus "$WEB_CPUS" --memory "$WEB_MEM" "$IMAGE" >/dev/null
docker run -d --name ${P}-worker --network $NET "${APP_ENV[@]}" -e SPRING_PROFILES_ACTIVE=worker \
  -e JAVA_OPTS="$JAVA_OPTS_APP" --cpus 1 --memory 1024m "$IMAGE" >/dev/null
for _ in $(seq 1 90); do
  docker exec ${P}-web curl -fs localhost:8081/actuator/health/readiness >/dev/null 2>&1 && break
  sleep 2
done

echo "==> 准备数据（${PRODUCTS} 个商品 + 热门单品库存 ${HOT_STOCK}，${BUYERS} 个买家）"
LOAD_ADMIN_PASSWORD="$ADMIN_PWD" python3 load/setup.py --api "http://localhost:${API_PORT}" --mailpit "http://localhost:${MAILPIT_PORT}" \
  --out "$OUT/data.json" --products "$PRODUCTS" --hot-stock "$HOT_STOCK" --buyers "$BUYERS"
# 等索引：worker 的部署引导任务全量重建后搜索才有结果
for _ in $(seq 1 60); do
  n=$(curl -s "http://localhost:${API_PORT}/api/buyer/v1/catalog/search?q=Loadbrand&size=1" | jq -r '.total // .totalHits // (.items | length) // 0' 2>/dev/null || echo 0)
  [ "${n:-0}" != 0 ] && [ "${n:-0}" != null ] && break
  sleep 5
done

# 每 10 秒采样 web 的内存构成（堆 / 非堆 / 直接缓冲）、线程、连接池排队与容器内存，排查容器 OOM
( while true; do
    m=$(docker exec ${P}-web curl -s -m 5 localhost:8081/actuator/prometheus 2>/dev/null \
      | awk '/^jvm_memory_used_bytes\{.*area="heap"/{h+=$NF} /^jvm_memory_used_bytes\{.*area="nonheap"/{n+=$NF}
             /^jvm_buffer_memory_used_bytes\{.*id="direct"/{d+=$NF} /^jvm_threads_live_threads/{t=$NF}
             /^hikaricp_connections_pending/{p=$NF} /^hikaricp_connections_active/{a=$NF}
             END{printf "%d\t%d\t%d\t%d\t%d\t%d", h/1048576, n/1048576, d/1048576, t, a, p}')
    c=$(docker stats --no-stream --format '{{.MemUsage}}' ${P}-web 2>/dev/null | cut -d/ -f1)
    printf '%s\t%s\t%s\n' "$(date -u +%H:%M:%S)" "${m:-down}" "${c:-}" >> "$OUT/web-mem.tsv"
    sleep 10
  done ) &
MEM_PID=$!
printf 'time\theap_mb\tnonheap_mb\tdirect_mb\tthreads\tdb_active\tdb_pending\tcontainer\n' > "$OUT/web-mem.tsv"

# stripe-mock 下同步确认固定失败，付款失败计数（Redis pay:*）会触发人机验证 / 暂停：临时库里每 5 秒清掉（只为压测下单链路）
( while true; do docker exec ${P}-redis sh -c "redis-cli --scan --pattern 'pay:*' | xargs -r redis-cli del" >/dev/null 2>&1; sleep 5; done ) &
CLEAR_PID=$!

k6() {
  local script=$1 name=$2; shift 2
  docker run --rm --name ${P}-k6 --network $NET -v "$PWD/load:/scripts:ro" -v "$PWD/$OUT:/work" -e API=http://${P}-web:8080 -e DATA=/work/data.json \
    "$@" "$K6_IMAGE" run --quiet --summary-export "/work/${name}-summary.json" "/scripts/${script}" > "$OUT/${name}.txt" 2>&1 || true
  tail -n 45 "$OUT/${name}.txt"
}

stats() { docker stats --no-stream --format "table {{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}" ${P}-web ${P}-worker ${P}-mysql ${P}-opensearch ${P}-redis > "$OUT/stats-$1.txt"; }

docker exec -e MYSQL_PWD="$DB_PWD" ${P}-mysql mysql -uroot -e \
  "TRUNCATE mysql.slow_log; TRUNCATE performance_schema.events_statements_summary_by_digest"
echo "==> 混合场景稳态（${RATE} 次动作/秒，${DURATION}）"
( sleep 60; stats steady ) &
k6 mixed.js steady -e RATE="$RATE" -e DURATION="$DURATION"
# 稳态结束时的连接获取次数与请求数：两者之比 = 平均每个请求获取连接的次数
docker exec ${P}-web curl -s localhost:8081/actuator/prometheus \
  | grep -E '^(hikaricp_connections_acquire_seconds_(sum|count)|http_server_requests_seconds_count)' > "$OUT/actuator-steady.txt" 2>/dev/null || true
echo "==> 混合场景阶梯加压（到 ${RAMP_RATE} 次动作/秒）"
# 阶梯最高档时取容器资源与 web 的连接池 / 接口计数快照（临时环境没有 Prometheus）
( sleep 200; stats ramp; docker exec ${P}-web curl -s localhost:8081/actuator/prometheus \
    | grep -E '^(hikaricp_connections_(active|idle|pending|max)|hikaricp_connections_acquire_seconds_(sum|count)|jvm_threads_live|process_cpu_usage|http_server_requests_seconds_(count|sum))' \
    > "$OUT/actuator-ramp.txt" 2>/dev/null ) &
k6 mixed.js ramp -e RATE="$RAMP_RATE" -e RAMP=1 -e MAX_VUS="${MAX_VUS:-110}"
# 慢查询（> 50 毫秒）与语句摘要（performance_schema，按总耗时；看次数可发现 N+1）
docker exec -e MYSQL_PWD="$DB_PWD" ${P}-mysql mysql -uroot -B -e \
  "SELECT COUNT(*) AS n, ROUND(SUM(TIME_TO_SEC(query_time) + MICROSECOND(query_time) / 1e6), 2) AS total_s,
     ROUND(MAX(TIME_TO_SEC(query_time) + MICROSECOND(query_time) / 1e6), 3) AS max_s,
     LEFT(REGEXP_REPLACE(CONVERT(sql_text USING utf8mb4), '[0-9]+', 'N'), 160) AS q
   FROM mysql.slow_log GROUP BY q ORDER BY total_s DESC LIMIT 25" > "$OUT/slow-queries.tsv" || true
docker exec -e MYSQL_PWD="$DB_PWD" ${P}-mysql mysql -uroot -B -e \
  "SELECT COUNT_STAR AS n, ROUND(SUM_TIMER_WAIT / 1e12, 2) AS total_s, ROUND(AVG_TIMER_WAIT / 1e9, 2) AS avg_ms,
     ROUND(MAX_TIMER_WAIT / 1e9, 1) AS max_ms, LEFT(DIGEST_TEXT, 170) AS q
   FROM performance_schema.events_statements_summary_by_digest WHERE SCHEMA_NAME = 'shop'
   ORDER BY SUM_TIMER_WAIT DESC LIMIT 30" > "$OUT/digests.tsv" || true

echo "==> 热门单品抢购（${HOT_VUS} 个买家同时下单，库存 ${HOT_STOCK}）"
HOT=$(jq -r '.hot.offerId' "$OUT/data.json")
k6 hot-item.js hot -e VUS="$HOT_VUS"

echo "==> 超卖核对（库存表与订单表）"
q() { docker exec -e MYSQL_PWD="$DB_PWD" ${P}-mysql mysql -uroot -N -B shop -e "$1"; }
STOCK_SUM=$(q "SELECT COALESCE(SUM(available + locked + committed), 0) FROM stock WHERE offer_id = $HOT")
STOCK_ROWS=$(q "SELECT CONCAT_WS(' ', warehouse_id, available, locked, committed) FROM stock WHERE offer_id = $HOT")
OPEN_QTY=$(q "SELECT COALESCE(SUM(i.quantity), 0) FROM order_item i JOIN trade_order o ON o.order_no = i.order_no
  WHERE i.offer_id = $HOT AND o.status <> 'CLOSED'")
NEG=$(q "SELECT COUNT(*) FROM stock WHERE available < 0 OR locked < 0 OR committed < 0")
SUCCESS=$(jq -r '.metrics.hot_submit_success.count // 0' "$OUT/hot-summary.json")
REJECTED=$(jq -r '.metrics.hot_submit_rejected.count // 0' "$OUT/hot-summary.json")
ERRORS=$(jq -r '.metrics.hot_submit_error.count // 0' "$OUT/hot-summary.json")
VERDICT=PASS
num() { printf '%.0f' "$1"; }
[ "$(num "$OPEN_QTY")" -le "$HOT_STOCK" ] || VERDICT="FAIL：未关闭订单数量 ${OPEN_QTY} > 库存 ${HOT_STOCK}（超卖）"
[ "$(num "$STOCK_SUM")" -eq "$HOT_STOCK" ] || VERDICT="FAIL：可售 + 预占 + 已扣减 = ${STOCK_SUM}，应等于入库 ${HOT_STOCK}"
[ "$NEG" -eq 0 ] || VERDICT="FAIL：库存出现负数行 ${NEG}"
[ "$SUCCESS" -eq "$(num "$OPEN_QTY")" ] || VERDICT="FAIL：k6 提交成功 ${SUCCESS} 与库里未关闭订单数量 ${OPEN_QTY} 不一致"
NOTE=""
if [ "$VERDICT" = PASS ] && [ "$HOT_VUS" -gt "$HOT_STOCK" ] && [ "$SUCCESS" -lt "$HOT_STOCK" ]; then
  NOTE="（注意：抢购人数多于库存但只成交 ${SUCCESS} 件，少卖——查看 hot.txt 的拒绝原因）"
fi
{
  echo "热门单品 ${HOT}：入库 ${HOT_STOCK}，抢购 ${HOT_VUS} 人"
  echo "库存行（仓 可售 预占 已扣减）：${STOCK_ROWS}"
  echo "未关闭订单数量 ${OPEN_QTY}；k6 提交成功 ${SUCCESS}、库存不足等拒绝 ${REJECTED}、异常 ${ERRORS}；负数库存行 ${NEG}"
  echo "结论：${VERDICT}${NOTE}"
} | tee "$OUT/oversell.txt"
stats end
echo "==> 结果在 ${OUT}/"
[ "$VERDICT" = PASS ]
