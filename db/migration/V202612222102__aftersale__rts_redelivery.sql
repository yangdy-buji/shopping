-- 归属：aftersale（一期收尾切片 O，变更 iteration-4 #382）。退回发件人（地址原因）7 天内可改地址免费重发一次：
-- 系统仅退款单停在 WAIT_SELLER_AUDIT / RTS_CHOICE 等买家选择，超时按原设计维持仅退款（AUTO_APPROVE）；
-- 买家选重发时新收货地址加密存 reship_ship_to（AES-GCM，与履约收件人同一 SecretCipher），补发建单时带给履约。只加可空列与配置行。
ALTER TABLE aftersale_order
  ADD COLUMN reship_ship_to VARBINARY(2048) NULL COMMENT '退回发件人改地址重发的新地址（密文）；空 = 沿用原收货地址';

INSERT INTO aftersale_timeout_config (aftersale_type, node, sub_node, timeout_minutes, timeout_action, updated_at) VALUES
 ('*', 'WAIT_SELLER_AUDIT', 'RTS_CHOICE', 10080, 'AUTO_APPROVE', UTC_TIMESTAMP(3));
