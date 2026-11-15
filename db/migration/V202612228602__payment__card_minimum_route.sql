-- 变更 iteration-5 #782：银行卡最低扣款 $0.50（Stripe 美元卡支付下限）。stripe 路由（id 1，卡 / Apple Pay / Google Pay）加 minAmount 0.50，
-- 应付 $0.01–$0.49 时收银台不展示卡、只给 PayPal（PayPal 路由 minAmount 0.01 不变）；其余条件保持不变。
UPDATE provider_route
   SET conditions = JSON_SET(conditions, '$.minAmount', '0.50'),
       updated_at = UTC_TIMESTAMP(3)
 WHERE id = 1 AND provider = 'stripe';
