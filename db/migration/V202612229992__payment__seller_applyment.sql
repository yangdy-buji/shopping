-- 归属：payment。多商家中国站（iteration-5 #1072）：平台代入驻商家向渠道提交的开户申请（微信支付二级商户进件）。新表（前向兼容）。
-- 只存申请号、状态与渠道说明；证件图片、证件号、银行账号提交时直接转给渠道，平台不留。

CREATE TABLE pay_seller_applyment (
  seller_id    BIGINT        NOT NULL PRIMARY KEY,
  applyment_no VARCHAR(32)   NOT NULL COMMENT '平台申请号，渠道侧幂等；被驳回后改了资料仍用同一个',
  provider     VARCHAR(32)   NOT NULL COMMENT '支付提供方（wechatpay-ecommerce）',
  status       VARCHAR(16)   NOT NULL COMMENT 'SUBMITTING 提交结果没确认，可再交 / REVIEWING 审核中 / NEED_VERIFY 待账户验证 / NEED_SIGN 待签约 / REJECTED 被驳回，可再交 / ACTIVE 已开通 / DISABLED 已冻结或作废',
  account_tail VARCHAR(4)    NOT NULL DEFAULT '' COMMENT '结算账号后四位，给商家辨认',
  action_url   VARCHAR(1024) NULL COMMENT '要商家用微信扫码打开的页面（签约、法人验证）',
  notes        VARCHAR(2000) NOT NULL DEFAULT '' COMMENT '渠道的说明，换行分隔：驳回原因、验证打款信息',
  submitted_by BIGINT        NOT NULL COMMENT '提交的商家员工',
  submitted_at DATETIME(3)   NOT NULL,
  checked_at   DATETIME(3)   NOT NULL COMMENT '最近一次向渠道核对的时间',
  version      INT           NOT NULL DEFAULT 0,
  created_at   DATETIME(3)   NOT NULL,
  updated_at   DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_applyment_no (applyment_no),
  KEY idx_status_checked (status, checked_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商家进件申请';
