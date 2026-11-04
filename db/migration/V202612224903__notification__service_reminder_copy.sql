-- 归属：notification（notification_template）。切片 W2F（变更 iteration-5 #288）：待预约提醒与超期取消不只发给已签收的工单（送装一体爽约、改邮编回到待预约时商品可能还没送到），文案不再说“已送达”。
UPDATE notification_template
   SET body = 'Please pick a time for the service on order {{orderNo}}. If it is not booked within 60 days, we will cancel it and refund the service fee.\n\nBook now: {{serviceUrl}}',
       updated_at = UTC_TIMESTAMP(3)
 WHERE id = 3906;
UPDATE notification_template
   SET body = 'The service on order {{orderNo}} was not booked within 60 days, so we canceled it. The service fee will be refunded to your original payment method.\n\nDetails: {{serviceUrl}}',
       updated_at = UTC_TIMESTAMP(3)
 WHERE id = 3907;
