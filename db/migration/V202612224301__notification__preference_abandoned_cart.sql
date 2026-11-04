-- 归属：notification（迭代 6 切片 6B，通知与统计 §2.1、§4，变更 iteration-5 #150–#161）。
-- 1) notification_preference：事务类与运营类偏好的唯一存储；MARKETING 同意型行是用户模块 consent_state 的只读副本。
--    主键用（类型, id, 分类, 渠道）（同 suppression_list、consent_state），不另设 id：本表没有其他表引用它。
-- 2) 邀评退出并入统一偏好：review_invite_optout 的现有记录一次性迁入（分类 REVIEW_INVITE）。旧表不删（只做前向兼容变更），不再写入。
--    这是一次性的数据迁移，只读旧表，运行时代码不跨模块访问。
-- 3) 模板：ABANDONED_CART（MARKETING）、MARKETING_EMAIL_FOOTER（所有营销邮件的页脚，SendPolicy 统一追加；退订链接、公司名与实体地址）。id 段 4010–4011。
CREATE TABLE notification_preference (
  recipient_type       VARCHAR(16)  NOT NULL COMMENT 'BUYER / SELLER_STAFF / OPS',
  recipient_id         BIGINT       NOT NULL,
  category             VARCHAR(16)  NOT NULL COMMENT 'MARKETING / REVIEW_INVITE / TRANSACTIONAL / OPS',
  channel              VARCHAR(16)  NOT NULL COMMENT 'EMAIL / SMS / INBOX',
  opted_in             TINYINT      NOT NULL,
  consent_source       VARCHAR(32)  NOT NULL DEFAULT '' COMMENT '如 SIGN_UP、ACCOUNT_SETTINGS、UNSUBSCRIBE_LINK、CHECKOUT_SMS_OPTIN、STOP_REPLY',
  consent_text_version VARCHAR(32)  NOT NULL DEFAULT '',
  updated_at           DATETIME(3)  NOT NULL,
  PRIMARY KEY (recipient_type, recipient_id, category, channel)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '通知偏好；MARKETING 同意型行为 consent_state 的只读副本，经 ConsentChanged 同步';

INSERT INTO notification_preference (recipient_type, recipient_id, category, channel, opted_in, consent_source, consent_text_version, updated_at)
SELECT 'BUYER', user_id, 'REVIEW_INVITE', 'EMAIL', 0, 'REVIEW_OPT_OUT', '', created_at FROM review_invite_optout;

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (4010, 'ABANDONED_CART', 'EMAIL', 'en-US', 'MARKETING', 'You left items in your cart',
   'You left these items in your cart:\n\n{{items}}{{moreItems}}\n\nPrices and availability can change. See your current cart here:\n{{cartUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (4011, 'MARKETING_EMAIL_FOOTER', 'EMAIL', 'en-US', 'MARKETING', NULL,
   '--\nThis is a promotional email. You receive it because you opted in to marketing emails.\nUnsubscribe: {{unsubscribeUrl}}\nManage email preferences: {{preferencesUrl}}\n{{companyName}}, {{companyAddress}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
