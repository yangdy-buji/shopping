-- 归属：user（admin_role）。平台 SPI 计划 X1（设计变更 platform-spi #613）：新权限点 selection:read（看热度来源、采集记录与信号）与
-- selection:manage（来源配置、人工导入；X3 起含决策）授给自营运营（id 2）。只追加不存在的权限点，已被改成全部权限（"*"）的角色不动。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'selection:read'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"selection:read"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'selection:manage'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"selection:manage"') AND NOT JSON_CONTAINS(permissions, '"*"');
