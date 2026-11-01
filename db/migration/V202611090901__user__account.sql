-- 归属：user（买家账号、第三方登录、验证码、设备登录记录、收货地址、同意记录）。
-- 登录态是服务端会话（Spring Session + Redis，设计变更 iteration-1 #2）；auth_session 只记录设备登录，供会话列表、远程登出与新设备提醒。
CREATE TABLE `user` (
  id                BIGINT        NOT NULL PRIMARY KEY COMMENT '即 buyer_id',
  email             VARCHAR(254)  NULL COMMENT '小写存储',
  email_verified    TINYINT       NOT NULL DEFAULT 0,
  phone             VARCHAR(20)   NULL COMMENT 'E.164',
  password_hash     VARCHAR(128)  NULL COMMENT 'argon2id；仅用验证码登录时为空',
  nickname          VARCHAR(64)   NULL,
  avatar_url        VARCHAR(512)  NULL,
  account_status    VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / SHADOW（保留不启用）',
  status            VARCHAR(16)   NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL / FROZEN / BANNED / CLOSED',
  register_source   VARCHAR(16)   NOT NULL COMMENT 'OTP / PASSWORD / GOOGLE / APPLE / GUEST',
  terms_version     VARCHAR(32)   NULL,
  privacy_version   VARCHAR(32)   NULL,
  terms_accepted_at DATETIME(3)   NULL,
  last_login_at     DATETIME(3)   NULL,
  closed_at         DATETIME(3)   NULL,
  version           INT           NOT NULL DEFAULT 0,
  created_at        DATETIME(3)   NOT NULL,
  updated_at        DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_email (email),
  UNIQUE KEY uk_phone (phone),
  KEY idx_status_created (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '买家账号';

CREATE TABLE user_identity (
  id               BIGINT       NOT NULL PRIMARY KEY,
  user_id          BIGINT       NOT NULL,
  provider         VARCHAR(16)  NOT NULL COMMENT 'GOOGLE / APPLE',
  provider_subject VARCHAR(128) NOT NULL,
  created_at       DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_provider_subject (provider, provider_subject),
  KEY idx_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '第三方登录绑定';

CREATE TABLE otp_challenge (
  id           BIGINT       NOT NULL PRIMARY KEY,
  channel      VARCHAR(16)  NOT NULL DEFAULT 'EMAIL',
  target_hash  CHAR(64)     NOT NULL COMMENT 'SHA-256(小写邮箱)',
  code_hash    CHAR(64)     NOT NULL COMMENT 'HMAC(挑战 id + 6 位码)，明文不落库',
  purpose      VARCHAR(16)  NOT NULL DEFAULT 'LOGIN' COMMENT 'LOGIN / SOCIAL_BIND / VIEW_CREDENTIAL / PRIVACY_VERIFY',
  attempts     INT          NOT NULL DEFAULT 0,
  max_attempts INT          NOT NULL DEFAULT 5,
  expires_at   DATETIME(3)  NOT NULL COMMENT '发送后 10 分钟',
  consumed_at  DATETIME(3)  NULL,
  ip           VARCHAR(45)  NULL,
  device_id    VARCHAR(64)  NULL,
  created_at   DATETIME(3)  NOT NULL,
  KEY idx_target_created (target_hash, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '验证码挑战；60 秒冷却与 IP 限流在 Redis';

CREATE TABLE auth_session (
  id                BIGINT       NOT NULL PRIMARY KEY,
  account_type      VARCHAR(16)  NOT NULL COMMENT 'BUYER / ADMIN',
  account_id        BIGINT       NOT NULL,
  session_id_hash   CHAR(64)     NOT NULL COMMENT 'SHA-256(Spring Session id)，会话 id 轮换时更新',
  revoke_token_hash CHAR(64)     NOT NULL COMMENT '“不是我”邮件链接的一次性令牌哈希',
  device_id         VARCHAR(64)  NULL COMMENT '浏览器设备 Cookie',
  device_label      VARCHAR(128) NULL COMMENT '浏览器与系统，供会话列表展示',
  ip_region         VARCHAR(64)  NULL COMMENT '登录地区（新地区提醒用；一期取 IP 前缀）',
  last_seen_at      DATETIME(3)  NULL,
  expires_at        DATETIME(3)  NOT NULL COMMENT '绝对过期时间',
  revoked_at        DATETIME(3)  NULL,
  created_at        DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_session (session_id_hash),
  UNIQUE KEY uk_revoke_token (revoke_token_hash),
  KEY idx_account (account_type, account_id, revoked_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '设备登录记录：会话列表、远程登出、新设备提醒';

CREATE TABLE user_address (
  id              BIGINT       NOT NULL PRIMARY KEY,
  user_id         BIGINT       NOT NULL,
  receiver_name   VARCHAR(128) NOT NULL,
  phone           VARCHAR(20)  NOT NULL,
  country         CHAR(2)      NOT NULL DEFAULT 'US',
  region          VARCHAR(64)  NOT NULL COMMENT '州代码，如 CA',
  city            VARCHAR(64)  NOT NULL,
  address_line1   VARCHAR(255) NOT NULL,
  address_line2   VARCHAR(255) NULL,
  postal_code     VARCHAR(10)  NOT NULL,
  verified        TINYINT      NOT NULL DEFAULT 0 COMMENT '是否通过地址校验并采用标准化结果',
  is_po_box       TINYINT      NOT NULL DEFAULT 0,
  is_military     TINYINT      NOT NULL DEFAULT 0 COMMENT 'APO / FPO / DPO；一期不支持配送',
  residential     TINYINT      NULL COMMENT '住宅 / 商业；未校验时为空',
  normalized_hash CHAR(64)     NOT NULL COMMENT '标准化地址哈希，供限购、领券、风控合并计数',
  is_default      TINYINT      NOT NULL DEFAULT 0,
  deleted         TINYINT      NOT NULL DEFAULT 0,
  version         INT          NOT NULL DEFAULT 0,
  created_at      DATETIME(3)  NOT NULL,
  updated_at      DATETIME(3)  NOT NULL,
  KEY idx_user (user_id, deleted),
  KEY idx_normalized (normalized_hash)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '收货地址';

CREATE TABLE consent_record (
  id           BIGINT       NOT NULL PRIMARY KEY,
  subject_type VARCHAR(16)  NOT NULL COMMENT 'USER / VISITOR',
  subject_id   VARCHAR(64)  NOT NULL,
  purpose      VARCHAR(32)  NOT NULL COMMENT 'TERMS / PRIVACY_POLICY / ANALYTICS / ADVERTISING / SALE_SHARING / MARKETING_EMAIL / MARKETING_SMS',
  status       VARCHAR(16)  NOT NULL COMMENT 'GRANTED / DENIED / WITHDRAWN',
  source       VARCHAR(32)  NOT NULL COMMENT 'BANNER / FORM / SIGN_UP / CHECKOUT / GPC / UNSUBSCRIBE_LINK / SMS_REPLY',
  text_version VARCHAR(32)  NOT NULL,
  ip           VARCHAR(45)  NULL,
  user_agent   VARCHAR(512) NULL,
  created_at   DATETIME(3)  NOT NULL,
  KEY idx_subject (subject_type, subject_id, purpose, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '同意与撤回证据，只追加';

CREATE TABLE consent_state (
  subject_type VARCHAR(16) NOT NULL,
  subject_id   VARCHAR(64) NOT NULL,
  purpose      VARCHAR(32) NOT NULL,
  status       VARCHAR(16) NOT NULL,
  text_version VARCHAR(32) NOT NULL,
  updated_at   DATETIME(3) NOT NULL,
  PRIMARY KEY (subject_type, subject_id, purpose)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '当前同意状态';
