-- 归属：trade（review 跟进 D #204；设计“隐私与合规（美国）”：下单时记录所接受的条款版本）。
-- 下单时服务端写入当时有效的 Terms of Use 版本（sys_config site.legal.terms-version）；接受时间即父单 created_at。
-- 只追加可空列（前向兼容：N−1 镜像不读不写，历史订单为 NULL）。
ALTER TABLE parent_order
  ADD COLUMN terms_version VARCHAR(32) NULL COMMENT '下单时接受的 Terms of Use 版本（site.legal.terms-version）' AFTER gift_order;
