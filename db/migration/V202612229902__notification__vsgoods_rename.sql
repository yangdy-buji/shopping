-- 归属：notification。美国站品牌改名 VS Mall → VS Goods（用户 2026-12-17 选定，随美国站 To C 域名改为 vsgoods.com）：
-- 英文邮件模板主题与正文里的站名（含 BREAK_GLASS_*、AGENT_DAILY_DIGEST）。只替换仍含旧名的英文行；中文模板（中国站）不动，后台改过的不受影响。
UPDATE notification_template
SET subject    = REPLACE(subject, 'VS Mall', 'VS Goods'),
    body       = REPLACE(body, 'VS Mall', 'VS Goods'),
    updated_at = UTC_TIMESTAMP(3)
WHERE locale = 'en-US'
  AND (subject LIKE '%VS Mall%' OR body LIKE '%VS Mall%');
