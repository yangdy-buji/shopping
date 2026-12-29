# channel-payment — 支付渠道（Stripe、PayPal）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
支付渠道（Stripe、PayPal）。详见设计分页：08-支付；专题 01-系统交互。

## 包结构
- `com.yuanyuan.channel.payment.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.channel.payment` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.channel.payment.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 2 切片 0 契约（实现随切片 3：Stripe 卡、Apple Pay、Google Pay，开发期 stripe-mock）。设计：08-支付“渠道扩展：Provider SPI”“领域模型与 Provider SPI”“Stripe 对接映射”；专题 01-系统交互 §2；`docs/design-changes/iteration-2.md` #18、#19。
- `ChannelPaymentApi`（只被 payment 调用）：`createPayment`（幂等键 txnNo，transfer_group = 父单号，显式限定支付方式：allowed_payment_method_types = card，变更 #61）、`inspectPaymentMethod`（取卡指纹等，不扣款）、`confirmPayment`（ConfirmationToken 服务端确认）、`queryPayment`、`cancelPayment`、`refund`（幂等键 attemptNo）、`queryRefund`、`listEvents`（补拉，只返回不发布）
- `PaymentWebhookApi.receive(provider, headers, body)`（只被 web-hook 调用）：验签 → 写 payment_webhook_inbox（去重）→ 同事务发布 `ChannelPaymentEvent` → 返回 `WebhookAck`
- 枚举：`PaymentMethodType`、`ChannelStatus`、`FailReason`、`RefundChannelStatus`、`StandardEventType`、`SetupFutureUsage`、`CaptureMode`（payment.api 另有自己的同名枚举，payment 映射，调用方不接触渠道类型）
- `ChannelPaymentError`（CHANNEL_PAYMENT_*）
- 事件：`com.yuanyuan.events.channel.payment.ChannelPaymentEvent`（payment 唯一消费方；不带原始负载）
- 后续：拒付查询、对账文件、代扣、Connect 转账

## 实现（迭代 2 切片 3）
- `domain.PaymentProvider`（SPI）；`infrastructure.StripePaymentProvider` 是唯一依赖 Stripe SDK 的类（stripe-java 34.0.0，ArchUnit 守护“Stripe SDK 只在 channel.payment.infrastructure”）：请求用 SDK，响应读原始 JSON（`StripeJson`，事件 api_version 与 SDK 不一致也能解析）
- 配置 `shop.channel.stripe.*`：base-url（dev / 测试为 stripe-mock，生产 api.stripe.com）、api-key、webhook-secret、超时（连接 3 秒 / 读取 10 秒）、SDK 网络重试 1 次；密钥为空不影响启动（调用报 CHANNEL_PAYMENT_UNAVAILABLE，webhook 一律拒绝）
- PaymentIntent：allowed_payment_method_types = [card]，钱包按 card.wallet.type 识别（变更 #61）；幂等键：创建 txnNo、确认 txnNo + 令牌哈希、退款 attemptNo
- `application.PaymentWebhookService`（PaymentWebhookApi）：验签（容忍 300 秒）→ payment_webhook_inbox（原文 AES-GCM 密文，(provider, channel_event_id) 唯一）→ 同事务发布 ChannelPaymentEvent；返回 PUBLISHED / DUPLICATE / IGNORED
- 测试：`StripeJsonTest`（映射）、`StripePaymentProviderTest`（自签样本验签、错误翻译）；stripe-mock 端到端在 app 的 `PaymentFlowIntegrationTest`

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-payment）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取

## 迭代 4 切片 2（变更 iteration-4 #40）
- `StripeJson`：拒付事件解析状态原文、原因、`evidence_details.due_by`、展开的 `balance_transactions`（金额与费用带符号）；早期欺诈预警解析预警号与 fraud_type；`disputeResult`
- `StripePaymentProvider`：`queryDispute`（GET /v1/disputes/{id}）、`submitDisputeEvidence`（POST /v1/disputes/{id}，只传文本证据字段白名单，submit 标志，Idempotency-Key = 提交记录号）、`acceptDispute`（POST /v1/disputes/{id}/close）；stripe-mock 下的调用形态由 app `DisputeChainIntegrationTest#channelDisputeCallsMatchStripeMock` 验证
- `ChannelPaymentEvent` / `ChannelEventView` 追加拒付字段（旧构造器保留）

