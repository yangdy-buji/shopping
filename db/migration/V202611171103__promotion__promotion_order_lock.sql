-- 归属：promotion。迭代 2 营销为空实现（一期实施计划：只接空实现与优惠码 SPI 桩），但契约要求 lock 按父单号幂等登记占用、
-- release 写 tombstone 防悬挂（迟到的 lock 抛 PROMO_ORDER_ABORTED）、getUsage 返回 NONE / LOCKED / USED / RELEASED。
-- 设计的 promotion_usage 按“父单 + 活动 / 券”一行，空实现没有命中的活动；这里按父单一行记录占用状态，tombstone 合并为状态 RELEASED
-- 加过期时间（读时判定，7 天，专题“废单与资源补偿”），不新增清理任务。迭代 3 接入真实规则时 promotion_usage 另建（迭代 2 设计变更 #56）。
CREATE TABLE promotion_order_lock (
  parent_order_no  VARCHAR(32)   NOT NULL PRIMARY KEY,
  buyer_id         BIGINT        NULL,
  status           VARCHAR(16)   NOT NULL COMMENT 'LOCKED / USED / RELEASED',
  discount         DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT 'lock 时的优惠总额（空实现为 0）',
  currency         CHAR(3)       NOT NULL DEFAULT 'USD',
  tombstone_until  DATETIME(3)   NULL COMMENT 'RELEASED 时写入：此前同父单号的 lock 拒绝（PROMO_ORDER_ABORTED）',
  version          INT           NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  KEY idx_status_created (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '父单优惠占用状态与释放墓碑（迭代 2 空实现）';
