-- 归属：user（admin_role）。平台 SPI 计划 G1（设计变更 platform-spi #700–#719）：新权限点 agent:asset（素材库查看与改授权范围、内容红线检查；
-- 改授权涉及版权，敏感）授给自营运营（id 2）。只追加不存在的权限点，已被改成全部权限（"*"）的角色不动。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'agent:asset'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"agent:asset"') AND NOT JSON_CONTAINS(permissions, '"*"');
