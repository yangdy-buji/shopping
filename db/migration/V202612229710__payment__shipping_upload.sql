-- 归属：payment。中国站 C3-3d（设计 23 页 §5.6 第 6 条，变更 cn-#36）：小程序发货信息上传记录。
-- 一笔小程序内付款（JSAPI）的微信支付尝试一行（txn_no 为主键，重复登记幂等）；交易在父单全部实物子单发货后登记，
-- 支付在事务提交后上传、失败按退避由定时任务重试，后台列出失败行。packages_json 只存运单号、平台快递编码、商品描述与已掩码的联系方式，
-- 不存 openid（发送时现查）。新表（前向兼容）。

CREATE TABLE pay_shipping_upload (
  txn_no          VARCHAR(64)  NOT NULL COMMENT '支付尝试流水号（= 微信商户订单号 out_trade_no）',
  parent_order_no VARCHAR(64)  NOT NULL COMMENT '父单号',
  provider        VARCHAR(32)  NOT NULL COMMENT '支付提供方（wechatpay）',
  user_id         BIGINT       NOT NULL COMMENT '付款用户（发送时按它查 openid）',
  logistics_type  VARCHAR(16)  NOT NULL COMMENT 'EXPRESS / SAME_CITY / VIRTUAL / PICKUP',
  all_delivered   TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '分拆发货时是否全部发出',
  packages_json   TEXT         NOT NULL COMMENT '包裹：运单号、平台快递编码、商品描述、已掩码联系方式',
  status          VARCHAR(16)  NOT NULL COMMENT 'PENDING / UPLOADED / FAILED',
  attempts        INT          NOT NULL DEFAULT 0 COMMENT '已上传次数',
  last_code       VARCHAR(32)  NULL COMMENT '最近一次渠道错误码',
  last_message    VARCHAR(255) NULL COMMENT '最近一次渠道错误描述',
  next_retry_at   DATETIME(3)  NULL COMMENT 'PENDING 时下次上传时间（UTC）',
  uploaded_at     DATETIME(3)  NULL COMMENT '上传成功时间（UTC）',
  created_at      DATETIME(3)  NOT NULL,
  updated_at      DATETIME(3)  NOT NULL,
  version         INT          NOT NULL DEFAULT 0,
  PRIMARY KEY (txn_no),
  KEY idx_pay_shipping_upload_due (status, next_retry_at),
  KEY idx_pay_shipping_upload_parent (parent_order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '小程序发货信息上传（cn-#36）';
