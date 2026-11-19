-- 归属：user（admin_role）。平台 SPI 计划 S4 人工供应商（设计变更 platform-spi #350–#369）：新权限点 supply:operate（人工采购单接单、录入运单号、
-- 拒单、查看收件信息）授给自营运营（id 2）。只追加不存在的权限点，已被改成全部权限（"*"）的角色不动。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'supply:operate'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"supply:operate"') AND NOT JSON_CONTAINS(permissions, '"*"');
