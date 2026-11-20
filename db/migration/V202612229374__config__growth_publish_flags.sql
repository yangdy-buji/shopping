-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 G3（设计变更 platform-spi #740 起）：社媒发布的开关（默认关闭）与参数。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('growth.publish', 0, NULL, '社媒自动发布总开关：关闭时发布任务整轮跳过（排期照写，打开后补发）；另需 growth.enabled', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('growth.publish.pinterest', 0, NULL, 'Pinterest 自动发布（按平台逐个放开；关闭时该平台的任务顺延不发）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('growth.publish.instagram', 0, NULL, 'Instagram 自动发布（按平台逐个放开）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('growth.publish.facebook', 0, NULL, 'Facebook 主页自动发布（按平台逐个放开）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('growth.publish.tiktok', 0, NULL, 'TikTok 自动发布（按平台逐个放开）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('growth.publish.x', 0, NULL, 'X 自动发布（一期延后，保持关闭）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('growth.publish.max-attempts', '6', 'INT', '发布可重试错误的最多尝试次数（退避 1 分钟 × 2^次数，上限 1 小时）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('growth.publish.prewarm-minutes', '15', 'INT', '到期前多少分钟预热帖子引用的商品页（0 = 不预热）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
