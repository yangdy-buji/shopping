-- 归属：search（内容管理子模块）。帮助中心版本化发布（管理后台 #15、买家端 #20，变更 iteration-5 #243–#245）。
-- 相对设计：版本行增加 title（标题随版本发布）；不存 current_version_id（生效版本读时判定：PUBLISHED 且 effective_at 已到的最新一版）；
-- 页面行增加 category、sort_order、version（条件更新）。已发布版本只追加、不修改。
CREATE TABLE cms_page (
  id          BIGINT       NOT NULL PRIMARY KEY,
  slug        VARCHAR(128) NOT NULL,
  type        VARCHAR(16)  NOT NULL COMMENT 'HELP；POLICY 保留（政策页仍为静态页面，见变更 #244）',
  title       VARCHAR(255) NOT NULL COMMENT '最近一次保存或发布的标题（后台列表用）；买家看版本行的标题',
  category    VARCHAR(64)  NOT NULL DEFAULT 'General' COMMENT '帮助中心分组（买家可见，英文）',
  sort_order  INT          NOT NULL DEFAULT 0,
  status      VARCHAR(16)  NOT NULL COMMENT 'DRAFT / PUBLISHED / ARCHIVED',
  version     INT          NOT NULL DEFAULT 0,
  created_by  BIGINT       NOT NULL,
  created_at  DATETIME(3)  NOT NULL,
  updated_at  DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_slug (slug),
  KEY idx_type_status (type, status, category, sort_order)
) COMMENT '内容页：帮助文章';

CREATE TABLE cms_page_version (
  id              BIGINT       NOT NULL PRIMARY KEY,
  page_id         BIGINT       NOT NULL,
  version_no      INT          NOT NULL,
  title           VARCHAR(255) NOT NULL,
  body            MEDIUMTEXT   NOT NULL COMMENT 'Markdown 子集，买家端按文本节点渲染，不解释 HTML',
  change_summary  VARCHAR(512) NULL,
  material_change TINYINT      NOT NULL DEFAULT 0 COMMENT '重大变更（POLICY 用，HELP 恒为 0）',
  effective_at    DATETIME(3)  NULL COMMENT '生效时间，发布时确定',
  status          VARCHAR(16)  NOT NULL COMMENT 'DRAFT / PUBLISHED',
  published_by    BIGINT       NULL,
  published_at    DATETIME(3)  NULL,
  created_by      BIGINT       NOT NULL,
  created_at      DATETIME(3)  NOT NULL,
  updated_at      DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_page_version (page_id, version_no),
  KEY idx_effective (page_id, status, effective_at)
) COMMENT '内容页版本：已发布版本只追加、不修改';

-- 预置帮助文章：不写具体期限与金额（以政策页与结算页为准），上线前由运营在后台修改或下线
INSERT INTO cms_page (id, slug, type, title, category, sort_order, status, version, created_by, created_at, updated_at) VALUES
  (470301, 'track-your-order', 'HELP', 'Track your order', 'Orders', 10, 'PUBLISHED', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (470302, 'cancel-or-change-an-order', 'HELP', 'Cancel or change an order', 'Orders', 20, 'PUBLISHED', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (470303, 'shipping-and-delivery', 'HELP', 'Shipping and delivery', 'Shipping', 10, 'PUBLISHED', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (470304, 'return-an-item', 'HELP', 'Return an item', 'Returns and refunds', 10, 'PUBLISHED', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (470305, 'refund-timing', 'HELP', 'When will I get my refund?', 'Returns and refunds', 20, 'PUBLISHED', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (470306, 'payment-methods', 'HELP', 'Payment methods', 'Payments', 10, 'PUBLISHED', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (470307, 'account-and-privacy', 'HELP', 'Your account and privacy', 'Account', 10, 'PUBLISHED', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO cms_page_version (id, page_id, version_no, title, body, change_summary, effective_at, status, published_by, published_at, created_by, created_at, updated_at) VALUES
  (47030101, 470301, 1, 'Track your order',
   'Open [your orders](/orders) and choose an order to see its status and tracking.\n\n## Order statuses\n\n- **Ordered**: we have your order and are preparing it.\n- **Shipped**: the carrier has your package. Tracking updates can take a little while to appear.\n- **Delivered**: the carrier reports the package as delivered.\n\n## Tracking says delivered but you do not have it\n\nCheck around your delivery location and with others at your address. If you still cannot find it, open the order and report it as not received, or [contact us](/contact).',
   'Initial version', UTC_TIMESTAMP(3), 'PUBLISHED', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (47030201, 470302, 1, 'Cancel or change an order',
   'Open the order from [your orders](/orders). The actions you can still take are shown on the order page.\n\n## Cancel\n\nIf **Cancel** is shown, you can cancel right away and we refund you to your original payment method. Once an order has shipped it can no longer be canceled, but you can [return it](/help/return-an-item).\n\n## Change the shipping address\n\nIf **Change address** is shown, you can update the address before the order leaves our warehouse. See our [Shipping Policy](/policies/shipping) for details.',
   'Initial version', UTC_TIMESTAMP(3), 'PUBLISHED', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (47030301, 470303, 1, 'Shipping and delivery',
   'Your estimated delivery date and shipping cost are shown at checkout before you pay.\n\nIf we can not ship by the date we promised, we email you with a new date and your options, including canceling for a full refund.\n\nRead the full [Shipping Policy](/policies/shipping) for where we ship and how long it takes.',
   'Initial version', UTC_TIMESTAMP(3), 'PUBLISHED', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (47030401, 470304, 1, 'Return an item',
   'Start a return from the order page in [your orders](/orders). We show you whether the item can be returned and how to send it back.\n\n1. Choose the item and tell us why you are returning it.\n2. Use the return label or instructions we give you.\n3. We refund you after the return is processed.\n\nRead the full [Return Policy](/policies/returns) for return windows and exceptions.',
   'Initial version', UTC_TIMESTAMP(3), 'PUBLISHED', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (47030501, 470305, 1, 'When will I get my refund?',
   'We send refunds to your original payment method. The status is shown on the order and return pages in [your orders](/orders).\n\nAfter we issue a refund, your bank or payment provider may take a few more business days to show it. If it has been a while, [contact us](/contact) and we will help you check.',
   'Initial version', UTC_TIMESTAMP(3), 'PUBLISHED', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (47030601, 470306, 1, 'Payment methods',
   'The payment methods available for your order are shown at checkout. We do not store your full card number: payments are handled by our payment providers.\n\nIf a payment fails, check your card details or try another payment method. Your bank can tell you why a charge was declined.',
   'Initial version', UTC_TIMESTAMP(3), 'PUBLISHED', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (47030701, 470307, 1, 'Your account and privacy',
   'Manage your addresses, email preferences and other settings in [your account](/account).\n\nTo access, correct or delete your personal information, or to opt out, go to [Your Privacy Choices](/privacy-choices). Read our [Privacy Policy](/policies/privacy) to learn how we use your information.',
   'Initial version', UTC_TIMESTAMP(3), 'PUBLISHED', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
