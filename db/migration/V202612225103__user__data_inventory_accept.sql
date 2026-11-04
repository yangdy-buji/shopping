-- 归属：user（data_inventory）。验收修复 B（变更 iteration-5 #330–#332）。
-- ① 登记的字段不是实际列的改正；② 真正含个人信息未登记的照实登记（处理或保留口径）；③ 带 user_id 的商业记录登记为豁免，理由写清，请律师确认（docs/legal/review-checklist.md）。
-- retained_reason 是对买家的回执文案（英文），同一模块取第一条。id 段 5100–5159。

UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'product:offer:capability'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"product:offer:capability"') AND NOT JSON_CONTAINS(permissions, '"*"');

-- ① 字段改正
UPDATE data_inventory SET field_name = 'user_id,receiver_snapshot' WHERE module = 'trade' AND table_name = 'trade_order';
UPDATE data_inventory SET field_name = 'user_id,payment_brief,risk_identity' WHERE module = 'trade' AND table_name = 'parent_order';
UPDATE data_inventory SET field_name = 'old_receiver_enc,new_receiver_enc' WHERE module = 'trade' AND table_name = 'order_address_change';
UPDATE data_inventory SET field_name = 'receiver_snapshot,receiver_city,receiver_state,receiver_zip' WHERE module = 'fulfillment' AND table_name = 'delivery_order';
UPDATE data_inventory SET field_name = 'user_id,return_address_snapshot' WHERE module = 'aftersale' AND table_name = 'aftersale_order';
UPDATE data_inventory SET field_name = 'user_id' WHERE module = 'cs' AND table_name = 'compensation_order';
UPDATE data_inventory SET field_name = 'user_id' WHERE module = 'user' AND table_name = 'refund_risk_event';
UPDATE data_inventory SET field_name = 'user_id' WHERE module = 'payment' AND table_name = 'pay_order';
UPDATE data_inventory SET field_name = 'name,phone_cipher,phone_masked,home_zip' WHERE module = 'fulfillment' AND table_name = 'service_technician';
UPDATE data_inventory SET field_name = 'address_snapshot,service_zip,service_state' WHERE module = 'fulfillment' AND table_name = 'service_work_order';

