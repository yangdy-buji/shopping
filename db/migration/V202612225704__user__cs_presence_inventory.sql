-- 归属：user（data_inventory）。小功能收尾 F2（变更 iteration-5 #491）：新表登记隐私清单。
INSERT INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (5700, 'cs', 'cs_agent_presence', 'staff_id,status,last_heartbeat_at', 'IDENTIFIER', 0, 'While employed', 'RETAIN', 0, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3));
