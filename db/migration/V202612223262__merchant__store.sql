-- 归属：merchant（迭代 5 切片 5A：服务券适用门店；设计“用户、商家与权限”门店，变更 iteration-5 #9）。
-- 一期自营：门店由运营在管理后台维护，核销员按权限 fulfillment:voucher:redeem 选择门店核销（staff_store 绑定随二期多商家）。
CREATE TABLE store (
  id          BIGINT        NOT NULL PRIMARY KEY,
  seller_id   BIGINT        NOT NULL,
  name        VARCHAR(128)  NOT NULL,
  address     VARCHAR(255)  NOT NULL COMMENT '门店营业地址（公开信息，不是个人信息）',
  city        VARCHAR(64)   NOT NULL,
  state       CHAR(2)       NOT NULL,
  zip         VARCHAR(10)   NOT NULL,
  timezone    VARCHAR(40)   NOT NULL DEFAULT 'America/Los_Angeles',
  status      VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / DISABLED',
  version     INT           NOT NULL DEFAULT 0,
  created_at  DATETIME(3)   NOT NULL,
  updated_at  DATETIME(3)   NOT NULL,
  KEY idx_seller (seller_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '门店（服务券核销地点）';

-- 自营默认门店（占位地址，运营在“门店管理”改为真实地址）
INSERT INTO store (id, seller_id, name, address, city, state, zip, timezone, status, version, created_at, updated_at)
VALUES (1, 1, 'Yuanyuan Service Center', '1 Main St', 'Oakland', 'CA', '94607', 'America/Los_Angeles', 'ACTIVE', 0,
        UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
