-- 归属：user（个人数据清单 data_inventory）。中国站 C3-4c（变更 cn-#39）：登记发票申请的抬头与接收方式。
-- 发票属会计凭证，抬头随发票记录保留（会计档案 30 年，按《会计档案管理办法》），删除请求时保留不删；开票记录只存行快照，不含个人信息。
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (6003, 'invoice', 'invoice_request', 'title_name,tax_no,address,phone,bank_name,bank_account,mobile,email', 'TAX', 1, '30 years', 'RETAIN', 1, 'RETAINED', 'Invoice titles are part of the tax and accounting records (accounting archives retained 30 years in China)', UTC_TIMESTAMP(3));
