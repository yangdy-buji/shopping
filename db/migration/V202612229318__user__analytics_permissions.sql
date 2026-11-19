-- 归属：user（admin_role）。平台 SPI 计划 K3（设计变更 platform-spi #420–#439）：流量分析报表 analytics:read 与短链管理 analytics:link（K1 定义）授给自营运营（id 2）。
-- 只追加不存在的权限点；已改成全部权限（"*"）的角色不动。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'analytics:read'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"analytics:read"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'analytics:link'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"analytics:link"') AND NOT JSON_CONTAINS(permissions, '"*"');