## review-money（2026-11-02）
- `StripePaymentProvider.translate` 改为 switch 模式匹配并在 Javadoc 写明映射与重试语义（InvalidRequest → STATE / TOKEN_INVALID，其余 → UNAVAILABLE），行为不变

## review 跟进 B（2026-11-02，变更 iteration-4 #184、#187）
- 错误码追加：`CHANNEL_PAYMENT_ALREADY_REFUNDED`（charge_already_refunded，原映射 STATE）、`CHANNEL_PAYMENT_AUTH_FAILED`（401 / 403）、`CHANNEL_PAYMENT_RATE_LIMITED`（429），后两者类别 UNAVAILABLE
- 指标：`shop_payment_channel_errors_total{provider, kind}`（auth / rate_limited / unavailable）、`shop_payment_event_backfill_truncated_total`（listEvents 超过 `MAX_EVENT_PAGES` 50 页截断，同时记 error 日志）；MeterRegistry 由 `PaymentChannelConfiguration` 传入（可为空）
- 测试：`StripePaymentProviderTest#translatesAlreadyRefundedAuthAndRateLimit`、`#countsChannelErrorsByKind`

## 一期收尾 · 切片 P（变更 iteration-4 #363–#366）
- `ChannelPaymentApi` 追加 default `fetchSettlement`（`SettlementBatchView` / `SettlementLineView`）、`ensureCustomer`、`detachPaymentMethod`；`ChannelPaymentQueryResult` 追加 `fee`、`channelCustomerId`（旧构造器保留）；`ChannelConfirmCommand.confirmationToken` 为空表示用已保存的卡直接确认（幂等键 txnNo:saved）
- `StripePaymentProvider`：Balance Transactions 按 UTC 日 created 翻页（expand data.source，超过 100 页报错）、Customer 创建（只带 metadata payer_ref，不传个人信息）、PaymentMethod detach（已解除视为成功）；queryPayment 展开 latest_charge.balance_transaction
- `StripeJson.settlementLine`（reporting_category → CHARGE / REFUND / DISPUTE / PAYOUT / ADJUSTMENT）；录制样例 `src/test/resources/stripe/balance_transactions_2026-11-20.json`，测试 `StripeJsonTest#settlementLinesFromRecordedBalanceTransactions`、`#queryResultReadsFeeAndCustomer`

## 迭代 5 切片 5E：PayPal 直连（变更 iteration-5 #100–#117）
- `infrastructure.PayPalPaymentProvider`（code = paypal）：唯一调用 PayPal REST 的类，不用 SDK（RestClient + 原始 JSON `PayPalJson`）；OAuth2 client_credentials token 缓存到过期前 5 分钟、401 刷新重试一次；幂等头 PayPal-Request-Id（建单 requestId、capture txnNo、退款 attemptNo）；next 链接只取路径按配置的 base URL 请求
- 钱包订单：`ChannelPaymentApi.createWalletOrder` / `queryWalletOrder`（`WalletOrderCommand` / `WalletOrderView`：已批准、金额、custom_id 绑定、approveUrl、付款人身份 fingerprint = "paypal:" + payer id，不读姓名与邮箱）；`inspect` 取已批准订单的付款人；`confirm` = capture（INSTRUMENT_DECLINED 等返回 FAILED，ORDER_ALREADY_CAPTURED 按查询结果）；`cancelPayment` 未扣款视为已作废、已扣款抛 STATE
- 退款按 capture（`ChannelRefundCommand.channelChargeId`，旧构造器保留）；渠道明确拒绝的 422 返回 FAILED + issue（REFUND_TIME_LIMIT_EXCEEDED 等），CAPTURE_FULLY_REFUNDED → ALREADY_REFUNDED；错误翻译 401 / 403 → AUTH_FAILED、429 → RATE_LIMITED、404 → TOKEN_INVALID、其余 4xx → STATE、5xx / IO → UNAVAILABLE，指标同 Stripe（provider = paypal）
- webhook：`shop.channel.paypal.webhook-verification` = api（缺省，verify-webhook-signature，原始请求体逐字节拼入）| cert（`PayPalWebhookVerifier`：https + 主机白名单 + JDK 信任链 + 主题 paypal.com + SHA256withRSA，证书按 URL 缓存）；webhook id 为空一律拒绝
- 事件与争议映射见 `PayPalJson`（争议状态归一为 Stripe 同口径词汇：INQUIRY → warning_*，正式阶段 needs_response / under_review，结案 won / lost）；`fetchSettlement` = Transaction Search（事件码映射、fee 符号翻转、只取状态 S、争议明细 ADJUSTMENT）；queryDispute / acceptDispute（accept-claim）/ submitDisputeEvidence（provide-evidence multipart）
- `ChannelPaymentApi` 追加 default `isReady(provider)`（密钥齐全，路由据此过滤）与 `clientConfig(provider)`（PayPal 为 clientId、environment）；`PaymentProvider` 追加 default `ready`、`clientConfig`、`createWalletOrder`、`queryWalletOrder`；Stripe 的 ready = api key 非空
- 配置 `shop.channel.paypal.*`（`PayPalProperties`）；依赖追加 spring-boot-starter-restclient
- 测试：`PayPalJsonTest`（映射）、`PayPalPaymentProviderTest`（JDK HttpServer 桩：请求形态、token 刷新、拒绝与错误翻译、原文拼入验签、补拉翻页、Transaction Search 翻页；cert 模式用 keytool 运行时生成的自签证书）；paypal-mock 端到端在 app `PayPalFlowIntegrationTest`

