-- 归属：user（admin_role）。平台 SPI 计划 R6（设计变更 platform-spi #275）：后台「平台配置 → 扩展与接入」的专用权限码，按 5-#771–#775 的做法
-- 只追加不存在的权限点，已被改成全部权限（"*"）的角色不动。
-- spi:read（查看包状态、调用统计、业务身份树与合并后的配置）与 spi:manage（启停包）授给运维（id 8）：包出问题时值班止血属于运维，
-- 与“后台关功能开关”同一类操作。biz-identity:manage（新增、停用业务身份）不授给任何预置角色，只有管理员（"*"）：身份决定
-- 选实现、选配置与算账归属，属于业务结构决策（主流做法：店铺结构类设置只由店主 / 管理员改）。
-- 业务身份只读列表 /api/admin/v1/system/biz-identities 原用 system:config（platform-spi #8），改为 spi:read：运维同时持有两者，不受影响。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'spi:read'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 8 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"spi:read"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'spi:manage'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 8 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"spi:manage"') AND NOT JSON_CONTAINS(permissions, '"*"');
