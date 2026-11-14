-- 归属：user（admin_role）。按预置角色走查后的权限调整（变更 iteration-5 #771–#773，docs/uat/role-walk-2026-11-14.md D1、D2、D5）。只追加不存在的权限点，
-- 已被改成全部权限（"*"）的角色不动；新预置角色按 id 或同名已存在时不覆盖。
-- 1. 自营运营（id 2）：订单查看与运营操作（订单查询、内部备注、导出、限购核对，主流电商的运营可管理订单）、物流与发货设置（运费模板）。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'trade:order:read'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"trade:order:read"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'trade:order:operate'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"trade:order:operate"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:setting'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"fulfillment:setting"') AND NOT JSON_CONTAINS(permissions, '"*"');

-- 2. 工作台经营指标改为单独权限 report:dashboard（此前持有订单查看或资金查看即可看），授给自营运营（2）与财务（5）；客服、客服主管、仓库不看。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'report:dashboard'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (2, 5) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"report:dashboard"') AND NOT JSON_CONTAINS(permissions, '"*"');

-- 3. 新预置角色（避开已用 id 1–8、29）：
--    技师（id 30）：技师工单（只看派给自己的工单，手机网页）；
--    风控（id 31）：风控名单与阈值、买家查询与封禁、订单与支付查看（核查可疑订单），不含退款与拒付处置（归财务）。
--    员工账号、角色与权限、发品 API Key 仍只给管理员（主流做法：账号与授权只由店主 / 管理员管理）。
INSERT INTO admin_role (id, name, permissions, preset, created_at, updated_at)
SELECT 30, '技师', JSON_ARRAY('fulfillment:service:technician'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM DUAL
 WHERE NOT EXISTS (SELECT 1 FROM admin_role x WHERE x.id = 30 OR x.name = '技师');
INSERT INTO admin_role (id, name, permissions, preset, created_at, updated_at)
SELECT 31, '风控', JSON_ARRAY('risk:manage', 'user:read', 'user:ban', 'trade:order:read', 'payment:read'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM DUAL
 WHERE NOT EXISTS (SELECT 1 FROM admin_role x WHERE x.id = 31 OR x.name = '风控');
