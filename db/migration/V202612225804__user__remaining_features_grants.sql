-- 归属：user（admin_role、data_inventory）。切片 G（变更 iteration-5 #530、#551）：发送日志查询权限给合规（6）、客服主管（7）、运维（8）；新表登记隐私清单。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'notification:log'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (6, 7, 8) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"notification:log"') AND NOT JSON_CONTAINS(permissions, '"*"');

INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (5801, 'notification', 'notification_broadcast', 'slug,cursor_id', 'COMMUNICATION', 0, 'kept as evidence of the notice', 'RETAIN', 0, 'RETAINED', 'Campaign progress only: the cursor is a buyer id used for paging; per-recipient results are in the send log', UTC_TIMESTAMP(3)),
  (5802, 'cs', 'cs_guest_reply', 'case_no,request_id,operator_id', 'COMMUNICATION', 0, 'with the case', 'RETAIN', 0, 'RETAINED', 'Idempotency keys only: no reply text and no contact details', UTC_TIMESTAMP(3));
