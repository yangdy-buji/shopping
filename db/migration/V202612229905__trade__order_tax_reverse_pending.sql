-- 归属：trade。全局 review 2026-12-19 C-04（变更 iteration-5 #1028）：降级估算税（tax_estimated = 1）的子单在补算提交（order_tax_recalc
-- COMMITTED）之前发生退款或拒付败诉时，还没有税务交易可冲回。原先只打日志、留人工对账，补算随后照常全额提交，已退的部分多报税且不再冲回。
-- 现在把这次冲回记在这里，补算提交后由补算任务 trade.tax-recalc 补发（幂等键仍是 ref_no，渠道层按它去重）。
CREATE TABLE order_tax_reverse_pending (
  id          BIGINT        NOT NULL PRIMARY KEY,
  order_no    VARCHAR(32)   NOT NULL,
  ref_no      VARCHAR(64)   NOT NULL COMMENT '冲回的幂等键：退款单号，或拒付号-序号',
  lines_json  TEXT          NOT NULL COMMENT '冲回行：lineRef、应税金额、税额、币种（不含个人信息）',
  status      VARCHAR(16)   NOT NULL COMMENT 'PENDING 待补算提交后补发 / DONE 已冲回 / FAILED 多次失败转人工',
  attempts    INT           NOT NULL DEFAULT 0,
  last_error  VARCHAR(255)  NULL,
  created_at  DATETIME(3)   NOT NULL,
  updated_at  DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_ref (ref_no),
  KEY idx_status_order (status, order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '估算税子单补算提交前的税务冲回待办';
