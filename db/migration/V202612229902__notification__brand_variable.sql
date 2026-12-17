-- 归属：notification。品牌按业务身份配置（用户 2026-12-17）：英文邮件模板里写死的站名换成全局变量 {{brand}}（渲染时取站点身份的
-- settings.brand.name，美国站 VS Goods），各站点用同一份模板。含 BREAK_GLASS_*、AGENT_DAILY_DIGEST 等；只替换仍含旧名的行，后台改过的不受影响。
UPDATE notification_template
SET subject    = REPLACE(subject, 'VS Mall', '{{brand}}'),
    body       = REPLACE(body, 'VS Mall', '{{brand}}'),
    updated_at = UTC_TIMESTAMP(3)
WHERE subject LIKE '%VS Mall%'
   OR body LIKE '%VS Mall%';
