-- 归属：merchant（用户、商家与权限：卖家主体与店铺）。一期只有自营一条数据（seller_id = 1，shop_id = 1）。
CREATE TABLE seller (
  id                 BIGINT        NOT NULL PRIMARY KEY COMMENT '即 seller_id，自营为 1',
  name               VARCHAR(128)  NOT NULL,
  type               VARCHAR(16)   NOT NULL COMMENT 'SELF_OPERATED / THIRD_PARTY',
  legal_name         VARCHAR(255)  NULL,
  contact_email      VARCHAR(254)  NULL,
  status             VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / SUSPENDED / CLOSED',
  settlement_account JSON          NULL COMMENT '二期：仅存展示用摘要',
  version            INT           NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '卖家主体';

CREATE TABLE shop (
  id               BIGINT        NOT NULL PRIMARY KEY COMMENT '即 shop_id',
  seller_id        BIGINT        NOT NULL,
  name             VARCHAR(128)  NOT NULL,
  logo_url         VARCHAR(512)  NULL,
  status           VARCHAR(16)   NOT NULL COMMENT 'OPEN / CLOSED',
  return_address   JSON          NOT NULL COMMENT 'ReturnAddress，售后同意时写快照',
  aftersale_config JSON          NOT NULL COMMENT '处理时限、自动同意规则等',
  version          INT           NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  KEY idx_seller (seller_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '店铺';

INSERT INTO seller (id, name, type, status, created_at, updated_at)
VALUES (1, 'Yuanyuan Store', 'SELF_OPERATED', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- 退货地址为占位，运营在管理后台“店铺设置”中改为真实仓库地址后才能开放售后
INSERT INTO shop (id, seller_id, name, status, return_address, aftersale_config, created_at, updated_at)
VALUES (1, 1, 'Yuanyuan Store', 'OPEN',
        JSON_OBJECT('contactName', 'Returns Dept', 'phone', '+14155550100', 'line1', 'TBD', 'line2', NULL,
                    'city', 'TBD', 'region', 'CA', 'postalCode', '00000', 'country', 'US'),
        JSON_OBJECT('handleTimeout', 'PT48H', 'returnShipTimeout', 'P30D', 'inspectTimeout', 'P3D',
                    'autoApproveRefundOnlyBeforeShip', TRUE),
        UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
