-- 归属：user。通行密钥登录（指纹 / 面容，中国站变更 cn-#152）。只存公钥与凭证标识；指纹、面容数据不离开买家的设备。
CREATE TABLE user_passkey (
  id              BIGINT          NOT NULL PRIMARY KEY,
  user_id         BIGINT          NOT NULL,
  user_handle     VARBINARY(64)   NOT NULL COMMENT '交给设备的随机账号标识，同一账号各行相同，不含手机号与用户 id',
  credential_id   VARBINARY(1023) NOT NULL,
  credential_data VARBINARY(4096) NOT NULL COMMENT 'WebAuthn attested credential data（含 COSE 公钥）',
  sign_count      BIGINT          NOT NULL COMMENT '设备签名计数；同步型通行密钥恒为 0',
  backup_eligible TINYINT(1)      NOT NULL,
  backed_up       TINYINT(1)      NOT NULL,
  transports      VARCHAR(120)    NOT NULL DEFAULT '',
  label           VARCHAR(64)     NOT NULL COMMENT '开通时的浏览器与系统，如 Safari（iOS）',
  created_at      DATETIME(3)     NOT NULL,
  last_used_at    DATETIME(3)     NULL,
  UNIQUE KEY uk_credential (credential_id),
  KEY idx_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '买家通行密钥';

INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (6006, 'user', 'user_passkey', 'credential_id,credential_data,label', 'IDENTIFIER', 0, 'until removed or account closure', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3));
