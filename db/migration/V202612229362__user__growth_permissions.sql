-- 归属：user（admin_role）。平台 SPI 计划 G2（设计变更 platform-spi #710–#729）：新权限点 growth:read（社媒帖子、账号、活动查看）、
-- growth:edit（建帖、编辑、出图、提交审核、活动）、growth:review（审核通过 / 驳回、排期、归档；动作网关 N2 合并后改为收件箱审批）、
-- growth:account（社媒账号与授权，敏感）授给自营运营（id 2）。只追加不存在的权限点，已被改成全部权限（"*"）的角色不动。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'growth:read'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"growth:read"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'growth:edit'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"growth:edit"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'growth:review'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"growth:review"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'growth:account'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"growth:account"') AND NOT JSON_CONTAINS(permissions, '"*"');
