-- 归属：trade（迭代 5 切片 5C，变更 iteration-5 #68）。召回触达：交易消费 ProductRecallOpened 后按 product_id / offer_id 扫已付款订单行，
-- 按子单登记触达记录并逐单发 OrderRecallRefundRequired（售后拦截未出库的行、开放已出库行的召回售后，通知发 PRODUCT_RECALL）。
-- 设计“超时与定时任务”把触达游标写在 recall_case（商品表）上，由交易 RecallCase.notifyNextBatch 推进；交易不能写商品的表，
-- 游标与进度改在交易自己的 recall_notice_task。扫描两轮：第一轮在召回开启时，第二轮在 rescan_at（默认开启后 30 分钟，长于付款时限）
-- 补扫第一轮时仍待支付、之后付款成功的订单；待支付的父单按 PRODUCT_BLOCKED 关单。
CREATE TABLE recall_notice_task (
  recall_no        VARCHAR(32)   NOT NULL PRIMARY KEY,
  product_ids      JSON          NOT NULL,
  offer_ids        JSON          NOT NULL,
  remedy           VARCHAR(16)   NOT NULL,
  title            VARCHAR(200)  NOT NULL,
  status           VARCHAR(16)   NOT NULL COMMENT 'SCANNING 扫描中 / NOTIFYING 发送中 / DONE 两轮完成',
  scan_round       TINYINT       NOT NULL DEFAULT 1,
  cursor_item_id   BIGINT        NOT NULL DEFAULT 0 COMMENT '本轮已扫到的 order_item.item_id',
  rescan_at        DATETIME(3)   NOT NULL,
  closed_unpaid    INT           NOT NULL DEFAULT 0 COMMENT '按 PRODUCT_BLOCKED 关闭的待支付父单数',
  last_run_at      DATETIME(3)   NULL,
  version          INT           NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  KEY idx_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '召回触达任务（交易）';

CREATE TABLE recall_notice (
  recall_no    VARCHAR(32)  NOT NULL,
  order_no     VARCHAR(32)  NOT NULL,
  user_id      BIGINT       NOT NULL,
  seller_id    BIGINT       NOT NULL,
  status       VARCHAR(16)  NOT NULL COMMENT 'PENDING / SENT',
  event_id     VARCHAR(64)  NULL,
  sent_at      DATETIME(3)  NULL,
  created_at   DATETIME(3)  NOT NULL,
  PRIMARY KEY (recall_no, order_no),
  KEY idx_recall_status (recall_no, status),
  KEY idx_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '召回触达（按子单）';

CREATE TABLE recall_notice_item (
  recall_no  VARCHAR(32)  NOT NULL,
  item_id    BIGINT       NOT NULL,
  order_no   VARCHAR(32)  NOT NULL,
  offer_id   BIGINT       NOT NULL,
  created_at DATETIME(3)  NOT NULL,
  PRIMARY KEY (recall_no, item_id),
  KEY idx_order (recall_no, order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '召回触达涉及的订单行';
