# notification — 通知

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
通知。详见设计分页：12-通知与统计。

## 包结构
- `com.yuanyuan.notification.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.notification` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.notification.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `NotificationSendApi.sendNow`：同步发送（验证码、账户安全提醒）；按 requestId + 模板 + 渠道 + 收件人幂等；抑制名单（scope = ALL）拦截；发送日志只存地址哈希与消息号，不存正文
- 模板在 notification_template（迁移预置 AUTH_OTP、AUTH_NEW_DEVICE、AUTH_SOCIAL_BOUND）
- 事件驱动通知（迭代 2 切片 4，`application/TradeMailListener`）：映射表 event_template_mapping（停用即不发）；ORDER_CONFIRMED（含收据）由子单 OrderPaid 按父单聚合（notification_order_digest 登记，收齐 orderCountInParent 个子单且已收到 PaySucceeded 的支付方式摘要后，在登记事务提交后发送一封，requestId = ORDER_CONFIRMED:父单号）；PAID_AFTER_CLOSED 由 RefundSucceeded（refundBizType = PAID_AFTER_CLOSED）触发，买家取自 OrderCreated 登记。收件地址经 RecipientResolver（用户模块实现）。模板 ORDER_CONFIRMED、PAID_AFTER_CLOSED 由迁移预置
- 客服邮件（迭代 3 切片 5，`application/CsMailListener`，变更 iteration-3 #125）：CaseCreated → CS_CASE_RECEIVED（CHAT 与非买家不发）、CaseReplied → CS_CASE_REPLIED（不含回复正文，只附工单链接 /account/cases/{caseNo}）、CaseResolved → CS_CASE_RESOLVED（撤回不发）；映射 120–122、模板 220–222（V202612085003）；测试 `CsMailListenerTest`
- 履约邮件（迭代 3 切片 1，`application/FulfillmentMailListener`，变更 iteration-3 #55）：PackageShipped → ORDER_SHIPPED（逐包裹，requestId = ORDER_SHIPPED:包裹号）；DelayNoticeSent → SHIPMENT_DELAYED（视为同意型）/ SHIPMENT_DELAY_CONSENT_REQUIRED（须明确同意，requestId 带 deliveryNo:seq）；ShipmentCancelRequired（DELAY_NOT_CONSENTED / SELLER_OVERDUE）→ ORDER_AUTO_CANCELED。模板与映射由迁移 V202612081003 预置（映射 id 40–43、模板 140–143）
- 拒付邮件（迭代 4 切片 2，`application/DisputeMailListener`，变更 iteration-4 #48）：DisputeOpened → DISPUTE_OPENED（拒付号、父单、金额、原因、举证截止、后台链接）、EarlyFraudWarningReceived → EARLY_FRAUD_WARNING；收件人 `shop.notification.ops-email`（OPS_EMAIL，为空不发）；映射 160–161、模板 260–261（V202612215006）
- 偏好与退订、站内信随后续迭代（站内信的扩展点见下方“消息渠道 SPI”）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、merchant、channel-messaging。不调用 user：收件人信息经本模块 api 中的 `RecipientResolver` 接口获取，由用户模块实现（依赖倒置，设计变更 C1）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: notification）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）

## 迭代 4 上线前收尾 B（拒付收尾，变更 iteration-4 #132）
- `DisputeMailListener` 追加 DisputeEvidenceDue → 运营邮件 DISPUTE_EVIDENCE_DUE（V202612217404：映射 162、模板 262；收件人 shop.notification.ops-email）

## review 跟进 C（2026-11-02，变更 iteration-4 #190）
- 调渠道一律在数据库事务外：`NotificationSendService` 发送日志占位与回写各一个 REQUIRES_NEW 短事务；调用方在事务中时登记到提交后发送（回滚不发，返回 PENDING）
- 邮件监听器（Trade / Fulfillment / Cs / Dispute）为 `@ApplicationModuleListener(propagation = NOT_SUPPORTED)` + `@NoLockRetry`，不再登记 consumed_event，去重靠发送日志（requestId 由业务号 / 事件号构成）；`TradeMailListener` 摘要登记自动提交后直接判断是否收齐
- 渠道临时异常抛出、占位保持 PENDING；重投时超过租约 2 分钟的 PENDING 条件更新重新占用，最多 5 次后 FAILED（NOTIFY_RETRY_EXHAUSTED）
- 测试 `application/NotificationSendServiceTest`；app `AccountFlowIntegrationTest#sendNowInsideATransactionSendsOnlyAfterCommitAndOnce`

