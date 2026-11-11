-- 归属：merchant。品牌改名 Yuanyuan → VS Mall（VS Mall 改版，设计变更 iteration-5 #640）。
-- 买家可见的自营卖家、店铺（详情页 Sold by、购物车与结算店铺分组）与默认门店名称；只改仍为初始名称的行，不覆盖后台已改过的值。
UPDATE seller
SET name       = 'VS Mall',
    version    = version + 1,
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 1
  AND name = 'Yuanyuan Store';

UPDATE shop
SET name       = 'VS Mall',
    version    = version + 1,
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 1
  AND name = 'Yuanyuan Store';

UPDATE store
SET name       = 'VS Mall Service Center',
    version    = version + 1,
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 1
  AND name = 'Yuanyuan Service Center';
