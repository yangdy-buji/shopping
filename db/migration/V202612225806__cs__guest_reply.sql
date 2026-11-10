-- 归属：cs。系统内回复游客的幂等登记（变更 iteration-5 #551）：只有键，正文在时间线（随工单匿名化），邮箱在 cs_contact。
CREATE TABLE cs_guest_reply (
  case_no     VARCHAR(32) NOT NULL,
  request_id  VARCHAR(64) NOT NULL,
  operator_id BIGINT      NOT NULL,
  created_at  DATETIME(3) NOT NULL,
  PRIMARY KEY (case_no, request_id)
) COMMENT '游客回复幂等键，同一键不重复写时间线';