## 消息渠道 SPI（2026-11-02，变更 iteration-4 #222–#224）
- `NotificationSendService` 不再写死 EMAIL：`channel` 须为 `MessageChannel`（EMAIL / SMS / INBOX）之一，否则直接 `NOTIFY_CHANNEL_NOT_SUPPORTED`（不写日志）；已知渠道在占位后按渠道选内部投递器 `application/ChannelDeliverer`，仍在事务外调用（#190 不变）
  - `ExternalChannelDeliverer`（EMAIL、SMS）→ channel-messaging `MessageDispatcher`（按 `shop.messaging.routes.*` 选供应商）；渠道无供应商（一期短信）→ 发送日志 FAILED + `CHANNEL_MESSAGING_NO_PROVIDER`
  - INBOX：inbox_message 表与写入尚未实现（站内信随后续迭代），没有投递器 → 发送日志 FAILED + `NOTIFY_CHANNEL_NOT_SUPPORTED`。实现时：迁移建 inbox_message（登记 db/table-owners.yml 的 notification）→ 新增 `channels() = {INBOX}` 的投递器写表（`Delivery.messageNo` 作消息 id、按 recipientType / recipientId 归属）→ 预置 INBOX 模板
  - 两个投递器渠道重叠启动失败
- 地址哈希 `addressHash(channel, address)`：EMAIL 小写去空白（与抑制名单、用户模块一致），其他渠道去空白（短信由调用方给 E.164）
- 注意：模板按（template_code, channel）查找，渠道没有模板时在占位前抛 `NOTIFY_TEMPLATE_NOT_FOUND`（不写日志）；FAILED 是终态，同一 requestId 在供应商配置好后不会自动重发
- 新增渠道 / 供应商的步骤见 channel-messaging CLAUDE.md
- 测试：`NotificationSendServiceTest`（渠道分派、短信无供应商 FAILED、INBOX FAILED、未知渠道拒绝、地址哈希、投递器重叠）

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #392）
- `application/AftersaleMailListener`：AftersaleCreated（systemTrigger = RETURN_TO_SENDER）→ AFTERSALE_RETURNED_TO_SENDER（映射 380、模板 380，V202612222105），只带订单号、售后单号与 /returns/{no} 链接；测试 `AftersaleMailListenerTest`

## 一期收尾切片 U（变更 iteration-4 #304、#306–#308、#311–#313）
- 站内信：表 inbox_message（message_no 幂等）；`application/InboxDeliverer`（channels = INBOX，link 只收站内路径）取代此前的 INBOX FAILED；INBOX 的 address_hash 按“收件人类型:id”；`ChannelDeliverer.Delivery` 追加 category、link（旧构造器保留）
- `application/InboxListener`：OrderPaid（子单）、OrderClosed、PackageShipped、OrderDelivered、AftersaleStatusChanged（买家关心的节点）、AftersaleRefunded、CouponExpiring、CaseReplied → INBOX 模板；映射渠道含 INBOX 才发（`EventTemplateMappingMapper.inboxEnabled`）
- api：`InboxApi`（list、unreadCount、markRead、markAllRead）、`NotificationPrivacyApi`（exportInbox、erase；由用户模块的隐私派发调用）
- 定时任务 `notification.retention-purge`（worker，每日：站内信 180 天、发送日志 2 年）
- 模板：CS_GUEST_CASE_RECEIVED（3000）、INBOX 3010–3017、隐私与账号 3030–3037（V202612222301 / 2303 / 2305）
- 测试 `application/InboxTest`；app `PrivacyRightsIntegrationTest#inboxMessagesAreWrittenFromEventsAndCanBeMarkedRead`

## 迭代 5 切片 5C（2026-11-03，变更 iteration-5 #71）
- `application/RecallMailListener`：OrderRecallRefundRequired（recallNo 非空）→ PRODUCT_RECALL 邮件 + 站内信（TRANSACTIONAL，营销退订不影响、硬退信仍抑制）；requestId = PRODUCT_RECALL:召回单号:子单号；变量 orderNo、recallNo、recallTitle、remedyText、recallUrl（站内信 link = /recalls/{召回单号}）；映射与模板 3280–3281（V202612222804）；测试 `RecallMailListenerTest`

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- `application/VirtualMailListener`：FulfillmentSucceeded(VOUCHER / CREDENTIAL) → VOUCHER_ISSUED / CREDENTIAL_ISSUED，VoucherRedeemed → VOUCHER_REDEEMED，VoucherExpiring → VOUCHER_EXPIRY，CredentialPoolLow → 运营 CREDENTIAL_POOL_LOW；只带查看链接，不含券码与凭证；映射与模板 2600–2604（V202612223266）

