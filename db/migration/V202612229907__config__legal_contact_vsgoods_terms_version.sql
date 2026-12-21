-- 归属：config。上线前法律预审（2026-12-21，jack 决定）：
-- ① 对外联系邮箱改为品牌域名 support@vsgoods.com（cloud-mail 共享信箱，不转给创始人个人邮箱）。仲裁退出、隐私请求、DMCA 通知的法定时限从该邮箱收到时起算。
--    只在仍为 V202612226801 写入的值时改，不覆盖后台已改过的值。
-- ② 条款版本与同批政策页新版（V202612229906，生效日 2026-12-20）对齐：迁移发布不经 TermsVersionListener，这里直接写；只前进不后退。
UPDATE sys_config
SET config_value = 'support@vsgoods.com',
    version      = version + 1,
    updated_at   = UTC_TIMESTAMP(3)
WHERE config_key = 'site.legal.contact-email'
  AND config_value = 'support@voyageseekllc.com';

UPDATE sys_config
SET config_value = '2026-12-20',
    version      = version + 1,
    updated_at   = UTC_TIMESTAMP(3)
WHERE config_key = 'site.legal.terms-version'
  AND config_value < '2026-12-20';
