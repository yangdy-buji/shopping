-- 归属：fulfillment。美国站品牌改名 VS Mall → VS Goods（用户 2026-12-17 选定，随美国站 To C 域名改为 vsgoods.com）：
-- 面单寄件人公司名（买家在包裹上看到）。只改仍为 VS Mall 初始名称的行。
UPDATE ship_from_address
SET company    = 'VS Goods Oakland Fulfillment Center',
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 1
  AND company = 'VS Mall Oakland Fulfillment Center';
