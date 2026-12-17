-- 归属：merchant。美国站默认门店名改为 VS Goods（用户 2026-12-17 定品牌；品牌按业务身份配置后，自营卖家与店铺的展示名取站点身份的
-- settings.brand.name，库里 seller / shop 名不再改）。门店 1 是美国站种子数据（奥克兰服务点），只改仍为初始名称的行，不覆盖后台已改过的值。
UPDATE store
SET name       = 'VS Goods Service Center',
    version    = version + 1,
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 1
  AND name = 'VS Mall Service Center';