## 迭代 5 切片 5B 邀评（变更 iteration-5 #43–#45）
- `application/ReviewMailListener`：ReviewInvitationDue → REVIEW_INVITATION / REVIEW_INVITATION_UPDATE（alreadyReviewed，TRANSACTIONAL，模板与映射 2700–2701，V202612223303）；requestId = REVIEW_INVITATION:{orderNo}（每单一封）；变量 items、reviewUrl（/account/reviews?order=）、optOutUrl（/reviews/opt-out?token=）、companyAddress（sys_config site.legal.address）

## 用户决定落地 · 切片 D2（2026-11-03，赔付券退款补发通知，变更 iteration-4 #407）
- `application/CouponMailListener`（邮件）与 `InboxListener.on(CouponIssued)`（站内信）：只处理 `CouponIssued.reason = REFUND_REISSUE` → 模板 COUPON_REFUND_REISSUED（TRANSACTIONAL；变量 amount、validTo（洛杉矶日期）、aftersaleNo、couponsUrl / link）；映射 3101、模板 3101（EMAIL）/ 3102（INBOX），迁移 V202612223801
- 其他 CouponIssued（领取、批量发放、客服赔付）仍不发通知（原样）
- 测试 `application/CouponMailListenerTest`

## 迭代 6 切片 6C（变更 iteration-5 #172、#174）
- `FulfillmentMailListener.delayVariables` 追加 respondUrl（/delay-response?token=，无令牌回落订单页）；consentDeadline 带时刻与 PT；模板 141、142 正文改用 {{respondUrl}}（V202612224102）

## 波次 1 遗留修复 W1F（变更 iteration-5 #182）
- `application/CompensationMailListener`（邮件）与 `InboxListener.on(CompensationApproved)`（站内信）：赔付券 → COMPENSATION_COUPON_ISSUED，人工打款 → COMPENSATION_APPROVED（TRANSACTIONAL；变量 amount、compensationNo、couponsUrl / link）；映射 4201–4202、模板 4203–4206（V202612224202）；测试 `application/CompensationMailListenerTest`。上文“客服赔付不发通知”不再成立

## 迭代 6 切片 6B（通知偏好、退订与弃购邮件，变更 iteration-5 #150–#169）
- api：`NotificationPreferenceApi`（list、isOptedIn、update、unsubscribeTopic、unsubscribe）、`PreferenceKey`；`SuppressionApi`（渠道回调写抑制名单，SES / Twilio 待外部）；`NotificationPrivacyApi.exportPreferences`；依赖倒置 SPI：`MarketingConsentGateway`（用户模块实现）、`AbandonedCartSource`（交易模块实现）
- 表 notification_preference（V202612224301）：MARKETING 的 EMAIL / SMS 行是 consent_state 的只读副本（`ConsentCopyListener` 监听 ConsentChanged，按时间写入），没有副本时回读用户模块；其余（REVIEW_INVITE、站内 MARKETING、事务类短信）本模块存储、默认打开
- `SendPolicy`：所有发送的合规关口，占位之后判定（重投也判定）。MARKETING 邮件要同意、不在抑制名单、有实体地址，追加页脚（模板 MARKETING_EMAIL_FOOTER）与 List-Unsubscribe 头；营销短信一律拦截；新增 MARKETING 模板不用另写校验
- `UnsubscribeTokens`：退订令牌 `{userId}.{m|r}.{HMAC}`
- 弃购：`AbandonedCartService` + `AbandonedCartJob`（worker，notification.abandoned-cart，每小时）；模板 ABANDONED_CART（4010）；开关与参数 sys_config notification.abandoned-cart.*（默认关闭）
- 依赖：trade、user 依赖本模块的 api（实现 SPI），本模块仍不依赖它们
- 测试：`application/SendPolicyTest`、`PreferenceServiceTest`、`AbandonedCartServiceTest`；app `NotificationPreferenceIntegrationTest`

## 迭代 6 切片 6A（变更 iteration-5 #133）
- `application/ServiceMailListener` + V202612224406：上门服务买家邮件与运营邮件，只带订单号、时段与链接

