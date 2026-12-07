-- 归属：cs（变更 iteration-5 #829）。安抚赔付 30 天累计的串行化锁行：建安抚赔付单前先对买家这一行 upsert（取行锁到事务结束），
-- 再读累计、定审批级别、插入赔付单。没有它时两位客服同时给同一买家建单，各自读到的累计都不含对方那笔，审批级别都按低的定。
-- 只当锁用，不存业务数据；每个发过安抚赔付的买家一行。
CREATE TABLE compensation_goodwill_guard (
  user_id     BIGINT      NOT NULL,
  updated_at  DATETIME(3) NOT NULL COMMENT '最近一次建安抚赔付单的时间（UTC）',
  PRIMARY KEY (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '安抚赔付累计的串行化锁行';
