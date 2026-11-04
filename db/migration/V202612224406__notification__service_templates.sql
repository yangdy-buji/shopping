-- 归属：notification（迭代 6 切片 6A：上门服务邮件，变更 iteration-5 #133）。只带订单号、时段与工单链接，不含地址与电话；交易类消息。id 段 3900–3919。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (3900, 'WorkOrderScheduled', 'BUYER', 'SERVICE_SCHEDULED', JSON_ARRAY('EMAIL'), 'reschedule == false', 1, UTC_TIMESTAMP(3)),
  (3901, 'WorkOrderScheduled', 'BUYER', 'SERVICE_RESCHEDULED', JSON_ARRAY('EMAIL'), 'reschedule == true', 1, UTC_TIMESTAMP(3)),
  (3902, 'WorkOrderVisitUpcoming', 'BUYER', 'SERVICE_VISIT_UPCOMING', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (3903, 'WorkOrderDispatched', 'BUYER', 'SERVICE_DISPATCHED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (3904, 'WorkOrderReassigned', 'BUYER', 'SERVICE_REASSIGNED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (3905, 'WorkOrderCompleted', 'BUYER', 'SERVICE_COMPLETED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (3906, 'WorkOrderScheduleOverdue', 'BUYER', 'SERVICE_BOOK_REMINDER', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (3907, 'WorkOrderCancelled', 'BUYER', 'SERVICE_SCHEDULE_EXPIRED', JSON_ARRAY('EMAIL'), 'cancelReason == SCHEDULE_EXPIRED', 1, UTC_TIMESTAMP(3)),
  (3908, 'WorkOrderNoShow', 'BUYER', 'SERVICE_NO_SHOW', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (3909, 'WorkOrderFailed', 'BUYER', 'SERVICE_FAILED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (3910, 'ProviderLicenseExpiring', 'OPS', 'PROVIDER_LICENSE_EXPIRING', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (3911, 'ProviderSuspended', 'OPS', 'PROVIDER_SUSPENDED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (3900, 'SERVICE_SCHEDULED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your service appointment is booked', 'Your appointment for order {{orderNo}} is booked for {{date}} ({{window}}).\n\nYou can change it online up to 24 hours before the visit: {{serviceUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3901, 'SERVICE_RESCHEDULED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your service appointment was changed', 'Your appointment for order {{orderNo}} is now {{date}} ({{window}}).\n\nDetails: {{serviceUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3902, 'SERVICE_VISIT_UPCOMING', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your service visit is tomorrow', 'Reminder: your service visit for order {{orderNo}} is on {{date}} ({{window}}). Please make sure someone 18 or older is home and the install area is clear.\n\nChanges within 24 hours need our support team. Details: {{serviceUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3903, 'SERVICE_DISPATCHED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your service visit has been assigned', 'A service provider has been assigned to your appointment for order {{orderNo}}.\n\nDetails: {{serviceUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3904, 'SERVICE_REASSIGNED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'News about your service visit', 'We had to change the service provider or time for your appointment on order {{orderNo}}. Please check the details and rebook if asked: {{serviceUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3905, 'SERVICE_COMPLETED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your service is complete', 'The service for order {{orderNo}} has been completed.\n\nIf something is not right, you can request a free fix or a refund from the order page: {{serviceUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3906, 'SERVICE_BOOK_REMINDER', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Book your service appointment', 'Your item from order {{orderNo}} has been delivered. Please pick a time for your service. If it is not booked within 60 days of delivery, we will cancel it and refund the service fee.\n\nBook now: {{serviceUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3907, 'SERVICE_SCHEDULE_EXPIRED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your service was canceled and refunded', 'The service on order {{orderNo}} was not booked within 60 days of delivery, so we canceled it. The service fee will be refunded to your original payment method.\n\nDetails: {{serviceUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3908, 'SERVICE_NO_SHOW', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We missed you', 'Our technician could not complete your visit for order {{orderNo}} because no one was home. Please book a new time. A second missed visit cancels the service and refunds the fee.\n\nBook again: {{serviceUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3909, 'SERVICE_FAILED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We could not complete your service', 'The service on order {{orderNo}} could not be completed, so we are refunding the service fee. Your item is not affected.\n\nDetails: {{serviceUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3910, 'PROVIDER_LICENSE_EXPIRING', 'EMAIL', 'en-US', 'OPS', '[Ops] Service provider license expiring', 'License {{licenseType}} of provider {{providerId}} expires on {{validTo}}. Jobs stop being assigned when it expires.\n\nManage: {{adminUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3911, 'PROVIDER_SUSPENDED', 'EMAIL', 'en-US', 'OPS', '[Ops] Service provider suspended', 'Provider {{providerId}} was suspended ({{reason}}). {{affected}} work order(s) need reassigning.\n\nWork orders: {{adminUrl}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