## 波次 3 切片 U1（变更 iteration-5 #200–#202）
- `application/StockAlertMailListener` 与 `InboxListener.on(StockAlertTriggered)`：BACK_IN_STOCK（MARKETING，映射 4510、模板 4510–4512，V202612224502）；requestId = BACK_IN_STOCK:{alertId}:{cycle}
- `PreferenceKey.BACK_IN_STOCK_EMAIL`（本模块存储、默认打开）；`SendPolicy` 单独分支：依据是买家的订阅，看这项偏好，不看营销同意与 MARKETING 范围退订；页脚 BACK_IN_STOCK_EMAIL_FOOTER；退订令牌 `{userId}.b.{HMAC}`

## 切片 U3（变更 iteration-5 #246–#250）
- `api/NotificationTemplateApi`（模板版本、预览、映射；`application/NotificationTemplateService`，`domain/TemplateVariables`）；`EventTemplateMappingMapper.templates` 只返回渠道含 EMAIL 的映射；`application/PriceApprovalMailListener`（PriceApprovalRequested → PRICE_APPROVAL_REQUESTED，运营邮件，模板与映射 4705）

## 波次 3 切片 U4（变更 iteration-5 #274、#276）
- `application/ListingMailListener`：ListingReviewOverdue → 运营邮件 LISTING_REVIEW_OVERDUE（映射与模板 4800，V202612224804；requestId 含事件号）；模板 OPEN_API_KEY_UNUSED（4801）由用户模块 sendNow

## 波次 2 遗留修复 W2F（变更 iteration-5 #288–#291）
- 待预约提醒与超期取消文案不再说“已送达”（V202612224903）
- `SuppressionApi` 仍无调用方：写入来源是 SES 退信 / 投诉（SNS → web-hook），待外部账号；SMTP 阶段不写抑制名单（口径见 iteration-5 #290）
- 弃购端到端（真实购物车行 → 真实 SMTP）：app `ServiceAppointmentChainIntegrationTest#abandonedCartMailListsRealCartLinesFromTheRealCart`

## 验收修复 A（变更 iteration-5 #302，取代 #291；上文 #190 的“最多 5 次”不再成立）
- `NotificationSendApi.sendForEvent`：事件监听器一律用它（新监听器也是）。没有结果时抛异常让事件保持未完成，监听器不要捕获；并发发送方在途时先等它的结果（最多 15 秒）。`sendNow` 只给同步调用方，不抛临时故障（重投见“非功能收尾 N”）
- 退避 2、4、8、16、32、60、60 分钟，`MAX_ATTEMPTS` = 8；次数用尽 FAILED / NOTIFY_RETRY_EXHAUSTED
- `SendLogSweepJob`（`notification.send-log-sweep`，worker，每 15 分钟）：PENDING 超过 6 小时置 FAILED / NOTIFY_STALE_PENDING
- `NotificationSendMetrics`：`shop_notification_send_failed_total{reason}`，告警 shop-notification-send-failed
- 测试：`NotificationSendServiceTest`、`SendLogSweepJobTest`；app `notification/application/NotificationRetryIntegrationTest`（脚本化 SMTP `ScriptedSmtpServer`）

## 验收修复 B（变更 iteration-5 #320–#349）
- 迁移 V202612225101；`application/AftersaleMailListener` 追加 RETURN_APPROVED、REFUND_ISSUED、ORDER_CANCELED、PACKAGE_LOST_CHOICE；`application/LogisticsMailListener`：LOGISTICS_ISSUE、TRACKING_NOT_ACTIVATED、ORDER_ADDRESS_CHANGED、PAYMENT_ACTION_REQUIRED、PROMOTION_ALERT；`InboxListener` 追加丢件选择、物流异常、未揽收；`VirtualMailListener` 追加 VOUCHER_REDEMPTION_REVERSED；`ServiceMailListener` 按 feePaid 写退费文案；`NotificationSendApi.emailMappingEnabled`（sendNow 不查映射的提醒用）。模板 3906、3907、3909 走版本行，已发布版本不改。测试 `application/LogisticsMailListenerTest`

## 功能收尾 C（变更 iteration-5 #364）
- `application/CaseSlaMailListener`：CaseSlaEscalated → 运营邮件 CASE_SLA_ESCALATED（映射与模板 5200，V202612225207）

