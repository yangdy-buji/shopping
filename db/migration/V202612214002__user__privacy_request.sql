-- 归属：user（隐私子包；用户、商家与权限“隐私请求”表结构；隐私与合规（美国）“权利请求编排”）。
-- 迭代 4 切片 4 最小实现（设计变更 iteration-4 #84）：
--   相对设计增加 request_id（幂等键，设计 submit 的 requestId 没有落库字段）与 subject_visitor_id（游客“退出出售 / 共享”无需验证、无邮箱，
--   按浏览器访客 id 记录）；subject_email_hash 因此可空。privacy_task / data_inventory 与派发（PrivacyRequestCreated）随后续迭代建。
CREATE TABLE privacy_request (
  id                   BIGINT        NOT NULL PRIMARY KEY,
  request_no           VARCHAR(32)   NOT NULL COMMENT '如 PR-…',
  request_id           VARCHAR(64)   NOT NULL COMMENT '提交幂等键（实现补充）',
  type                 VARCHAR(16)   NOT NULL COMMENT 'ACCESS / DELETE / CORRECT / EXPORT / OPT_OUT_SALE',
  subject_user_id      BIGINT        NULL,
  subject_email_hash   CHAR(64)      NULL COMMENT '登录用户邮箱 HMAC；游客退出请求为空',
  subject_visitor_id   VARCHAR(64)   NULL COMMENT '游客退出出售 / 共享：浏览器同意 Cookie 中的访客 id（实现补充）',
  jurisdiction         VARCHAR(16)   NULL COMMENT '买家自选的居住州（如 CA），可空',
  channel              VARCHAR(16)   NOT NULL COMMENT 'ACCOUNT / WEB / EMAIL / PHONE',
  verification_status  VARCHAR(16)   NOT NULL COMMENT 'PENDING / VERIFIED / FAILED / NOT_REQUIRED',
  status               VARCHAR(16)   NOT NULL COMMENT 'RECEIVED / IN_PROGRESS / COMPLETED / REJECTED',
  received_at          DATETIME(3)   NOT NULL,
  due_at               DATETIME(3)   NOT NULL COMMENT '默认收到后 45 天',
  extended_due_at      DATETIME(3)   NULL,
  extension_reason     VARCHAR(255)  NULL,
  completed_at         DATETIME(3)   NULL,
  result_file_key      VARCHAR(255)  NULL COMMENT '访问/导出结果文件，链接限时有效',
  reject_reason        VARCHAR(255)  NULL,
  handler_id           BIGINT        NULL COMMENT '处理的运营账号',
  version              INT           NOT NULL DEFAULT 0,
  created_at           DATETIME(3)   NOT NULL,
  updated_at           DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_request_no (request_no),
  UNIQUE KEY uk_request_id (request_id),
  KEY idx_status_due (status, due_at),
  KEY idx_subject (subject_user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '隐私权利请求工单';
