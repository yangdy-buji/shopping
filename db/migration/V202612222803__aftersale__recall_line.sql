-- 归属：aftersale（迭代 5 切片 5C，变更 iteration-5 #69、#70）。召回类售后资格：交易发 OrderRecallRefundRequired（带 recallNo）后，
-- 售后按行登记——未出库的行建系统“仅退款（未发货）”并拦截（AUTO_REFUND），已出库的行开放召回售后资格（ELIGIBLE，免退货、
-- 不受退货窗口 / 滥用名单 / 不可退限制）。买家领取补救（claim）：REFUND → 仅退款（已发货）自动同意；REPLACE → 补发，进待审核由运营
-- 安排换新件；REPAIR → 转客服工单安排维修。按 recall_no 统计申请数与完成数（召回看板）。
CREATE TABLE aftersale_recall_line (
  recall_no      VARCHAR(32)   NOT NULL,
  item_id        BIGINT        NOT NULL,
  order_no       VARCHAR(32)   NOT NULL,
  user_id        BIGINT        NOT NULL,
  remedy         VARCHAR(16)   NOT NULL COMMENT 'REFUND / REPLACE / REPAIR',
  recall_title   VARCHAR(200)  NOT NULL DEFAULT '',
  item_title     VARCHAR(255)  NOT NULL DEFAULT '',
  status         VARCHAR(16)   NOT NULL COMMENT 'ELIGIBLE 可申请 / AUTO_REFUND 未出库已系统退款 / CLAIMED 已申请 / SKIPPED 无可退（已退完或已在售后中）',
  aftersale_no   VARCHAR(32)   NULL,
  case_no        VARCHAR(32)   NULL,
  claimed_remedy VARCHAR(16)   NULL,
  claimed_at     DATETIME(3)   NULL,
  version        INT           NOT NULL DEFAULT 0,
  created_at     DATETIME(3)   NOT NULL,
  updated_at     DATETIME(3)   NOT NULL,
  PRIMARY KEY (recall_no, item_id),
  KEY idx_user (user_id, created_at),
  KEY idx_order (order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '召回类售后资格（按订单行）';

