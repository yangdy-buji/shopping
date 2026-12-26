-- 归属：trade。买家删除订单（变更 iteration-5 #1057）：非空时买家侧不可见，订单数据与后台、客服、财务、对账不变。
-- 买家列表与计数按 user_id 走已有索引（idx_user_created、idx_user_status），不另建索引。
ALTER TABLE trade_order
  ADD COLUMN buyer_deleted_at DATETIME(3) NULL COMMENT '买家删除时间；非空时买家侧不可见';
