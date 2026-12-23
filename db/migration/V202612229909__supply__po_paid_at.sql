-- 归属：supply。设计变更 iteration-5 #1043：采购单“已付”改看 paid_at（只写一次，不被后续写回覆盖）。
-- 原先只看 last_action = 'PAID'，付款后续传遇到需人工、业务拒绝时被改写，人工重试会再付一次；账号停用 / 拒单会作废并自动换源重新下单。
-- 新列可空，旧版本应用不读它（前向兼容）。
ALTER TABLE supply_purchase_order
  ADD COLUMN paid_at DATETIME(3) NULL COMMENT '向供应商付款完成（含付款处理中、无应付）的时间；非空 = 已付：不再付款、不自动换源';

-- 回填 1：付款调用轨迹里最早一次 PAID / PENDING（也覆盖 last_action 已被 bug 改写掉的单）
UPDATE supply_purchase_order p
  JOIN (SELECT po_id, MIN(created_at) AS t
          FROM supply_po_call
         WHERE operation = 'PAY' AND outcome IN ('PAID', 'PENDING')
         GROUP BY po_id) c ON c.po_id = p.id
   SET p.paid_at = c.t
 WHERE p.paid_at IS NULL;

-- 回填 2：供应商订单登记的付款时间
UPDATE supply_purchase_order p
  JOIN (SELECT po_id, MIN(paid_at) AS t
          FROM supply_supplier_order
         WHERE paid_at IS NOT NULL
         GROUP BY po_id) o ON o.po_id = p.id
   SET p.paid_at = o.t
 WHERE p.paid_at IS NULL;

-- 回填 3：仍标着 last_action = 'PAID' 的（无应付直接记 PAID 的分支没有调用轨迹）
UPDATE supply_purchase_order
   SET paid_at = updated_at
 WHERE paid_at IS NULL AND last_action = 'PAID';
