-- 迭代 6 切片 6A：主商品 offer 与服务 offer 的绑定（专题“增值服务”建模）。依赖（旧机回收须搭配上门类服务）用 requires_on_site 表达。
CREATE TABLE offer_service (
  id               BIGINT       NOT NULL PRIMARY KEY,
  offer_id         BIGINT       NOT NULL COMMENT '主商品 offer',
  service_offer_id BIGINT       NOT NULL COMMENT '服务 offer（fulfillment_type = SERVICE_APPOINTMENT）',
  binding          VARCHAR(16)  NOT NULL COMMENT 'INCLUDED / OPTIONAL',
  exclusive_group  VARCHAR(32)  NULL     COMMENT '互斥组',
  requires_on_site TINYINT      NOT NULL DEFAULT 0 COMMENT '须搭配上门类服务',
  sort_order       INT          NOT NULL DEFAULT 0,
  created_at       DATETIME(3)  NOT NULL,
  updated_at       DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_offer_service (offer_id, service_offer_id),
  KEY idx_service_offer (service_offer_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商品搭配服务';
