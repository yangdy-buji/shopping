-- 迭代 5 切片 5E（变更 iteration-5 #101）：渠道路由表 provider_route（设计 08-支付“核心模型”“注册与路由”）。
-- ChannelRouter 按支付方式、币种、金额区间与灰度比例选 provider，收银台展示的支付方式也来自路由结果（只展示已配置密钥的渠道）。
-- conditions JSON：methods（CARD / APPLE_PAY / GOOGLE_PAY / PAYPAL）、currencies、minAmount / maxAmount（字符串，含边界，可省略）、
-- rolloutPercent（0–100，按付款方 id 稳定分桶，省略为 100）。同一支付方式多条规则按 priority 升序取第一条命中且渠道就绪的。
-- 密钥不入库。
CREATE TABLE provider_route (
  id          BIGINT       NOT NULL PRIMARY KEY,
  provider    VARCHAR(32)  NOT NULL COMMENT 'stripe / paypal',
  conditions  JSON         NOT NULL COMMENT '支付方式、币种、金额区间、灰度比例',
  priority    INT          NOT NULL COMMENT '小者优先',
  enabled     TINYINT      NOT NULL DEFAULT 1,
  updated_by  BIGINT       NULL,
  created_at  DATETIME(3)  NOT NULL,
  updated_at  DATETIME(3)  NOT NULL,
  KEY idx_enabled_priority (enabled, priority)
) COMMENT '渠道路由；密钥不入库';

INSERT INTO provider_route (id, provider, conditions, priority, enabled, updated_by, created_at, updated_at) VALUES
(1, 'stripe', JSON_OBJECT('methods', JSON_ARRAY('CARD', 'APPLE_PAY', 'GOOGLE_PAY'), 'currencies', JSON_ARRAY('USD')), 10, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
-- PayPal 订单金额上限按 PayPal 美国账户单笔上限保守取 10000（超出不展示 PayPal 按钮）
(2, 'paypal', JSON_OBJECT('methods', JSON_ARRAY('PAYPAL'), 'currencies', JSON_ARRAY('USD'), 'minAmount', '0.01', 'maxAmount', '10000.00'), 10, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
