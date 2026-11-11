-- 归属：notification。品牌改名 Yuanyuan → VS Mall（VS Mall 改版，设计变更 iteration-5 #640）：
-- 邮件模板主题与正文里的站名（AUTH_OTP、AUTH_NEW_DEVICE、AUTH_SOCIAL_BOUND、AUTH_SOCIAL_UNBOUND 等）。只替换仍含旧名的行，后台改过的不受影响。
UPDATE notification_template
SET subject    = REPLACE(subject, 'Yuanyuan', 'VS Mall'),
    body       = REPLACE(body, 'Yuanyuan', 'VS Mall'),
    updated_at = UTC_TIMESTAMP(3)
WHERE subject LIKE '%Yuanyuan%'
   OR body LIKE '%Yuanyuan%';
