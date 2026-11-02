-- 归属：settlement（资金与结算 §5“拒付败诉”按子单冲正；变更 iteration-4 #47）。
-- 拒付败诉按子单实付比例拆分（与交易 TaxProvider.reverse 共用 pricing-core DisputeSplit），结算不调交易，按自己的付款凭证取各子单实付与应交税：
-- 台账追加父单号、付款凭证中的实付（借 BUYER_RECEIPT_SUSPENSE）与应交税（贷 SALES_TAX_PAYABLE，含州规定费用）。
ALTER TABLE ledger_revenue_recognition
  ADD COLUMN parent_order_no VARCHAR(32)   NULL COMMENT '父单号（拒付按父单拆分）' AFTER seller_id,
  ADD COLUMN paid_booked     DECIMAL(18,2) NULL COMMENT '付款凭证借记 BUYER_RECEIPT_SUSPENSE 的实付' AFTER deferred_booked,
  ADD COLUMN tax_booked      DECIMAL(18,2) NULL COMMENT '付款凭证贷记 SALES_TAX_PAYABLE 的税与州规定费用' AFTER paid_booked,
  ADD KEY idx_parent (parent_order_no);

-- 回填已有子单的实付与税（父单号无法从凭证得到，旧行留空：一期上线前无生产数据）
UPDATE ledger_revenue_recognition r
   SET r.paid_booked = (SELECT COALESCE(SUM(p.amount), 0) FROM ledger_journal j JOIN ledger_posting p ON p.journal_no = j.journal_no
                         WHERE j.biz_type = 'PAY' AND j.biz_no = r.order_no AND p.account_code = 'BUYER_RECEIPT_SUSPENSE' AND p.direction = 'D'),
       r.tax_booked  = (SELECT COALESCE(SUM(p.amount), 0) FROM ledger_journal j JOIN ledger_posting p ON p.journal_no = j.journal_no
                         WHERE j.biz_type = 'PAY' AND j.biz_no = r.order_no AND p.account_code = 'SALES_TAX_PAYABLE' AND p.direction = 'C');
