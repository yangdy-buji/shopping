-- 归属：product（迭代 5 切片 5C，变更 iteration-5 #64、#65）。召回单（一期最小版，设计“商品 / 召回”recall_case）。
-- 相对设计 DDL：增加 title（公告标题）、notice_text（公告正文，买家端召回公告页展示）、offer_ids（按 offer 召回：只封禁指定 offer，
-- 产品不 BLOCKED）、closed_at / closed_by 与 version；去掉 notified_count（触达进度归交易模块 recall_notice_task，商品模块不写交易数据）。
-- status：OPEN（触达与召回售后进行中）/ CLOSED（运营结束：公告页标注已结束，已开放的召回售后资格不收回）。
CREATE TABLE recall_case (
  id            BIGINT        NOT NULL PRIMARY KEY,
  recall_no     VARCHAR(32)   NOT NULL,
  title         VARCHAR(200)  NOT NULL,
  product_ids   JSON          NOT NULL COMMENT '按产品召回（产品 BLOCKED、全部 offer BANNED）',
  offer_ids     JSON          NOT NULL COMMENT '按 offer 召回（只封禁这些 offer）',
  cpsc_ref      VARCHAR(64)   NULL COMMENT 'CPSC 召回编号',
  hazard        VARCHAR(512)  NOT NULL,
  remedy        VARCHAR(16)   NOT NULL COMMENT 'REFUND / REPLACE / REPAIR',
  notice_url    VARCHAR(512)  NULL,
  notice_text   TEXT          NOT NULL,
  status        VARCHAR(16)   NOT NULL,
  created_by    BIGINT        NOT NULL,
  closed_by     BIGINT        NULL,
  closed_at     DATETIME(3)   NULL,
  version       INT           NOT NULL DEFAULT 0,
  created_at    DATETIME(3)   NOT NULL,
  updated_at    DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_recall_no (recall_no),
  KEY idx_status_created (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '召回单';
