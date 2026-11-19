-- 归属：user（admin_role）。平台 SPI 计划 S8 供应链管理后台（设计变更 platform-spi #390）：新权限点 supply:read（供应链只读页）、
-- supply:manage（供应商、连接、货源与选品审核、绑定、承运商映射的维护）。自营运营（id 2）两项都给，财务（id 5）只给 supply:read；
-- 客服等其他角色不给。只追加不存在的权限点，已被改成全部权限（"*"）的角色不动。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'supply:read'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (2, 5) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"supply:read"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'supply:manage'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"supply:manage"') AND NOT JSON_CONTAINS(permissions, '"*"');
