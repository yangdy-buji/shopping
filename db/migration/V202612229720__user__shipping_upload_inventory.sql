-- 归属：user（个人数据清单 data_inventory）。中国站 C3-3d（变更 cn-#36）：登记支付的小程序发货信息上传表。
-- pay_shipping_upload 存付款用户 id 与包裹（运单号、已掩码的收件人手机号），随支付记录保留 7 年（与 pay_transaction 同口径），删除请求时保留不删。

INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (6002, 'payment', 'pay_shipping_upload', 'user_id,packages_json', 'PAYMENT', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Shipping info uploaded to WeChat for mini program payment settlement, kept with the payment records (tracking numbers and masked phone only)', UTC_TIMESTAMP(3));
