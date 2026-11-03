-- 归属：user（data_inventory）。一期收尾切片 F（变更 iteration-4 #398、#399，检查表 D2）：补登切片 P 新增的支付侧个人数据。
-- 删除请求由支付模块处理器执行（handler = payment）：渠道解除已保存的支付方式后删除本地记录、渠道客户去标识；
-- 支付单、交易与退款记录仍按 7 年法定保留（id 45，回执中注明）。只插入不存在的行。
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (47, 'payment', 'saved_payment_method', 'user_id,channel_pm_id,brand,last4,exp_month,exp_year,fingerprint', 'PAYMENT', 1, 'until deleted by the buyer or account closure', 'DELETE', 1, 'payment', NULL, UTC_TIMESTAMP(3)),
  (48, 'payment', 'pay_customer', 'user_id,channel_customer_id', 'IDENTIFIER', 0, 'until account closure', 'ANONYMIZE', 1, 'payment', NULL, UTC_TIMESTAMP(3));
