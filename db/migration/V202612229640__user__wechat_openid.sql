-- 归属：user。中国站 C2-2 微信登录（设计 23 页 §5.9 第 2 条，变更 cn-#13、cn-#28）。
-- 微信用户在各端（小程序、公众号 H5、App）各有一个 openid；有 unionid 时另在 user_identity 记 (WECHAT, unionid)。
-- 小程序未绑定开放平台时没有 unionid，只靠本表按 (app_id, openid) 找人。
CREATE TABLE user_wechat_openid (
  id          BIGINT       NOT NULL PRIMARY KEY,
  user_id     BIGINT       NOT NULL,
  app         VARCHAR(16)  NOT NULL COMMENT 'miniprogram / h5 / app',
  app_id      VARCHAR(32)  NOT NULL COMMENT '微信 AppID',
  openid      VARCHAR(64)  NOT NULL,
  created_at  DATETIME(3)  NOT NULL,
  updated_at  DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_app_openid (app_id, openid),
  KEY idx_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '微信各端 openid';

-- 个人数据清单：中国站 id 段从 6001 起
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (6001, 'user', 'user_wechat_openid', 'app_id,openid', 'IDENTIFIER', 0, 'until account closure', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3));
