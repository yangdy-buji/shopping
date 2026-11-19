-- 归属：search。平台 SPI 计划 K4（设计变更 platform-spi #440–#459）：Google Merchant Center 商品 feed 条目。
-- 按 offer 一条，由 search.merchant-feed 监听器增量维护、search.merchant-feed-reconcile 每日补漏；
-- 文件由 search.merchant-feed-generate 逐条回查商品、价格、库存后生成（写对象存储 feeds/google-merchant.xml）。
CREATE TABLE merchant_feed_item (
  offer_id              BIGINT       NOT NULL PRIMARY KEY,
  product_id            BIGINT       NOT NULL,
  availability          VARCHAR(16)  NULL COMMENT 'in_stock / out_of_stock；被排除时为空',
  excluded_reason       VARCHAR(32)  NULL COMMENT '不进 feed 的原因（服务券、凭证、年龄限制、隐藏价格等），供后台排查',
  content_hash          CHAR(64)     NULL COMMENT '上次计算的条目内容摘要（SHA-256），变化时更新 updated_at',
  unavailable_since     DATETIME(3)  NULL COMMENT '下架或产品停售的起点；超过 30 天从 feed 移除',
  created_at            DATETIME(3)  NOT NULL,
  updated_at            DATETIME(3)  NOT NULL,
  KEY idx_product (product_id),
  KEY idx_unavailable (unavailable_since)
) COMMENT='Google Merchant Center 商品 feed 条目（按 offer，事件增量维护）';
