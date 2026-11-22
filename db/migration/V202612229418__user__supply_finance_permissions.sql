-- 归属：user（admin_role）。平台 SPI 计划 S9（设计变更 platform-spi #912）：新权限点 supply:finance（供应商资金对账页、解决差异），给财务（id 5）。
-- 索赔提交沿用 supply:operate（自营运营 id 2 已有）。只追加不存在的权限点，已被改成全部权限（"*"）的角色不动。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'supply:finance'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"supply:finance"') AND NOT JSON_CONTAINS(permissions, '"*"');