## 非功能收尾 N（变更 iteration-5 #453，上文“sendNow 只试一次”只对验证码与弃购成立）
- 表 notification_retry_payload（V202612225601；地址与变量 AES-GCM 密文，明文列只有幂等键）；`application/SyncRetryPayloads`；`application/SyncSendRetryJob`（worker，notification.sync-send-retry，每分钟）
- `sendNow` 对 EMAIL：写载荷（在调用方事务中时随事务提交）→ 发送 → 终态删载荷；临时故障返回 PENDING，由任务重发，退避与幂等复用发送日志。不重投：`AUTH_OTP`、`ABANDONED_CART`（`SyncRetryPayloads.NOT_RETRIED`）。**新增一次性内容模板（验证码、短时效链接）要加进这个集合**
- 隐私回执（`PRIVACY_*`、`ACCOUNT_CLOSED`）优先：先重投，28 次（约 23 小时），载荷 26 小时；其余 8 次（约 3 小时），载荷 6 小时。过期 → FAILED / NOTIFY_RETRY_EXPIRED 计 retry_exhausted
- `NotificationPrivacyApi.erase` 同时删该收件人待重投的载荷（隐私回执除外），发送日志记 NOTIFY_RECIPIENT_ERASED
- 测试 `NotificationSendServiceTest`；app `NotificationRetryIntegrationTest`（重投恰好 1 封、耗尽、过期、优先级、事务提交与回滚、提交后无日志、密文与日志无明文、擦除）

## 小功能收尾 F2（变更 iteration-5 #484–#487、#502）
- `application/WelcomeMailListener`（WELCOME）、`RefundFailedMailListener`（运营）、`CouponMailListener.on(CouponExpiring)`（COUPON_NOTICE 邮件，MARKETING，SendPolicy 判同意）、`ListingMailListener.on(ProductSubmissionReviewed)`（只发 listingTaskId 非空）；映射与模板 5700–5703，映射 3016 加 EMAIL（V202612225701）
- `domain/ext/TemplateSelectExt`：调用点 `TradeMailListener` 的 ORDER_CONFIRMED；一期没有生产实现。`TradeMailListener.Line.tags` 旧摘要读出为空
- 测试 `application/SmallFunctionMailListenerTest`、`TemplateSelectExtTest`；app `NotificationMailpitIntegrationTest`（真实 SMTP）

## 一期剩余功能 G（变更 iteration-5 #525、#528–#530、#552、#553）
- 映射过滤：event_template_mapping.filter_expr（V202612225803）在 `sendForEvent` 前由 `domain/ConditionExpr` 解释（手写解析，不执行代码）；condition_expr 是代码判定的只读说明，**不要**拿它做运行时过滤。不满足记 SUPPRESSED / NOTIFY_CONDITION_NOT_MET
- 语言：模板有非 en-US 的 ACTIVE 时才按 `RecipientResolver.locale` 选语言，回退 en-US；发送日志 template_locale，重投用同语言同版本。`NotificationTemplateApi.createLocale`
- api：`NotificationLogApi`（searchLog，至少一个条件，邮箱按哈希）、`NotificationBroadcastApi`、SPI `BuyerDirectory`（用户模块实现）
- POLICY_UPDATE：`PolicyUpdateListener`（登记批次）+ `PolicyUpdateJob`（notification.policy-update-dispatch，worker，每分钟）+ `PolicyUpdateService`；表 notification_broadcast；sys_config notification.policy-update.batch-per-minute
- `CouponMailListener`：source = COMPENSATION 的券到期用 COUPON_NOTICE_SERVICE（交易类）；`RefundOfflineMailListener`：退款永久失败 → REFUND_OFFLINE_REQUIRED 邮件 + 站内信（V202612225807）
- 模板 CS_GUEST_REPLY（游客回复，可重投）
- 测试 `domain/ConditionExprTest`；app `notification/application/RemainingFeaturesIntegrationTest`（真实 SMTP → Mailpit）
- UAT E8 / E24（变更 iteration-5 #752、#753）：订单确认邮件的 Paid with 由 `TradeMailListener.paymentBrief` 用 common `PaymentLabels` 拼（PayPal、American Express…）；退款失败运营邮件链接 `/payment/ops?status=FAILED&keyword=<退款单号>`（`RefundFailedMailListener.adminPath`），退款异常不发此邮件
- 模板 BREAK_GLASS_LOGIN（8900，V202612228901；变更 5-#785）：员工应急账号登录通知，由用户模块 `BreakGlassPolicy` sendNow（ADMIN，recipientId 0，requestId 按收件人区分），可重投；模板 BREAK_GLASS_RESET（8901，同一迁移）：重置应急账号凭证的通知（多带操作人 ID），同样 sendNow、可重投

