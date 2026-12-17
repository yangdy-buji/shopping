-- 归属：search（内容管理子模块）。美国站品牌改名 VS Mall → VS Goods（用户 2026-12-17 选定，随美国站 To C 域名改为 vsgoods.com）：
-- 种子政策页版本（Privacy Policy 58010301、Terms of Use 58010501）正文里的站名，与静态回退页同步改（policy-cms.test.tsx 按此替换后逐字比对）。
-- 只改仍含旧名的种子版本；运营在后台发布的新版本不受影响。生效日不变（只是站名，不是条款变更）。
UPDATE cms_page_version
SET body       = REPLACE(body, 'VS Mall', 'VS Goods'),
    updated_at = UTC_TIMESTAMP(3)
WHERE id IN (58010301, 58010501)
  AND body LIKE '%VS Mall%';