INSERT INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  -- ② 购物车：删除请求时清除（交易模块处理器）
  (5100, 'trade', 'cart_item', 'user_id,offer_id,quantity', 'COMMERCIAL', 0, 'until account closure', 'DELETE', 1, 'trade', NULL, UTC_TIMESTAMP(3)),
  (5101, 'trade', 'cart_meta', 'user_id', 'COMMERCIAL', 0, 'until account closure', 'DELETE', 1, 'trade', NULL, UTC_TIMESTAMP(3)),
  -- ② 真正含个人信息
  (5102, 'payment', 'pay_transaction', 'client_ip,card_fingerprint', 'PAYMENT', 1, '7 years', 'RETAIN', 1, 'RETAINED', 'Payment attempts kept 7 years for chargeback evidence, fraud prevention and accounting', UTC_TIMESTAMP(3)),
  (5103, 'trade', 'purchase_record', 'user_id,address_hash,device_hash,card_fingerprint', 'SECURITY', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Purchase-limit records kept with the order (hashed values only)', UTC_TIMESTAMP(3)),
  (5104, 'fulfillment', 'voucher', 'buyer_id,phone_last4_hash,backup_code_cipher', 'COMMERCIAL', 1, '2 years after expiry', 'RETAIN', 1, 'RETAINED', 'Voucher records kept to honor and audit prepaid services', UTC_TIMESTAMP(3)),
  (5105, 'fulfillment', 'package', 'dest_zip,delivered_zip', 'ADDRESS', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Shipping records kept for carrier claims and tax (2 years)', UTC_TIMESTAMP(3)),
  (5106, 'fulfillment', 'tracking_event', 'zip', 'ADDRESS', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Shipping records kept for carrier claims and tax (2 years)', UTC_TIMESTAMP(3)),
  (5107, 'aftersale', 'return_shipment', 'signed_zip', 'ADDRESS', 0, '2 years after closure', 'RETAIN', 1, 'RETAINED', 'Return and refund records kept for accounting and disputes', UTC_TIMESTAMP(3)),
  (5108, 'inventory', 'sourcing_log', 'ship_to_zip,ship_to_state', 'ADDRESS', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Sourcing records kept for tax and inventory audit (ZIP and state only)', UTC_TIMESTAMP(3)),
  (5109, 'channel-payment', 'payment_webhook_inbox', 'payload_enc', 'PAYMENT', 1, '90 days', 'RETAIN', 1, 'RETAINED', 'Encrypted provider callbacks deleted after 90 days', UTC_TIMESTAMP(3)),
  (5110, 'channel-logistics', 'logistics_webhook_inbox', 'payload_enc', 'ADDRESS', 1, '90 days', 'RETAIN', 1, 'RETAINED', 'Encrypted carrier callbacks deleted after 90 days', UTC_TIMESTAMP(3)),
  (5111, 'channel-open', 'open_webhook_inbox', 'payload_enc', 'COMMUNICATION', 1, '90 days', 'RETAIN', 1, 'RETAINED', 'Encrypted support-tool callbacks deleted after 90 days', UTC_TIMESTAMP(3)),
  (5112, 'user', 'admin_account', 'login_email,name,mfa_secret_enc', 'CONTACT', 1, 'While employed + 1 year', 'RETAIN', 1, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3)),
  (5113, 'fulfillment', 'service_provider', 'name,contact_cipher', 'CONTACT', 1, 'While engaged', 'RETAIN', 1, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3)),
  (5114, 'product', 'brand_authorization', 'evidence', 'IDENTIFIER', 0, 'While authorized + 2 years', 'RETAIN', 1, 'RETAINED', 'Brand authorization records from sellers, not buyer data', UTC_TIMESTAMP(3)),
  -- ③ 带 user_id 的商业记录（只有内部 id，没有姓名、地址、联系方式）：不随删除请求清除，请律师确认
  (5120, 'aftersale', 'aftersale_recall_line', 'user_id', 'COMMERCIAL', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Product safety recall records kept as required (internal id only)', UTC_TIMESTAMP(3)),
  (5121, 'promotion', 'coupon', 'buyer_id', 'COMMERCIAL', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Promotion records kept with the order for accounting (internal id only)', UTC_TIMESTAMP(3)),
  (5122, 'fulfillment', 'credential_delivery', 'buyer_id', 'COMMERCIAL', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Delivery records kept for disputes (internal id only)', UTC_TIMESTAMP(3)),
  (5123, 'fulfillment', 'delivery_delay_notice', 'buyer_id,response', 'COMMERCIAL', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Mail Order Rule notice records kept as compliance evidence', UTC_TIMESTAMP(3)),
  (5124, 'fulfillment', 'fulfillment_order', 'buyer_id', 'COMMERCIAL', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Shipping records kept for carrier claims and tax (2 years)', UTC_TIMESTAMP(3)),
  (5125, 'notification', 'notification_order_digest', 'user_id,payload', 'COMMERCIAL', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Order confirmation bookkeeping (no contact details)', UTC_TIMESTAMP(3)),
  (5126, 'promotion', 'promotion_order_lock', 'buyer_id', 'COMMERCIAL', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Promotion records kept with the order for accounting (internal id only)', UTC_TIMESTAMP(3)),
  (5127, 'promotion', 'promotion_usage', 'buyer_id', 'COMMERCIAL', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Promotion records kept with the order for accounting (internal id only)', UTC_TIMESTAMP(3)),
  (5128, 'trade', 'recall_notice', 'user_id', 'COMMERCIAL', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Product safety recall records kept as required (internal id only)', UTC_TIMESTAMP(3)),
  (5129, 'user', 'refund_risk', 'user_id,manual_reason', 'SECURITY', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Fraud prevention and security exception', UTC_TIMESTAMP(3)),
  (5130, 'report', 'report_daily_buyer', 'user_id', 'COMMERCIAL', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Daily statistics (internal id only)', UTC_TIMESTAMP(3)),
  (5131, 'fulfillment', 'slot_hold', 'buyer_id', 'COMMERCIAL', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Service records kept for warranty, claims and tax (2 years)', UTC_TIMESTAMP(3)),
  (5132, 'trade', 'submit_saga', 'user_id', 'COMMERCIAL', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Order records kept 7 years for tax and accounting', UTC_TIMESTAMP(3));