## 平台 SPI N3（变更 platform-spi #556）
- 模板 `AGENT_DAILY_DIGEST`（8920，V202612229394，en-US，TRANSACTIONAL）：每日经营摘要邮件，由 agent 模块 `DailyDigestService` 经 `sendNow` 发送（收件人类型 ADMIN、recipientId = 员工 id、requestId `digest:<业务日>:<员工 id>`）；不经事件映射，变量只有格式化后的数字、样例 offer id、AI 解读与后台链接，不含个人信息

## B2B 步 2–4 · T2 发信选项（变更 b2b-#20）
- `NotificationSendApi.sendNow / sendForEvent(cmd, SendOptions)`：`SendOptions(bizIdentity, locale, replyTo)`，没有选项用 `SendOptions.NONE`，只要身份与语言用 `SendOptions.of(bizIdentity, locale)`；`SendNowCommand` 不变。locale 直接按它选模板，没有 ACTIVE 版本用 en-US，不查 `RecipientResolver`；收件人类型 `B2B_CONTACT` 任何时候都不按 id 解析。replyTo 只能是单个裸邮箱（否则写日志前抛 COMMON_INVALID_ARGUMENT），只对邮件加 `Reply-To`
- 三项随重投载荷加密保存（`SyncRetryPayloads.Plain`，旧载荷没有这些字段照常可读）；语言以首次占位为准（发送日志 template_locale）；事件补投时监听器要传同样的选项。`B2B_LOGIN_LINK` 不重投（令牌 30 分钟），要用 `sendNow` 发：`sendForEvent` 的补投不看这份名单
- 模板 8946–8949（V202612229507，b2b-#39）：`B2B_EMAIL_CHANGED`（给旧地址，无变量、不含新地址）、`B2B_EMAIL_VERIFY`（verifyUrl，给新地址），en-US 与 zh-CN，b2b 的事件监听器用 `sendForEvent` 发；加 B2B 模板要登记进 `NotificationRetryIntegrationTest#everyB2bTemplateHasTheAgreedVariablesAndCanBeSent`
- 模板 8930–8940（V202612229462，变量约定在迁移头）：采购商 B2B_INQUIRY_CONFIRM、B2B_LOGIN_LINK、B2B_QUOTE_SENT、B2B_CHAT_REPLY_OFFLINE（en-US、zh-CN）；员工 B2B_STAFF_NEW_OPPORTUNITY、B2B_STAFF_FOLLOW_DUE、B2B_STAFF_MESSAGE_PENDING（OPS，中文放 en-US 行）。代码直接发，没有事件映射
- 测试 `application/SendOptionsTest`；app `NotificationRetryIntegrationTest`（真实 application.yml 的两个身份、重投、全部模板）

## 中国站 C2-1（变更 cn-#27）
- `ChannelDeliverer.Delivery` 末尾加 `templateCode`、`variables`（保留 11 参构造器）；`ExternalChannelDeliverer` 只在短信时把变量交给 channel-messaging（邮件变量里可能有链接令牌，不外传）
- 模板 9630、9631（V202612229630）：`AUTH_OTP` / `SMS`（en-US、zh-CN，变量 `code`）
- 小程序对接（C5-3，cn-#56）：`InboxApi` 加带 `category` 的 `list` / `unreadCount`（取值 `InboxApi.CATEGORIES`，null 不筛选，不认识的抛 COMMON_INVALID_ARGUMENT）与 `get(recipientType, recipientId, messageId)`（`InboxMapper.findOwned` 带收件人条件，不改已读）。
- 站内信中文（cn-#57）：选模板语言 `NotificationSendService.pickLocale`（收件人语言 → 站点语言 `siteLocale()`（中国站 zh-CN）→ en-US）；通知变量里代码生成的文字一律经 `application/NoticeText`（按站点语言；金额按金额币种加符号），**新监听器不要再写英文字面量或 “$”**；INBOX 模板 zh-CN 版本 9640–9656（V202612229806），**新增 INBOX 模板要同时加 zh-CN 版本**（中国站 `CnSiteIntegrationTest#inboxMessagesUseChineseTemplatesOnTheChinaSite` 检查）。测试 `application/NoticeTextTest`
- `application/ShipDeadlineMailListener`：ShipDeadlineAlert → 运营邮件 SHIP_DEADLINE_ALERT（映射与模板 9690，V202612229998；中文放 en-US 行；cn-#166）
