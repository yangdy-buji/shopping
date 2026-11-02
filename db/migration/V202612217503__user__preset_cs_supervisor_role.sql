-- 预置角色“客服主管”（用户确认 2026-11-02，iteration-4 #126）：参考亚马逊客服主管职责，在客服（id 4）当前权限基础上追加
--   cs:compensation:approve（赔付审批）与 aftersale:force_refund（强制退款发起与双人复核，#123）。
-- 双人复核要求发起人与复核人不同：主管之间、主管与管理员之间均可互相复核。
-- 已存在同名角色（运营在后台建过）时不覆盖。
INSERT INTO admin_role (id, name, permissions, preset, created_at, updated_at)
SELECT 7, '客服主管',
       JSON_ARRAY_APPEND(JSON_ARRAY_APPEND(r.permissions, '$', 'cs:compensation:approve'), '$', 'aftersale:force_refund'),
       1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM admin_role r
 WHERE r.id = 4
   AND NOT EXISTS (SELECT 1 FROM admin_role x WHERE x.id = 7 OR x.name = '客服主管');