## 验收修复 B（变更 iteration-5 #320–#349）
- `application/WebhookInboxRetentionJob`（worker，channel-payment.webhook-inbox-retention）：payment_webhook_inbox 满 90 天删除；依赖追加 shedlock-spring

## 非功能收尾 N（变更 iteration-5 #450、#452）
- `infrastructure.ChannelCircuitBreakingPaymentProvider`：Stripe、PayPal 各一个熔断（common `ChannelCircuitBreaker`，配置 `shop.channel.breaker.*`）。经过：createPayment、inspect、confirm、refund、createWalletOrder、queryWalletOrder、ensureCustomer；不经过：查询与补拉类补偿、对账、拒付操作、cancel、detach、webhook（含 PayPal 验签）。打开抛 CHANNEL_PAYMENT_UNAVAILABLE（`.circuitOpen`），不要新增错误码：RefundEngine 按 TRANSIENT 集合判定可重发
- 计入失败：UNAVAILABLE、RATE_LIMITED、AUTH_FAILED；没配密钥（`ready()` 为假）不经过熔断
- `ChannelPaymentApi.isAccepting`：只读熔断状态，`ChannelRouter.route` 与 `CheckoutPaymentService.confirm` 写本地状态前看；不要并入 `isReady`（收银台会让支付方式忽隐忽现）。半开名额已满时仍可能被挡：挡下的异常带 details `notSent`（`ChannelPaymentError.notSent`），确认路径据此撤回提交
- Stripe 2xx 空响应：SDK 反序列化得到 null 后 NPE，`call` 与 `confirm` 捕获翻译为 UNAVAILABLE（结果未知，走补偿）
- 测试 `StripeChannelStubTest`（JDK HttpServer）、`PayPalPaymentProviderTest` 熔断用例

## 验证修复（变更 iteration-5 #591）
- JDK HttpClient 指定 `HTTP_1_1`：dev / 测试指向明文模拟服务，默认 HTTP_2 会发 h2c 升级（模拟服务目前忽略升级头，Next.js 这类服务会断连，见 web-buyer #590）

