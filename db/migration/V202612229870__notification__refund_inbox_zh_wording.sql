-- 中国站站内信“退款已发起”正文：发起时钱还没到账，不说“已原路退回”（cn-trial 走查 #22，cn-#72）
UPDATE notification_template
   SET body = '订单 {{orderNo}} 的退款 {{refundAmount}} 已发起，将原路退回，到账时间以支付渠道为准。',
       updated_at = UTC_TIMESTAMP(3)
 WHERE id = 9645
   AND body = '订单 {{orderNo}} 的退款 {{refundAmount}} 已原路退回，到账时间以支付渠道为准。';
