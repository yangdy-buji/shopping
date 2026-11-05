-- 归属：user（admin_role、data_inventory）。功能收尾 C（变更 iteration-5 #350–#373）：新权限授给预置角色；新表登记隐私清单。id 段 5200–5219。
-- 标签：定义与打标给自营运营（2）、合规（6）；规则库与巡检给自营运营、合规（发布人 ≠ 复核人由代码保证，要两个人才能发布）；客服设置给客服主管（7）。管理员（1）是 *。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'ext:definition'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (2, 6) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"ext:definition"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'ext:tag'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (2, 6) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"ext:tag"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'listing:rules'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (2, 6) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"listing:rules"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'listing:inspection'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (2, 6) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"listing:inspection"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'cs:settings'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 7 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"cs:settings"') AND NOT JSON_CONTAINS(permissions, '"*"');

-- 只有员工内部 id，不含买家个人信息
INSERT INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (5200, 'config', 'ext_definition', 'created_by', 'IDENTIFIER', 0, 'While in use', 'RETAIN', 0, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3)),
  (5201, 'product', 'entity_tag', 'created_by', 'IDENTIFIER', 0, 'While in use', 'RETAIN', 0, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3)),
  (5202, 'product', 'tag_rule', 'created_by', 'IDENTIFIER', 0, 'While in use', 'RETAIN', 0, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3)),
  (5203, 'trade', 'order_tag', 'created_by,revoked_by', 'IDENTIFIER', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Order records kept 7 years for tax and accounting', UTC_TIMESTAMP(3)),
  (5204, 'product', 'compliance_rule_set', 'created_by,submitted_by,reviewed_by', 'IDENTIFIER', 0, 'While in use', 'RETAIN', 0, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3)),
  (5205, 'product', 'compliance_inspection_case', 'handled_by', 'IDENTIFIER', 0, '2 years', 'RETAIN', 0, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3)),
  (5206, 'product', 'compliance_whitelist', 'created_by', 'IDENTIFIER', 0, 'While in use', 'RETAIN', 0, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3)),
  (5207, 'cs', 'cs_queue_member', 'staff_id,created_by', 'IDENTIFIER', 0, 'While employed', 'RETAIN', 0, 'RETAINED', 'Workforce records, not buyer data', UTC_TIMESTAMP(3));
