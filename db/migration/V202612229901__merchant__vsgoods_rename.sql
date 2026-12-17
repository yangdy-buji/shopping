-- 归属：merchant。美国站品牌改名 VS Mall → VS Goods（用户 2026-12-17 选定，随美国站 To C 域名改为 vsgoods.com）。
-- 买家可见的自营卖家、店铺（详情页 Sold by、购物车与结算店铺分组）与默认门店名称；只改仍为 VS Mall 初始名称的行，不覆盖后台已改过的值。
UPDATE seller
SET name       = 'VS Goods',
    version    = version + 1,
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 1
  AND name = 'VS Mall';

UPDATE shop
SET name       = 'VS Goods',
    version    = version + 1,
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 1
  AND name = 'VS Mall';

UPDATE store
SET name       = 'VS Goods Service Center',
    version    = version + 1,
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 1
  AND name = 'VS Mall Service Center';
