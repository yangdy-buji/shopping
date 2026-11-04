-- 归属：user（admin_role、data_inventory）。迭代 5 切片 5D 投诉与举报（设计“客服”§7 权限；隐私与合规“个人数据清单”）。
-- 1. 投诉与举报 cs:complaint（已登记权限点，此前未授给预置角色）授给客服（id 4）与客服主管（id 7）。只追加不存在的权限点。
-- 2. 新增敏感权限点 cs:ip_notice（侵权通知的完整性判定、下架、反通知、恢复或维持，设计 §7 LEGAL）；预置角色“法务”（id 29，切片 5D 段，
--    避开并行切片可能使用的小号 id）：客服工单查看 cs:case + 投诉与举报 cs:complaint + 侵权通知 cs:ip_notice。已存在同 id 或同名角色时不覆盖。
-- 3. data_inventory 登记 complaint、report_notice（id 段 2901–2909）。投诉内容随工单 2 年后匿名化；侵权通知工单自动法律保留（设计 §6），
--    删除请求跳过并在回执中说明。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'cs:complaint'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (4, 7) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"cs:complaint"') AND NOT JSON_CONTAINS(permissions, '"*"');

INSERT INTO admin_role (id, name, permissions, preset, created_at, updated_at)
SELECT 29, '法务', JSON_ARRAY('cs:case', 'cs:complaint', 'cs:ip_notice'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM DUAL
 WHERE NOT EXISTS (SELECT 1 FROM admin_role x WHERE x.id = 29 OR x.name = '法务');

INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (2901, 'cs', 'complaint', 'description,evidence,ruling_reason', 'COMMUNICATION', 0, '2 years after closure', 'ANONYMIZE', 1, 'cs', NULL, UTC_TIMESTAMP(3)),
  (2902, 'cs', 'report_notice', 'description,work_description,infringing_urls,signature,counter_notice,counter_contact_cipher', 'COMMUNICATION', 1, '2 years after closure; IP notices under legal hold', 'ANONYMIZE', 1, 'cs', NULL, UTC_TIMESTAMP(3));
