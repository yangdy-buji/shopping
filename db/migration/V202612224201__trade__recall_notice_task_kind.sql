-- 归属：trade（波次 1 遗留修复 W1F，变更 iteration-5 #181）。单纯封禁（ProductChanged(BLOCKED)，不建召回单）复用召回触达的扫描与两轮推进：
-- kind = BLOCK 的任务只登记待发货子单，发 OrderRecallRefundRequired 不带 recallNo；recall_no 存任务键 BLK{产品 id}-{版本}，remedy 与 title 为空串。
ALTER TABLE recall_notice_task
  ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'RECALL' COMMENT 'RECALL 召回单 / BLOCK 单纯封禁' AFTER recall_no;
