#!/usr/bin/env bash
# dev 一次性清理（UAT E18，变更 iteration-5 #724）：迭代 2 早期的演示子单在履约模块上线前付款，没有发货单，
# 支付成功时库存已 DEDUCT（locked → committed），之后再也不会出库，committed 永远挂着，库存对账每天报 COMMITTED 差异。
# 只在 dev 存在（生产从第一单起就有履约），所以不写进 Flyway。
#
# 做法（数据驱动，可重复执行）：找出“子单 WAIT_SHIP、付款早于 2026-11-02、没有任何发货单、有 DEDUCT 流水、还没有本脚本的回补流水”的行，
# 在一个事务内按行写一条 RESTORE 流水（reason = DEV_ORPHAN_COMMITTED_RELEASE，committed − n、available + n，after_* 为写入时的结果）
# 并同步更新 stock（条件 committed ≥ n，version + 1）。流水与库存一起变，LEDGER 核对仍平。子单状态不动（仍是 WAIT_SHIP 的历史演示单）。
#
# 用法：
#   scripts/ops/dev-release-orphan-commitments.sh            # 只列出会处理的行（默认）
#   scripts/ops/dev-release-orphan-commitments.sh --apply    # 执行
# 环境变量：MYSQL_CONTAINER（默认 shop-mysql-1，staging 不需要执行）、DB_USER / DB_PASSWORD / DB_NAME（默认 shop）
set -euo pipefail

CONTAINER="${MYSQL_CONTAINER:-shop-mysql-1}"
DB_USER="${DB_USER:-shop}"
DB_PASSWORD="${DB_PASSWORD:-shop}"
DB_NAME="${DB_NAME:-shop}"
CUTOFF="2026-11-02 00:00:00"
REASON="DEV_ORPHAN_COMMITTED_RELEASE"

case "${1:-}" in
  --apply) APPLY=1 ;;
  "" | --dry-run) APPLY=0 ;;
  *) echo "usage: $0 [--dry-run|--apply]" >&2; exit 2 ;;
esac

if [[ "$CONTAINER" != shop-mysql-1 && "${ALLOW_OTHER_CONTAINER:-}" != 1 ]]; then
  echo "只用于 dev（shop-mysql-1）；确需其他容器设 ALLOW_OTHER_CONTAINER=1" >&2
  exit 2
fi

mysql() {
  docker exec -i "$CONTAINER" sh -c "MYSQL_PWD='$DB_PASSWORD' mysql -u'$DB_USER' '$DB_NAME' --table"
}

# 候选：DEDUCT 流水 × 子单 WAIT_SHIP × 无发货单 × 尚未回补
CANDIDATES="
  SELECT l.id AS deduct_id, l.seller_id, l.offer_id, l.item_id, l.warehouse_id, l.biz_no, l.delta_committed AS qty
  FROM stock_log l
  JOIN trade_order o ON o.order_no = l.biz_no
  WHERE l.biz_type = 'DEDUCT' AND l.delta_committed > 0
    AND o.status = 'WAIT_SHIP' AND o.paid_at < '${CUTOFF}'
    AND NOT EXISTS (SELECT 1 FROM delivery_order d WHERE d.order_no = o.order_no)
    AND NOT EXISTS (SELECT 1 FROM stock_log r WHERE r.biz_type = 'RESTORE' AND r.biz_no = l.biz_no
                    AND r.item_id = l.item_id AND r.warehouse_id = l.warehouse_id)"

echo "== 候选（${CONTAINER}）"
mysql <<SQL
SELECT c.biz_no, c.offer_id, c.warehouse_id, c.qty, s.available, s.committed
FROM (${CANDIDATES}) c JOIN stock s ON s.offer_id = c.offer_id AND s.warehouse_id = c.warehouse_id
ORDER BY c.biz_no;
SQL

DUP=$(docker exec -i "$CONTAINER" sh -c "MYSQL_PWD='$DB_PASSWORD' mysql -u'$DB_USER' '$DB_NAME' -N" <<SQL
SELECT COUNT(*) FROM (SELECT offer_id, warehouse_id FROM (${CANDIDATES}) c GROUP BY offer_id, warehouse_id HAVING COUNT(*) > 1) x;
SQL
)
if [[ "$DUP" != 0 ]]; then
  echo "同一库存行有多条候选（after_* 需逐条累计），本脚本不处理，请人工核对" >&2
  exit 1
fi

if [[ "$APPLY" != 1 ]]; then
  echo "（未执行；确认无误后加 --apply）"
  exit 0
fi

mysql <<SQL
START TRANSACTION;
SET @now = UTC_TIMESTAMP(3);
CREATE TEMPORARY TABLE tmp_orphan AS
  SELECT c.*, s.id AS stock_id FROM (${CANDIDATES}) c
  JOIN stock s ON s.offer_id = c.offer_id AND s.warehouse_id = c.warehouse_id
  WHERE s.committed >= c.qty;
INSERT INTO stock_log (id, seller_id, offer_id, item_id, warehouse_id, biz_type, biz_no,
  delta_available, delta_locked, delta_committed, delta_defective,
  after_available, after_locked, after_committed, after_defective, unit_cost, reason, operator, created_at)
SELECT UUID_SHORT(), t.seller_id, t.offer_id, t.item_id, t.warehouse_id, 'RESTORE', t.biz_no,
  t.qty, 0, -t.qty, 0,
  s.available + t.qty, s.locked, s.committed - t.qty, s.defective, NULL, '${REASON}', 'SYSTEM', @now
FROM tmp_orphan t JOIN stock s ON s.id = t.stock_id;
UPDATE stock s JOIN tmp_orphan t ON t.stock_id = s.id
  SET s.available = s.available + t.qty, s.committed = s.committed - t.qty, s.version = s.version + 1, s.updated_at = @now
  WHERE s.committed >= t.qty;
SELECT COUNT(*) AS released_rows, COALESCE(SUM(qty), 0) AS released_qty FROM tmp_orphan;
DROP TEMPORARY TABLE tmp_orphan;
COMMIT;
SQL
echo "完成。次日 03:40 的库存对账（report.inventory-recon）不再出现这些键，历史日的 OPEN 行会被自动关闭（变更 iteration-5 #723）。"
