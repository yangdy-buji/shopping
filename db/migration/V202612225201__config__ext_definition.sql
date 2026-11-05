-- 归属：config。功能收尾 C（变更 iteration-5 #350）：专题“模型扩展与打标”§4 定义注册表。
-- pending_capabilities / pending_by 是能力变更的双人复核（设计“capabilities 变更走双人复核”）。
CREATE TABLE ext_definition (
  code                  VARCHAR(96)   NOT NULL PRIMARY KEY COMMENT '如 plat.no_search；小写、点分',
  owner_type            VARCHAR(16)   NOT NULL COMMENT 'PLATFORM / SELLER（二期）',
  owner_id              BIGINT        NOT NULL DEFAULT 0 COMMENT 'SELLER 时为 seller_id，平台为 0',
  kind                  VARCHAR(16)   NOT NULL COMMENT 'TAG / ATTRIBUTE',
  value_type            VARCHAR(16)   NOT NULL COMMENT 'BOOL / ENUM / STRING / NUMBER / JSON',
  enum_values           JSON          NULL     COMMENT 'ENUM 的可选值与展示名 [{value, label}]',
  targets               JSON          NOT NULL COMMENT '适用实体',
  writable_by           JSON          NOT NULL COMMENT 'OPS / SELLER / SYSTEM / BUYER',
  buyer_visible         TINYINT       NOT NULL DEFAULT 0,
  seller_visible        TINYINT       NOT NULL DEFAULT 1,
  propagate             JSON          NULL     COMMENT '传递链',
  capabilities          JSON          NULL     COMMENT '对能力的影响，如 {"SEARCHABLE":false}',
  required_on_purchase  TINYINT       NOT NULL DEFAULT 0,
  max_length            INT           NULL,
  status                VARCHAR(16)   NOT NULL COMMENT 'DRAFT / ACTIVE / DEPRECATED / RETIRED',
  version               INT           NOT NULL DEFAULT 1,
  pending_capabilities  JSON          NULL     COMMENT '待复核的能力变更',
  pending_by            BIGINT        NULL     COMMENT '能力变更提交人',
  effective_from        DATETIME(3)   NOT NULL,
  effective_to          DATETIME(3)   NULL,
  created_by            BIGINT        NOT NULL,
  created_at            DATETIME(3)   NOT NULL,
  updated_at            DATETIME(3)   NOT NULL,
  KEY idx_owner (owner_type, owner_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '扩展定义注册表：先定义后使用';

CREATE TABLE ext_capability_bit (
  bit_no      TINYINT      NOT NULL PRIMARY KEY COMMENT '0 起，一经分配不复用',
  capability  VARCHAR(32)  NOT NULL,
  description VARCHAR(255) NOT NULL,
  created_at  DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_capability (capability)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '能力位分配（与 common.ext.Capability 一致）';

INSERT INTO ext_capability_bit (bit_no, capability, description, created_at) VALUES
  (0, 'SEARCHABLE', 'NOT_SEARCHABLE 不可搜索', UTC_TIMESTAMP(3)),
  (1, 'CARTABLE', 'NOT_CARTABLE 不可加购', UTC_TIMESTAMP(3)),
  (2, 'BUYABLE', 'NOT_BUYABLE 不可售', UTC_TIMESTAMP(3)),
  (3, 'SHOW_PRICE', 'HIDE_PRICE 隐藏价格', UTC_TIMESTAMP(3));

-- 预置定义：能力四标（#338 的勾选改写这些标）；设计示例；代码里已在用的结算参数（登记，SET_FIELD 仍按白名单放行）。created_by = 0 系统。
INSERT INTO ext_definition (code, owner_type, owner_id, kind, value_type, enum_values, targets, writable_by, buyer_visible, seller_visible, propagate, capabilities, required_on_purchase, max_length, status, version, effective_from, created_by, created_at, updated_at) VALUES
  ('plat.no_search', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT','OFFER'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, NULL, JSON_OBJECT('SEARCHABLE', false), 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.no_cart', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT','OFFER'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, NULL, JSON_OBJECT('CARTABLE', false), 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.not_sellable', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT','OFFER'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, NULL, JSON_OBJECT('BUYABLE', false), 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.hide_price', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT','OFFER'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, NULL, JSON_OBJECT('SHOW_PRICE', false), 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.oversize', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT','OFFER','ORDER_ITEM'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, JSON_ARRAY('OFFER','ORDER_ITEM','FULFILLMENT','AFTERSALE'), NULL, 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.lithium_battery', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT','OFFER','ORDER_ITEM'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, JSON_ARRAY('OFFER','ORDER_ITEM','FULFILLMENT'), NULL, 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.final_sale', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT','OFFER','ORDER_ITEM'), JSON_ARRAY('OPS','SYSTEM'), 1, 1, JSON_ARRAY('OFFER','ORDER_ITEM','AFTERSALE'), NULL, 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.packing_slip', 'PLATFORM', 0, 'ATTRIBUTE', 'ENUM', JSON_ARRAY(JSON_OBJECT('value','STANDARD','label','Standard packing slip'), JSON_OBJECT('value','GIFT','label','Gift packing slip (no prices)')), JSON_ARRAY('OFFER','CART_ITEM','ORDER_ITEM'), JSON_ARRAY('OPS','BUYER'), 1, 1, JSON_ARRAY('OFFER','CART_ITEM','ORDER_ITEM','FULFILLMENT','AFTERSALE'), NULL, 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.gift_order', 'PLATFORM', 0, 'ATTRIBUTE', 'STRING', NULL, JSON_ARRAY('CART','PARENT_ORDER'), JSON_ARRAY('BUYER'), 1, 1, JSON_ARRAY('CART','PARENT_ORDER','FULFILLMENT'), NULL, 0, 8, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.gift_message', 'PLATFORM', 0, 'ATTRIBUTE', 'STRING', NULL, JSON_ARRAY('CART','PARENT_ORDER'), JSON_ARRAY('BUYER'), 1, 1, JSON_ARRAY('CART','PARENT_ORDER','FULFILLMENT'), NULL, 0, 240, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.delivery_note', 'PLATFORM', 0, 'ATTRIBUTE', 'STRING', NULL, JSON_ARRAY('CART','ORDER'), JSON_ARRAY('BUYER'), 1, 1, JSON_ARRAY('CART','ORDER','FULFILLMENT'), NULL, 0, 240, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.risk_review', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PARENT_ORDER','ORDER'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, NULL, NULL, 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.expedited', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('ORDER'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, JSON_ARRAY('FULFILLMENT'), NULL, 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('plat.cs_attention', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('ORDER','ORDER_ITEM'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, NULL, NULL, 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
