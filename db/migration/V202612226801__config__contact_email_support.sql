-- 联系邮箱改回 support@voyageseekllc.com（用户 2026-11-11 决定；撤回 V202612226705 / 设计变更 iteration-5 #641 的 founder@ 口径）。
-- 仲裁退出、隐私请求与 DMCA 通知的法定时限从该邮箱收到时起算，需专人值守的客服邮箱。
-- 只在仍为 V202612226705 写入的值时改回，不覆盖后台已改过的值。
UPDATE sys_config
SET config_value = 'support@voyageseekllc.com',
    version      = version + 1,
    updated_at   = UTC_TIMESTAMP(3)
WHERE config_key = 'site.legal.contact-email'
  AND config_value = 'founder@voyageseekllc.com';