## 平台 SPI 计划 M5：支付迁成接入包（设计变更 platform-spi #840–#851）
- 渠道实现不在本模块了：新实现是两个接入包 `plugins/shop-plugin-payment-stripe`、`plugins/shop-plugin-payment-paypal`（契约 `spi/shop-spi-payment`），旧实现曾搬到 `channel/channel-payment-legacy`，已由 MC 删除（见下节）。本模块不依赖 stripe-java 与 RestClient；上面各节提到的 `infrastructure.Stripe*` / `PayPal*` 类现在只在两个接入包里。
- 本模块是平台侧编排层：`application.PaymentProviderRegistry`（MC 前名为 `PaymentCutoverRouter`，按 code 取 `PaymentSpiAdapter`）、`PaymentSpiAdapter`（经 `SpiInvoker` 调包、模型互转、凭证不齐时调用前报 UNAVAILABLE、补拉截断与渠道错误指标在这里打）、`PaymentErrorTranslator`（`SpiException` → 现有错误码，先判 notSent）、`PaymentConnectionResolver`（站点身份 `shop.biz.site-identity`、身份允许的提供方、连接）。收件箱、保留期任务仍在这里。
- 对外接口只加不改：`PaymentWebhookApi.receive(provider, connectionId, headers, body)`（统一入口 `/webhooks/payment/{code}/{connectionId}`）；`domain.PaymentProvider.parseWebhook(connectionId, …)` 缺省忽略连接。
- 身份允许的提供方过滤在 `isReady` 里（M5-2）；连接写在 `shop.biz.connections`（`stripe-vsmall`、`paypal-vsmall`，凭证引用读旧配置的同一属性），见 `application.yml`。
- 测试：`PaymentErrorTranslatorTest`、`WebhookInboxRetentionJobTest`；app `com.yuanyuan.spi.payment` 下的接入包集成测试（MC 前在 `com.yuanyuan.spi.cutover`）。
- 接入包异常的处理见 `docs/runbook/incidents.md`「支付接入包异常」（MC 起没有一键切回）。
- 连接落单（PR ②，#852–#855）：表 `payment_connection_binding`（本模块，`infrastructure.PaymentConnectionBindingMapper`、`application.PaymentConnectionBindings`）记渠道对象 → 连接；新建支付 / 钱包订单 / Customer 按站点身份的配置选连接后写绑定并在结果里返回 `connectionId`，之后的确认、查询、取消、退款、拒付按绑定定连接（退款回到原连接，不按当前身份配置重新路由），查不到用默认连接；对账与补拉逐个连接调用。`ChannelPaymentApi.connectionOf` 给 payment 写单据副本。开关迁移 `V202612229309` 预置为 1。

## 平台 SPI 计划 MC：删除旧实现（设计变更 platform-spi #891–#896，2026-11-21 用户决定提前）
- 删除模块 `channel/channel-payment-legacy`（stripe-java 不再在平台 classpath 上）、`domain.LegacyImpl`、`application.PaymentCutoverConsistencyCheck`；`PaymentCutoverRouter` 改为 `PaymentProviderRegistry`（不读开关，只剩接入包；启动时仍为 stripe、paypal 建运行时熔断）。
- 开关 `spi.cutover.payment`：迁移 `V202612229406` 只把说明改为已停用，行保留、enabled 保持 1（回退到 MC 之前的镜像时仍走接入包），代码不再读取。
- `domain.PaymentProvider` 保留为模块内部端口（唯一实现 `PaymentSpiAdapter`）；配置 `shop.channel.stripe.*`、`shop.channel.paypal.*`、`shop.channel.breaker.*` 保留（连接的取值来源与运行时熔断配置）；旧 webhook 路径 `/webhooks/stripe`、`/webhooks/paypal` 仍是默认连接的别名（W5-9）。


## 支付契约 1.1（中国站 C3-1a，变更 cn-#29）
- `PaymentMethodType`、`ChannelPaymentApi.FrontAction.Type` 与契约同序加值（`enumsAligned` 守护）；`ChannelCreatePaymentCommand` 末尾加 `payerOpenId`、`clientType`（12 参构造器保留，`toString` 掩码 openid），`PaymentSpiMappings.create` 透传

## 中国站 C3-2（变更 cn-#32）
- 契约 `ParsedWebhook.ackBody` → 领域 `PaymentProvider.ParsedWebhook.ackBody` → `PaymentWebhookApi.WebhookAck.responseBody`（3 参构造器都保留）；`PaymentWebhookService` 对 PUBLISHED / DUPLICATE / IGNORED 都带上

## 中国站 C3-3d（变更 cn-#36）
- `ChannelPaymentApi.uploadShippingInfo(ShippingUploadCommand)` → `ShippingUploadResult`（outcome 字符串、`done()` / `retryable()`）；`PaymentSpiAdapter` 回到渠道支付号所属连接，包没有端口时 REJECTED（UNSUPPORTED）；`PaymentSpiMappings.shippingInfo`

## 商家收款账户与转账（变更 iteration-5 #1068）
- `ChannelPaymentApi` 加开户、开户链接、查账户、转账、撤回与 `supportsSellerPayout`；账户与转账绑定所属连接（SELLER_ACCOUNT、SELLER_TRANSFER）
