-- 归属：config（sys_config）。平台 SPI 计划 R6（设计变更 platform-spi #272）：管理后台「平台配置 → 扩展与接入」停用的 SPI 包清单。
-- 值为停用的包 code，逗号分隔、按 code 排序，空 = 全部按镜像里的包启用。只经后台「扩展与接入」修改（权限 spi:manage，关键包二次确认，
-- 审计动作 spi:package:disable / enable）；参数与功能开关页不列出这个键。各实例启动时与之后每 15 秒按它启停本实例加载的包，重启后保持。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('spi.packages.disabled', '', 'STRING', '停用的 SPI 包（逗号分隔的包 code）；只经后台「扩展与接入」启停，各实例 15 秒内对齐、重启后保持', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
