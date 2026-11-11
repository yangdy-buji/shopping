-- 归属：fulfillment。品牌改名 Yuanyuan → VS Mall（VS Mall 改版，设计变更 iteration-5 #640）：
-- 面单寄件人公司名（买家在包裹上看到）。只改仍为初始名称的行。
UPDATE ship_from_address
SET company    = 'VS Mall Oakland Fulfillment Center',
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 1
  AND company = 'Yuanyuan Oakland Fulfillment Center';
