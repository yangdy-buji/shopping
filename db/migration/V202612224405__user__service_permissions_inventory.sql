-- 归属：user（admin_role、data_inventory）。迭代 6 切片 6A：
-- 1. 服务商管理与工单派单授予预置“自营运营”角色（id 2）；技师端不进任何预置角色，由管理员按人授予（变更 iteration-5 #135）。
-- 2. data_inventory 登记上门服务涉及个人信息的表（设计“隐私”：服务地址加密存储，完工照片属个人信息）。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:service:provider'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"fulfillment:service:provider"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:service:dispatch'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"fulfillment:service:dispatch"') AND NOT JSON_CONTAINS(permissions, '"*"');
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (3901, 'fulfillment', 'service_work_order', 'address_snapshot', 'ADDRESS', 1, '2 years', 'RETAIN', 1, 'RETAINED', 'Service records kept for warranty, claims and tax (2 years)', UTC_TIMESTAMP(3)),
  (3902, 'fulfillment', 'work_order_proof', 'file_key,content,geo_lat,geo_lng', 'CONTENT', 1, '2 years', 'RETAIN', 1, 'RETAINED', 'Completion proof kept for warranty and damage claims (2 years)', UTC_TIMESTAMP(3)),
  (3903, 'fulfillment', 'service_technician', 'name,phone_cipher', 'CONTACT', 1, 'While engaged', 'RETAIN', 1, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3));
