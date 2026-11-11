-- 归属：search（内容管理子模块）。品牌改名 Yuanyuan → VS Mall（VS Mall 改版，设计变更 iteration-5 #640）：
-- 种子政策页版本（Privacy Policy 58010301、Terms of Use 58010501）正文里的站名，与静态回退页同步改（policy-cms.test.tsx 按此替换后逐字比对）。
-- 只改仍含旧名的种子版本；运营在后台发布的新版本不受影响。生效日不变（只是站名，不是条款变更）。
UPDATE cms_page_version
SET body       = REPLACE(body, 'Yuanyuan', 'VS Mall'),
    updated_at = UTC_TIMESTAMP(3)
WHERE id IN (58010301, 58010501)
  AND body LIKE '%Yuanyuan%';
