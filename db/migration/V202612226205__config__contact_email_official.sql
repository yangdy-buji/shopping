-- 联系邮箱改为官网口径 founder@voyageseekllc.com（VS Mall 改版，用户 2026-11-10 要求“链接与邮箱参考官网”；设计变更 iteration-5 #641）。
-- 只在仍为原默认值 support@voyageseekllc.com 时改，不覆盖后台已改过的值。法律页面、联系页、隐私请求、仲裁退出与 DMCA 通知都用这个邮箱，
-- 法定时限从收到时起算：如需保留 support@，在后台“系统配置”改回即可。
UPDATE sys_config
SET config_value = 'founder@voyageseekllc.com',
    version      = version + 1,
    updated_at   = UTC_TIMESTAMP(3)
WHERE config_key = 'site.legal.contact-email'
  AND config_value = 'support@voyageseekllc.com';
