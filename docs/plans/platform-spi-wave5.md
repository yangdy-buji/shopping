# 波次 5 任务卡：渠道迁移（消息、客服工具、物流、税、支付）

> 2026-11-17 总控审定入库。**下面「总控决定」一节优先于本文其余内容**；卡内与之冲突的写法以该节为准。展开自主计划 `docs/plans/platform-spi-master.md`「波次 5：渠道迁移与放权」表格的 M1–M5（AI2、AI3 是上线后的任务，不展开，见文末）。
> 格式同主计划波次 1–2 与 `docs/plans/platform-spi-wave3.md`：每张卡六项（目标、前置、改动范围、步骤、验收、不做），另加「规格」「并行与冲突」「待定」三项。
> 现有代码核对基线：`github/main` 的 `7511e12c`（2026-11-17 fetch）。A1 已合并（`spi/shop-spi-base`，PR #43）。A2–A7、R1–R6 在该基线上**都还没有合并**：卡里引用的 `BizIdentityApi`、各表的 `biz_code` 列、`SpiInvoker`、`BizConfigSource` 的实现、`InvocationGuard` 的实现、`plugins/` 工程、`spi/shop-spi-tck` 与 TCK 基类、`SHOP_PLUGINS_DIR`、`spiPlugins` 健康检查项、R6 的包启停，都写「由 Ax / Rx 新增」。开工前以对应任务合并后的实际代码为准，名字不一致就停工上报。
> 规格分页简称：SPI 规范页（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）、支付页（`08-支付.md`）、履约页（`11-履约与物流.md`）、通知页（`12-通知与统计.md`）、客服页（`13-客服.md`）、交易页（`06-交易.md`）、非功能基线（`16-工程与规范/04-非功能与安全基线.md`）。

## 总控决定（2026-11-17，优先于下文）

用户 2026-11-17 的方向：**问题都在上线前解决，上线前动作可以大一些、方便验证；上线后尽量不再改动，只小步走。** 据此：

| 待定 | 决定 |
|---|---|
| W5-1 SDK 移出与切回开关 | **不把清理留到上线后。** M1–M4 不保留旧实现、不建 `*-legacy` 模块：直接替换，靠单测、集成测试、dev 演示与 staging 运行验证；上线前出问题就回退 PR 或热修。只有 M5 支付保留旧实现（`channel/channel-payment-legacy` + 开关 `spi.cutover.payment`），用于 staging 那一周的对比与回退；**清理任务 MC 提前到上线前**：staging 运行无异常后删除 legacy 模块与开关，在 12/18 冻结前合并，合并后验「依赖树里 stripe-java / JavaMail 为 0」。主计划里程碑「平台 classpath 上不再有渠道 SDK」口径不变，在冻结前达成。主计划 M5 原写的「保留切回开关直到上线后稳定两周」作废。**2026-11-21 用户决定**：系统未上线、风险可控，MC 不再等 staging 跑满一周（原 12/11–12/17），立即执行；依据是 M5 自 11-18 起在 dev 走新实现（`spi.cutover.payment` = 1），dev `fc5d320` 上 `payment_flows.py` 54 / 54、`gap_flows.py` 75 / 75、`reverse_flows.py` 46 / 46。上线前出问题用回退 PR 或热修，与 M1–M4 一致。MC 已完成（PR #{{MCPR}}，platform-spi #891–#896）。 |
| W5-2 按方法熔断、只读熔断状态、`.connection()` | 采纳方案 A，已补进主计划 R1 卡。 |
| W5-3 `CredentialAccessor` / `TokenCache` | 采纳推荐，已补进主计划 R1 卡。 |
| W5-4 集成测试拿包目录 | 采纳推荐，已补进主计划 R2 卡。 |
| W5-5 新旧接口同名 | 采纳推荐的新名字。M1–M4 不留旧实现，旧接口若仍被测试替身使用就保留为门面接口（签名不变），否则删除。 |
| W5-6 调用点范围 | 采纳：渠道模块内部改为经 `SpiInvoker`，领域模块调用的门面签名不变。 |
| W5-7 开关默认值 | M1–M4 无开关。`spi.cutover.payment` 默认走新实现（=1），MC 时删除（2026-11-21 MC：代码不再读取；行保留、enabled 保持 1 并标已停用，见 platform-spi #893）。 |
| W5-8 排期 | 用户确认 M5 提前并行：R5 合并后 M5 立即开工，与 M1–M4 并行，目标 12/10 上午合并（赶当天 staging 部署，赶不上手动触发 deploy-staging）。12/8 评估时 M1–M3 赶不上可整项推迟，M5、M4 优先。 |
| W5-9 webhook 新旧路径 | 新旧路径并存；外部后台登记新路径属于上线前配置（随支付、物流正式账号开通一起做，写进 handoff「上线前配置」），旧路径作为别名保留不删（无风险，不留上线后的改动）。 |
| W5-10 业务身份前置 | 采纳。A3 已合并，A4–A6 在 R 泳道前完成。 |
| 各卡待定（M1-1 等） | M1-1：bmf 内置共享白名单已要求收窄（不共享 jakarta.mail / javax.mail / org.eclipse.angus），随 B 泳道发布。其余各卡待定按卡内推荐执行，执行者开工时复核。 |

## 波次 5 总览

### 先说结论：五处与主计划写法不一致，影响卡的写法

1. **消息渠道里没有 SES SDK，也没有 Twilio。** `channel/channel-messaging` 只有 `SmtpEmailProvider`：生产用 SES 的 SMTP 端点，dev 用 Mailpit；短信路由为空（`SMS_PROVIDER` 缺省为空，发短信报 `CHANNEL_MESSAGING_NO_PROVIDER`）。所以 M1 的接入包是 `shop-plugin-messaging-smtp`，要移出平台 classpath 的是 JavaMail（`spring-boot-starter-mail`、`org.eclipse.angus:angus-mail`、`jakarta.mail-api`）。Twilio 没有账号，写在「不做」里。
2. **只有支付带了真正的第三方 SDK。** 要移出的只有 `com.stripe:stripe-java:34.0.0`。EasyPost、Stripe Tax、PayPal 都是 Spring `RestClient` 加 Jackson 的手写客户端；这两个库平台其他地方也在用，不会移出。所以这三处的「移出」验收改成类级检查：适配器类不在平台 jar 里，只在包目录里。
3. **生产环境没有「迁移前」的镜像可以回滚。** 波次 5 在 12/11 前合并，12/18 冻结，1/4 上线：生产的第一个镜像就已经包含迁移。所以回退不能靠回滚镜像，只能靠代码里的切换开关。每张卡都保留旧实现，用开关一键切回；旧实现在上线后稳定两周再删（清理任务 MC，上线后做，见文末）。（已被「总控决定」W5-1 取代；MC 于 2026-11-21 完成。）
4. **保留旧实现与「平台 classpath 不再有渠道 SDK」在清理前互相矛盾。** 旧的 `StripePaymentProvider` 依赖 stripe-java，旧的 `SmtpEmailProvider` 依赖 JavaMail。本波次把旧实现单独放进 `channel/channel-<能力>-legacy` 模块，验收分两段：合并时验「SDK 只经 `*-legacy` 一条路径进入平台」，清理 MC 时验「依赖树里为 0」。这改变了主计划里程碑的验收口径，列为待定 W5-1。
5. **「调用点改为经 SpiInvoker」指的是渠道模块内部，不是各领域模块。** 领域模块对渠道的调用面保持签名不变：`MessageDispatcher`、`SupportToolApi`、`ChannelLogisticsApi`、`AddressVerifier`、`channel.tax.api.TaxProvider`、`ChannelPaymentApi`。渠道模块退成平台侧的编排层：收件箱表、外呼日志、税务交易表、保留期任务、熔断状态查询都留在这一层。只把「真正调外部系统」的那一层换成经 `SpiInvoker` 调用接入包，做法同 R3 保留 `ExtensionExecutor` 门面。这样做的原因是：12 个 app 集成测试注册了 `implements ChannelProvider` 的捕获替身，`TradeTestDoubles.StubTax` 实现 `channel.tax.api.TaxProvider`，`ChannelPaymentOverrides` 包装 `ChannelPaymentApi`，`modules/payment` 有 11 个单测用 Mockito 打桩 `ChannelPaymentApi`。动这些签名就守不住「不改断言」。列为待定 W5-6。

### 现状盘点（五个渠道模块）

模块都在 `channel/` 下，不在 `modules/` 下。下面所有路径以 `github/main` 为准。

#### channel-messaging（M1）

| 项 | 现状 |
|---|---|
| 对外接口 | `api/MessageDispatcher`（`dispatch(OutboundMessage)`、`routeOf(MessageChannel)`）；`api/ChannelProvider`（SPI：`channel()`、`code()`、`capabilities()`、`send(OutboundMessage) → SendReceipt`）。`ChannelProvider` 放在 api 包，供集成测试注册替身。另有 `OutboundMessage`、`SendReceipt`、`MessageChannel`（EMAIL / SMS / INBOX）、`ChannelTemporaryException`、`MessagingError` |
| 实现 | `application/RoutingMessageDispatcher`、`application/MessagingConfiguration`（收集全部 `ChannelProvider` bean；路由键缺失或指向未注册的提供方时启动失败）；`infrastructure/SmtpEmailProvider`（code `smtp`）、`infrastructure/SmtpFailures`（按 SMTP 返回码分「拒绝」与「临时」） |
| SDK 坐标 | `org.springframework.boot:spring-boot-starter-mail`、`org.eclipse.angus:angus-mail`（传递带入 `jakarta.mail:jakarta.mail-api`、`jakarta.activation`）。仓库里只有本模块引用 JavaMail |
| 熔断 | 无（`ChannelCircuitBreaker` 没有用在消息上） |
| 调用点 | `modules/notification`：`ExternalChannelDeliverer`、`NotificationSendService`、`ChannelDeliverer`、`InboxDeliverer`、`AbandonedCartService`、`PreferenceService`、`SendPolicy`、`NotificationLogService`、`SyncRetryPayloads`。`report` 有依赖声明但不发信（ArchUnit `channelOnlyFrom(messaging, notification, report)`） |
| 配置与开关 | `shop.messaging.routes.email=${MAIL_PROVIDER:smtp}`、`shop.messaging.routes.sms=${SMS_PROVIDER:}`；`shop.messaging.email.from`（`MAIL_FROM`）、`shop.messaging.email.marketing-from`（`MAIL_MARKETING_FROM`）；`spring.mail.*`（`MAIL_HOST`、`MAIL_PORT`、`MAIL_USERNAME`、`MAIL_PASSWORD`、`MAIL_SMTP_AUTH`、`MAIL_STARTTLS`，连接 3 秒、读写 5 秒）。指标 `shop_messaging_send_total{channel, provider, outcome}` |
| 现有测试 | 模块内：`RoutingMessageDispatcherTest`、`SmtpEmailProviderTest`、`SmtpFailuresTest`。app 集成：`NotificationMailpitIntegrationTest`、`NotificationRetryIntegrationTest`（`ScriptedSmtpServer`，验证 SMTP 失败分类）、`RemainingFeaturesIntegrationTest`、`SecuritySelfCheckIntegrationTest`。另有 12 个注册 `CapturingEmail*` 替身（`shop.messaging.routes.email=capture`）的测试：`AccountFlowIntegrationTest`、`AdminContentOpsIntegrationTest`、`BreakGlassIntegrationTest`、`BuyerAssetIntegrationTest`、`ComplaintReportIntegrationTest`、`FulfillmentFlowIntegrationTest`、`NotificationPreferenceIntegrationTest`、`PrivacyRightsIntegrationTest`、`ReviewFlowIntegrationTest`、`RiskIntegrationTest`、`SocialLoginIntegrationTest`、`TradeFlowIntegrationTest`。notification 单测：`NotificationSendServiceTest`、`SendPolicyTest`、`TradeMailRetryTest`、`InboxTest` |
| 演示脚本 | `scripts/demo/iteration-6/mail-templates.py`（到 Mailpit 逐封核对）、`scripts/demo/iteration-6/preferences.py`；四套 E2E 的邮件副作用 |

#### channel-open（M2）

| 项 | 现状 |
|---|---|
| 对外接口 | `api/SupportToolApi`（`verifySidebarRequest`、`fetchTicket`、`updateTicketFields`、`deleteConversation`，第一参数是 provider）；`api/SupportWebhookApi.receive(provider, headers, body)`；`api/HumanVerificationApi`（Turnstile，不在本波次范围）；`api/ChannelOpenError` |
| 实现 | `domain/SupportProvider`（模块内部 SPI：`code()` 为大写 `STUB`、`callsExternal()`、`parseWebhook`、`verifySidebar`、`fetchTicket`、`updateTicketFields`、`deleteConversation`）；`infrastructure/StubSupportProvider`；`domain/SharedSecretSigner`；`application/SupportToolService`（按 provider 路由，写 `support_tool_call_log`）；`application/SupportWebhookService`（写 `open_webhook_inbox`，发布 `ChannelTicketEvent`）；`application/SupportInboxRetentionJob` |
| SDK 坐标 | 无（Jackson、`RestClient` 只给 Turnstile 用） |
| 熔断 | 无 |
| 调用点 | `modules/cs`：`CsIntegrationService`、`CsPrivacyHandler`；`web/web-hook`：`support/SupportWebhookController`（`POST /webhooks/support/{provider}`）。`modules/user/RiskService` 只用 `HumanVerificationApi` |
| 配置与开关 | `shop.channel.support.stub.secret`（`SUPPORT_TOOL_STUB_SECRET`）、`shop.channel.support.stub.tolerance-seconds`（300） |
| 现有测试 | 模块内：`StubSupportProviderTest`、`SharedSecretSignerTest`、`SupportInboxRetentionJobTest`、`TurnstileVerifierTest`。app 集成：`CsFlowIntegrationTest`、`CsAgentsPassportShadowIntegrationTest`、`SecuritySelfCheckIntegrationTest` |
| 演示脚本 | 没有覆盖客服 webhook 的脚本（M2 新增一个，见卡内） |

#### channel-logistics（M3）

| 项 | 现状 |
|---|---|
| 对外接口 | `api/ChannelLogisticsApi`（`quote`、`createShipment`、`voidShipment`、`subscribeTracking`、`queryTracking`、`createHandover`、`fetchLabel`，第一参数是 provider）；`api/AddressVerifier.verify(AddressInput)`；`api/LogisticsWebhookApi.receive`；`api/LogisticsProvider`（模块内 SPI，但放在 api 包）；枚举 `LogisticsCapability`、`StandardTrackStatus`、`VoidStatus`、`NotificationKind`、`ShipmentDirection`；`api/LogisticsError` |
| 实现 | `infrastructure/EasyPostLogisticsProvider`（同时实现 `domain/PurchaseLookup`：`findPurchased`、`downloadLabel`；注入 `CarrierMappingMapper` 读 `carrier_mapping` 表，双向映射承运商码）、`EasyPostCodec`、`EasyPostSignature`、`EasyPostAddressVerifier`、`StubAddressVerifier`、`AddressClassifier`、`LogisticsChannelConfiguration`；`application/ChannelLogisticsService`（写 `logistics_outbound_call`，先登记后购买）、`LogisticsWebhookService`（写 `logistics_webhook_inbox`）、`LogisticsInboxRetentionJob` |
| SDK 坐标 | 无（`spring-boot-starter-restclient`、`spring-boot-starter-jackson`，JDK `HttpClient` 固定 HTTP/1.1） |
| 熔断 | `infrastructure/ChannelCircuitBreakingLogisticsProvider`（渠道名 `easypost`）：只有 `quote`、`createShipment` 经过熔断，打开时抛 `CHANNEL_LOGISTICS_UNAVAILABLE`。`findPurchased`（防止重复购买面单的唯一出路）、`downloadLabel`、作废、轨迹、交接、webhook 都不经过。`EasyPostAddressVerifier` 单独一个熔断（渠道名 `easypost-address`），打开时抛 `CHANNEL_ADDRESS_VERIFY_UNAVAILABLE`，400、404、422 不算故障 |
| 调用点 | `modules/fulfillment`：`LabelPurchaser`、`LabelService`、`VoidService`、`TrackingService`、`ReturnService`、`DeliveryControl`、`SellerShipService`、`WarehouseOps`、`FulfillmentStore`；`modules/user`：`BuyerService`（地址校验）；`web/web-hook`：`logistics/LogisticsWebhookController`（`POST /webhooks/logistics/{provider}`） |
| 配置与开关 | `shop.channel.logistics.address-verifier=${ADDRESS_VERIFIER:stub}`（stub / easypost）；`shop.channel.easypost.{base-url, api-key, webhook-secret, accept-test-events, label-fetch-base-url, connect-timeout, read-timeout, address-connect-timeout, address-read-timeout}`（环境变量 `EASYPOST_BASE_URL`、`EASYPOST_API_KEY`、`EASYPOST_WEBHOOK_SECRET`、`EASYPOST_ACCEPT_TEST_EVENTS`、`EASYPOST_LABEL_FETCH_BASE_URL`） |
| 现有测试 | 模块内：`EasyPostCodecTest`、`EasyPostMockAdapterTest`（用 Testcontainers 构建 `deploy/docker/easypost-mock`）、`EasyPostSignatureTest`、`LogisticsTimeoutTest`、`AddressVerifierTest`、`AddressVerifierBreakerTest`、`LogisticsCircuitBreakerTest`、`LogisticsInboxRetentionJobTest`。app 集成：`FulfillmentFlowIntegrationTest`、`FulfillmentReturnChainIntegrationTest`、`ServiceAppointmentChainIntegrationTest`（这三个用 easypost-mock）、`AftersaleChainIntegrationTest`、`AftersaleFlowIntegrationTest`。fulfillment 单测：`LabelServiceTest`、`VoidServiceTest`、`FulfillmentJobRowsTest`；user 单测：`BuyerAddressZipStateTest` |
| 演示脚本 | `scripts/demo/e2e/reverse_flows.py`、`scripts/demo/e2e/gap_flows.py`（面单：666 oz 固定返回 422）、`scripts/demo/iteration-3.py`（`/_mock/trackers/{运单号}/advance` 自签 webhook 到 `/webhooks/logistics/easypost`）、`scripts/demo/e2e/payment_flows.py`（L05 自动打单）；`scripts/ops/gateway-domain-check.sh` 检查 `/webhooks/logistics/` 路径 |

#### channel-tax（M4）

| 项 | 现状 |
|---|---|
| 对外接口 | `api/TaxProvider`（`quote`、`commit`、`reverse`、`adjust`；只被 trade 调用）；`api/TaxError` |
| 实现 | `application/TaxProviderService`（唯一实现，470 行：按子单调 Stripe Tax、失败时降级为备用税率、写 `tax_transaction` 与 `tax_reversal`、冷却期、州规定费用）；`application/TaxSettings`（读 sys_config，缓存 30 秒）；`domain/FallbackRates`、`FallbackTaxCalculator`、`RegulatoryFees`、`RegulatoryFeeRule`；`infrastructure/StripeTaxClient`（REST）、`StripeApiException`、`TaxChannelConfiguration` |
| SDK 坐标 | 无（`RestClient` 加 Jackson；另依赖 `shop-pricing-core` 的 `Allocator`） |
| 熔断 | `StripeTaxClient.breaker`（渠道名 `stripe-tax`）：`calculate`、`createTransaction`、`createReversal` 经过熔断。打开时抛 `status = 0` 的 `StripeApiException`（`circuit_open`）；`inconsistent_response` 与 4xx 不算故障。另有计价冷却 `tax.stripe.failure-cooldown`（sys_config，缺省 `PT60S`，状态在进程内，只作用于 `quote`） |
| 调用点 | `modules/trade`：`TaxStep`、`GroupTaxes`、`TaxRecalcService`、`AddressChangePlanner`、`AddressChangeRules`、`AddressRefundListener`、`OrderTaxReverseListener`、`OrderDisputeListener`、`OrderFollowUpListener` |
| 配置与开关 | `shop.channel.tax.stripe.{api-key, base-url, timeout, retries}`（`STRIPE_TAX_API_KEY`，缺省取 `STRIPE_API_KEY`；`STRIPE_TAX_BASE_URL`，缺省取 `STRIPE_BASE_URL`；1.5 秒，重试 1 次）；功能开关 `tax.stripe`（`TaxProviderService.STRIPE_FLAG`，dev 默认关闭）；sys_config `tax.fallback.state-rates`、`tax.fallback.zip-rates`、`tax.fallback.freight-taxable-states`、`tax.fallback.nontaxable-tax-codes`、`tax.fallback.enabled`、`tax.regulatory-fee.rules`、`tax.stripe.failure-cooldown`、`tax.registered-states`。属地 PR 11.5% 由 `db/migration/V202612228301__config__tax_fallback_territories.sql` 写进 `tax.fallback.state-rates`（`"PR":"11.50"`，用户 2026-11-13 确认）。指标 `shop_tax_fallback_total{stripe_enabled}` |
| 现有测试 | 模块内：`TaxProviderServiceTest`、`StripeTaxClientTest`（样本在 `src/test/resources/stripe/`）、`TaxCircuitBreakerTest`、`ZipFallbackRatesTest`、`FallbackAndFeesTest`、`TaxFixtures`。app 集成：`TaxPromotionIntegrationTest`（stripe-mock v0.206.0，打开 `tax.stripe`）、`TradeChainIntegrationTest`、`DisputeChainIntegrationTest`、`FulfillmentReturnChainIntegrationTest`、`AdminContentOpsIntegrationTest`（`TradeTestDoubles.StubTax` 实现 `api.TaxProvider`）。trade 单测：`TaxEstimatedNoticeTest`、`AddressChangeRulesTest`、`OrderDisputeListenerTest` |
| 演示脚本 | `scripts/demo/e2e/gap_flows.py` 税务场景：打开 `tax.stripe`，`docker pause` stripe-mock，把 `tax.fallback.enabled` 临时置 false，期望 `CHANNEL_TAX_UNAVAILABLE`；四套 E2E 的计价 |

#### channel-payment（M5）

| 项 | 现状 |
|---|---|
| 对外接口 | `api/ChannelPaymentApi`（404 行）：`createPayment`、`inspectPaymentMethod`、`confirmPayment`、`queryPayment`、`cancelPayment`、`refund`、`queryRefund`、`listEvents`，以及默认方法 `queryDispute`、`submitDisputeEvidence`、`acceptDispute`、`fetchSettlement`、`ensureCustomer`、`detachPaymentMethod`、`isReady`、`isAccepting`、`clientConfig`、`createWalletOrder`、`queryWalletOrder`；`api/PaymentWebhookApi.receive`；`api/ChannelPaymentError`（`UNAVAILABLE`、`PROVIDER_UNKNOWN`、`STATE`、`TOKEN_INVALID`、`WEBHOOK_SIGNATURE_INVALID`、`RATE_LIMITED`、`AUTH_FAILED`、`ALREADY_REFUNDED`，以及 `NOT_SENT_DETAIL` / `notSent()`）；枚举 `PaymentMethodType`、`ChannelStatus`、`FailReason`、`RefundChannelStatus`、`StandardEventType`、`SetupFutureUsage`、`CaptureMode` |
| 实现 | `domain/PaymentProvider`（胖接口，18 个方法）；`application/ChannelPaymentService`（`Map<code, PaymentProvider>`）、`PaymentWebhookService`（写 `payment_webhook_inbox`）、`WebhookInboxRetentionJob`；`infrastructure/StripePaymentProvider`、`StripeJson`、`StripeProperties`、`PayPalPaymentProvider`（645 行，OAuth token 缓存在内存，提前 5 分钟刷新）、`PayPalJson`、`PayPalProperties`、`PayPalWebhookVerifier`（api / cert 两种验签方式）、`PaymentChannelConfiguration`、`ChannelCircuitBreakingPaymentProvider`、`WebhookInboxMapper` |
| SDK 坐标 | `com.stripe:stripe-java:34.0.0`（版本在根 `pom.xml` 的 `stripe-java.version`）。PayPal 无 SDK |
| 熔断 | `ChannelCircuitBreakingPaymentProvider`，渠道名 `stripe` 与 `paypal` 各一个。经过熔断的方法：`createPayment`、`inspect`、`confirm`、`refund`、`createWalletOrder`、`queryWalletOrder`、`ensureCustomer`。不经过：查询与补拉类补偿、对账、拒付、`cancel`、`detach`、webhook。打开时抛 `CHANNEL_PAYMENT_UNAVAILABLE`（文案变体 `circuitOpen`，details 带 `notSent=true`）。计入故障的只有 `UNAVAILABLE`、`RATE_LIMITED`、`AUTH_FAILED`；未配密钥（`ready()` 为假）时不经过熔断 |
| 调用点 | `modules/payment`：`ChannelRouter`、`CheckoutPaymentService`、`PaymentApiService`、`PaymentResultProcessor`、`PaymentCompensation`、`PayCloseService`、`PostPaymentService`、`RefundEngine`、`RefundExceptionService`、`DisputeProcessor`、`DisputeAdminService`、`ReconcileService`、`SavedMethodService`、`PaymentPrivacyHandler`、`ChannelEventProcessor`、`PaymentMappings`；`web/web-hook`：`payment/StripeWebhookController`（`POST /webhooks/stripe`）、`payment/PayPalWebhookController`（`POST /webhooks/paypal`）。路由表 `provider_route`（`ChannelRouter` 按支付方式、币种、金额、灰度选 provider） |
| 配置与开关 | `shop.channel.stripe.{base-url, api-key, webhook-secret, connect-timeout-ms, read-timeout-ms, max-network-retries, webhook-tolerance-seconds, return-url}`（`STRIPE_BASE_URL`、`STRIPE_API_KEY`、`STRIPE_WEBHOOK_SECRET`、`STRIPE_RETURN_URL`）；`shop.channel.paypal.{base-url, client-id, client-secret, webhook-id, webhook-verification, cert-hosts, cert-trust-pem, environment, brand-name, connect-timeout-ms, read-timeout-ms}`（`PAYPAL_*`）；功能开关 `payment.reconcile`、`payment.reconcile.paypal`。指标 `shop_payment_channel_errors_total{provider, kind}`、`shop_payment_event_backfill_truncated_total`（在 `StripePaymentProvider` 与 `PayPalPaymentProvider` 里打点） |
| 单据上的 provider | `pay_transaction.provider`（唯一键 `(provider, channel_payment_id)`）、`refund_order.provider`、`channel_event.provider`、`pay_flow.provider`、`pay_dispute.provider`、`saved_payment_method.provider`、`pay_customer.provider`、`settlement_batch`（唯一键 `(provider, settle_date)`）。**都没有连接 id** |
| 现有测试 | 模块内：`StripeJsonTest`、`StripePaymentProviderTest`、`StripeChannelStubTest`（JDK HttpServer，含熔断用例）、`PayPalJsonTest`、`PayPalPaymentProviderTest`、`WebhookInboxRetentionJobTest`。app 集成：`PaymentFlowIntegrationTest`、`PayPalFlowIntegrationTest`、`DisputeChainIntegrationTest`（含 `channelDisputeCallsMatchStripeMock`）、`TradeChainIntegrationTest`、`AftersaleChainIntegrationTest`、`FulfillmentReturnChainIntegrationTest`、`ServiceAppointmentChainIntegrationTest`、`VirtualGoodsChainIntegrationTest`、`PrivacyRightsIntegrationTest`（以上用 stripe-mock，`ChannelPaymentOverrides` 以 `@Primary` 包装 `ChannelPaymentApi`）。payment 单测：`ChannelRouterTest`、`DisputeServicesTest`、`PaymentCompensationTest`、`PaymentMappingsTest`、`PaymentPrivacyHandlerTest`、`PaymentResultProcessorTest`、`ReconcileJobTest`、`ReconcileServiceTest`、`RefundEngineTest`、`SavedMethodServiceTest`、`ZeroSettleTest` |
| 演示脚本 | `scripts/demo/e2e/payment_flows.py`（PayPal 模拟服务加故障注入，dev 最近 54 / 54）、`scripts/demo/iteration-5/paypal.py`、`scripts/demo/iteration-2.py`、`scripts/demo/iteration-3.py`（stripe-mock 自签 webhook 到 `/webhooks/stripe`）、`scripts/demo/e2e/reverse_flows.py`、`scripts/demo/e2e/gap_flows.py`、`scripts/demo/e2e/oversell.py`。真实 Stripe 测试环境复演见 `docs/runbook/stripe-test-mode.md`（待 P0 外部条件：Stripe 测试 key） |

#### 横向现状

- 熔断工具：`common/src/main/java/com/yuanyuan/common/resilience/ChannelCircuitBreaker.java`（Resilience4j 时间窗）。配置键 `shop.channel.breaker.*` 与 `shop.channel.breaker.<渠道>.*`，紧急关闭用 `CHANNEL_BREAKER_ENABLED=false`。指标 `shop_channel_breaker_state{channel}`、`shop_channel_breaker_rejected_total{channel}`。这些指标被 `deploy/docker/grafana/provisioning/alerting/shop-alert-rules.yaml`、`deploy/docker/grafana/dashboards/trade-health.json`、`scripts/test_check_alert_rules.py`、`docs/runbook/alerting.md`、`docs/runbook/incidents.md`（「渠道熔断打开」一节）引用。
- 架构规则：`app/src/test/java/com/yuanyuan/ArchitectureRules.java`。第 59–63 行 `channelOnlyFrom(...)` 规定每个渠道模块只能被哪些模块调用；第 90–95 行规定「Stripe SDK 只在 channel-payment 的 infrastructure 使用」。
- 本地模拟服务：`compose.yaml` 里的 `stripe-mock`（`stripe/stripe-mock:v0.206.0`，12111）、`easypost-mock`（`deploy/docker/easypost-mock`，12112）、`paypal-mock`（`deploy/docker/paypal-mock`，12113）、`mailpit`（`axllent/mailpit:v1.31.6`）。
- dev 最近的演示基线（`docs/handoff-archive/2026-11.md`「2026-11-12 全量 E2E 与修复」，dev `957a338` / `63759a3`）：`gap_flows.py` 75 / 75、`reverse_flows.py` 46 / 46、`payment_flows.py` 54 / 54、`oversell.py` 8 / 8。本波次「结果不变」都以这四个数为准。运行要点见记忆「E2E 脚本运行要点」：加 `--fast-label`；OTP 每 IP 每小时 20 次，`oversell.py` 要错开一小时。
- bmf 类加载（B2 已合并，bmf `97b8c15`）：`PluginClassLoader.BUILT_IN_SHARED_PACKAGES` 包含 `jakarta` 与 `javax`；`PluginRepackager` 默认不把 `jakarta.*` 与 `javax.*` 的 groupId 打进 `lib/`。M1 的 JavaMail 会撞上这一点，见待定 M1-1。

### 依赖与前置调整

```text
R5（TCK 基类、包依赖门禁）、R2（plugins/ 工程与镜像）、R1（SpiInvoker、配置源、InvocationGuard）
  │
  ├─ M1 消息 ───────────────────────────────┐   （与 M2 并行）
  └─ M2 客服工具 ─▶ M3 物流 ─▶ M4 税 ─▶ M5 支付  （合并顺序串行；M5 的编码可以提前并行，见派工）
```

与主计划表格相比的前置调整（理由见待定 W5-10）：

- M1 增加条件前置 **bmf 1.2.1 补丁**（跨仓库，B 泳道）：仅当总控对待定 M1-1 选方案 A 时需要。补丁未合并时 M1 仍可合并，只是「清理后 JavaMail 计数为 0」那一条暂不检查。

- 全部卡增加前置 **R1、R2**：主计划只写了 R5，但调用经过 `SpiInvoker`（R1），产物要放进 `plugins/` 并打进镜像（R2）。R5 依赖 R2，R2 依赖 R1，实际上已经隐含，这里写明。
- 全部卡增加前置 **A2**（`BizIdentityApi`）：SPI 规范页要求「业务身份必传」。
- M2 增加 **A6**（`cs_case.biz_code`），M3 增加 **A5**（`fulfillment_order` 等单据上的 `biz_code`），M4 增加 **A3**（`trade_order.biz_code`），M5 增加 **A4**（`pay_order` / `refund_order.biz_code`）。各卡调 `SpiInvoker` 时，业务身份从这些列取。

主计划里 M3 依赖 M2、M4 依赖 M3，这是排合并顺序（避免同时改 `application.yml` 的 `shop.biz` 段和 `plugins/pom.xml`），代码上没有依赖。某张卡被推迟时，后面的卡仍可合并，见下面的「12/8 评估点」。

### 全波次共同约定

- **编号段**：迁移 `V2026122297xx`，设计变更 #800–#899（`docs/design-changes/platform-spi.md`）。卡内已分配到具体文件名与编号，执行时不改号。

  | 卡 | 迁移脚本 | 设计变更 |
  |---|---|---|
  | M1 | `V202612229701__config__spi_cutover_messaging.sql` | #800–#809 |
  | M2 | `V202612229711__config__spi_cutover_support.sql` | #810–#819 |
  | M3 | `V202612229721__config__spi_cutover_logistics.sql` | #820–#829 |
  | M4 | `V202612229731__config__spi_cutover_tax.sql` | #830–#839 |
  | M5 | `V202612229741__payment__connection_id.sql`、`V202612229742__channel-payment__payment_connection_binding.sql`、`V202612229743__config__spi_cutover_payment.sql` | #840–#859 |

- **契约模块**：`spi/shop-spi-<能力>`，包 `com.yuanyuan.spi.<能力>`，只依赖 `shop-spi-base`（Maven Enforcer 规则沿用 A1 的 `spi-base-pure` 写法）。注解 `@SpiContract(capability, version = "1.0")`。能力用 `enum <能力>Capability`，名称写进 `ProviderDescriptor.capabilities`。写操作带平台生成的幂等键。返回值用密封类型表达已受理、被拒绝等结果；临时故障、限流、鉴权失败、结果未知用 `SpiException.Kind` 表达。方法签名风格（是否以 `CallContext` 作首参）以 R1 合并后的 `SpiInvoker` 为准；波次 3 的 K2 用的是首参 `CallContext`，本波次照此写。
- **契约命名**：新契约不与仍保留的旧接口同名（理由见待定 W5-5）。依次为：`MessagingProvider`、`SupportToolProvider`、`ShippingProvider`、`TaxEngineProvider`。支付沿用规范页示例里的 `com.yuanyuan.spi.payment.PaymentProvider`，旧的 `channel.payment.domain.PaymentProvider` 只剩适配器一处用全名引用。
- **接入包**：`plugins/shop-plugin-<能力>-<code>`，包 `com.yuanyuan.plugin.<能力>.<code>`。产物目录 `target/plugin/<能力>-<code>-<版本>/`（R2 定）；清单 `plugin.type=connector`；支付包 `plugin.critical=true`，其余 `false`。HTTP 一律用 JDK `java.net.http.HttpClient`，固定 `HTTP_1_1`（沿用 iteration-5 #591 的原因：模拟服务不处理 h2c 升级）。JSON 库作为包的私有依赖。不用 Spring，用 `ServiceLoader` 注册（SPI 规范页「类加载隔离」的建议）。每个包有 `<Code><Contract>TckTest`，继承 `spi/shop-spi-tck` 里本卡新增的 `com.yuanyuan.spi.<能力>.tck.<Contract>Tck`（TCK 基类由 R5 新增）。
- **渠道模块保留为平台侧编排层**：对外接口签名不变。新增两个类：
  - `<能力>SpiAdapter`：实现模块内现有的提供方接口，内部经 `SpiInvoker` 调接入包，负责标准模型与旧 DTO 互转，以及把 `SpiException` 翻译回现有错误码。
  - `<能力>CutoverRouter`：按开关在旧实现与 `<能力>SpiAdapter` 之间选。

  收件箱、外呼日志、税务交易表、保留期任务、熔断状态查询都留在这一层。
- **旧实现与切换开关**：
  - 旧实现搬进新 Maven 模块 `channel/channel-<能力>-legacy`，包 `com.yuanyuan.channel.<能力>.infrastructure.legacy`。这个包仍属于原 Modulith 模块的 infrastructure 层，因为 Modulith 按包划分，与 jar 无关；放在 `infrastructure` 下，是为了让 `ArchitectureRules` 第 32–49 行按 `channel.*.infrastructure..` 写的「web 模块不得访问」规则自动覆盖它，也符合仓库「模块内只分 api / domain / application / infrastructure」的约定。旧模块依赖原渠道模块；`app/pom.xml` 依赖旧模块。M2 只有一个桩，没有 SDK，所以不建旧模块，只把桩挪到 `infrastructure/legacy` 包。旧实现的 bean 用渠道模块里新增的限定注解 `@LegacyImpl` 标注，`<能力>CutoverRouter` 按这个注解拿到旧实现。
  - 开关用 `feature_flag`：`spi.cutover.<能力>`，1 走接入包，0 走旧实现。`DbFeatureFlags` 缓存 30 秒，所以最长 30 秒生效，不需要重启。迁移里预置为 **1**（理由与备选见待定 W5-7）。`DbFeatureFlags.TTL` 是 `static final`，测试里不能置 0：切换测试改完 `feature_flag` 后调用 `DbFeatureFlags.invalidate()`（已有的公开方法）立即生效；断言「30 秒内生效」的用例用 Awaitility 等待，不改 TTL。
  - 旧实现保留到上线后稳定运行两周（不早于 2027-01-18）。之后由清理任务 MC 删除旧模块、开关与 `@LegacyImpl`，并做「依赖树为 0」的最终验收。（被「总控决定」W5-1 取代：只有 M5 建了旧模块；MC 按 2026-11-21 用户决定提前到 11-21 执行，PR #{{MCPR}}。）
- **切换安全的硬条件**：在途单据跨实现处理的前提是新旧两套用同一个 provider code、同一个外部账号、同样的幂等键与请求形态。每张有外部调用的卡都有一个「线格式对比测试」：用同一个录制服务器（JDK `HttpServer`；SMTP 用 `ScriptedSmtpServer`）分别跑旧实现与接入包，断言请求的方法、路径、幂等头、表单或 JSON 参数逐项相同。还有一个「切换测试」：用旧实现发起，翻开关后用新实现完成后续操作，再反方向走一遍。测试放在 `app/src/test/java/com/yuanyuan/spi/cutover/`，因为只有 app 同时有旧模块与包目录。
- **业务身份**：渠道门面没有业务身份入参的，按 SPI 规范页「识别」一节取：
  - 有单据的，取单据上的 `biz_code`（A3–A6 新增）。
  - 没有单据的（站点级邮件、地址校验、对账、补拉），取站点身份 `vsmall.2c`。配置键 `shop.biz.site-identity`，缺省 `vsmall.2c`。这是「实体所属的站点」，不是缺省成根身份。

  拿不到身份时抛 `IllegalStateException` 并计数 `shop.spi.missing_biz{spi}`，不静默回落到根身份。只有接入包路径会这样处理，旧实现路径不受影响。
- **连接与凭证**：
  - 每个接入包至少一个连接。连接写在 `shop.biz.connections.<连接 id>`，字段 `{provider, environment: SANDBOX | LIVE, credentialRef, settings}`。环境取值以 `ConnectionRef.Environment` 为准：规范页示例写的 `PRODUCTION` 在代码里是 `LIVE`。
  - `credentialRef` 支持 `env:<变量名>` 与 `secret:<路径>` 两种写法。读取实现由 R1 新增；若 R1 没有提供，见待定 W5-3。
  - 新旧两套必须读到同一份密钥：连接的 `credentialRef` 直接指向旧配置用的同一个环境变量（例如 `env:STRIPE_API_KEY`）。启动时由 `<能力>CutoverConsistencyCheck` 比较两边密钥的 SHA-256：不一致时 local / test profile 只告警，其余 profile 启动失败。
- **熔断与指标连续**：
  - 运行时熔断（R1 用 `ChannelCircuitBreaker` 实现 `InvocationGuard`）按「包 + 连接 + 端口」计数。熔断名沿用旧渠道名：`stripe`、`paypal`、`stripe-tax`、`easypost`、`easypost-address`。默认连接只用包的 code 作名字；非默认连接用 `<code>@<连接 id>`。这样 `shop_channel_breaker_state{channel}`、告警规则、`shop.channel.breaker.<渠道>.*` 配置键、`CHANNEL_BREAKER_ENABLED` 原样生效。
  - **并存期间旧熔断必须改名，否则告警会看错对象。** 旧模块里的熔断（`ChannelCircuitBreakingPaymentProvider`、`ChannelCircuitBreakingLogisticsProvider`、`EasyPostAddressVerifier`、`StripeTaxClient.breaker`）启动时就以 `channel=stripe` 等名字注册 Gauge `shop.channel.breaker.state`。Micrometer 遇到同名同标签的 Gauge 会返回已有的那个，后注册的状态对象被忽略：开关为 1 时，看板与告警显示的是没有流量的旧熔断，新路径熔断打开了也不报警。做法如下：
    - 旧实现构造 `ChannelCircuitBreaker` 时，第一个参数（决定指标标签）改为 `<渠道>-legacy`，例如 `stripe-legacy`。配置仍用 `ChannelCircuitBreaker.Settings.from(env, "<渠道>")` 读，配置键不变。
    - `deploy/docker/grafana/provisioning/alerting/shop-alert-rules.yaml` 两条规则的匹配放宽，同时覆盖旧熔断，否则切回旧实现后旧熔断不报警：`shop-channel-breaker-payment` 改为 `channel=~"stripe|paypal|stripe-legacy|paypal-legacy"`，`shop-channel-breaker-degraded` 改为 `channel=~"stripe-tax|easypost|easypost-address|stripe-tax-legacy|easypost-legacy|easypost-address-legacy"`。`scripts/test_check_alert_rules.py` 若校验了表达式，同步修改；`deploy/docker/grafana/dashboards/trade-health.json` 的熔断面板同样放宽。
    - 改名与告警修改由第一个动到该渠道熔断的卡完成：M3（`easypost*`）、M4（`stripe-tax`）、M5（`stripe`、`paypal`）。三张卡的改动范围都包含这三个文件。
  - 给已有指标加标签（如 `shop_messaging_send_total` 加 `impl`）时，Prometheus registry 要求同名指标的标签键集合完全一致，否则注册时抛异常。所以该指标的所有注册点（含 `outcome=no_provider` 分支）都要带上同一组标签键。
  - 哪些方法经过熔断，由契约方法上的声明决定，与旧实现逐项一致。这需要运行时支持按方法声明，见待定 W5-2。
  - 插件里拿不到 `MeterRegistry`，原来在适配器里打的点（`shop_payment_channel_errors_total`、`shop_payment_event_backfill_truncated_total`）改到 `<能力>SpiAdapter` 里，按 `SpiException.Kind` 与结果里的标志打。
- **Webhook**：
  - 新增 SPI 规范页的统一入口 `/webhooks/<能力>/<code>/<连接 id>`。
  - 旧路径 `/webhooks/stripe`、`/webhooks/paypal`、`/webhooks/logistics/{provider}`、`/webhooks/support/{provider}` 保留为别名，映射到该提供方的默认连接。演示脚本与外部后台登记的都是旧路径（见待定 W5-9）。
  - 原始字节由平台收下，交给接入包验签与解析，收件箱仍由渠道模块写。
- **测试的两列**：每张卡的验收把现有测试分两类：
  - 「原样通过」：app 集成测试与领域模块单测，文件不改。
  - 「随类迁移、断言不变」：渠道模块内针对实现类的单测。这些测试构造的是包内私有类，类搬走后测试必须跟着搬到旧模块，并在接入包里按新构造方式复制一份。这类移动由任务卡明确允许，属于停工条件里「任务卡明确允许的除外」，但断言内容不得改。
- **SDK 移出的验收命令**：
  - `-q` 会把 `dependency:tree` 的输出也压掉，导致 grep 永远得 0，所以一律用 `-DoutputFile`。
  - 每条命令先在 `github/main` 上跑一遍正向对照，结果应 ≥ 1，证明检查不是空过。
  - 命令模板：

    ```bash
    ./mvnw -B -pl app -am dependency:tree -Dincludes=<groupId>:<artifactId> -DoutputFile=target/dependency-tree.txt
    grep -c '<groupId>:<artifactId>' <模块>/target/dependency-tree.txt
    ```

  - 镜像级：`unzip -l app/target/shop-app.jar | grep -c 'BOOT-INF/lib/<artifactId>-'`（先 `./mvnw -B -q -pl app -am -DskipTests package`）。
  - 说明：`dependency:tree` 只做依赖收集，不需要先 install 兄弟模块；`-DoutputFile` 的相对路径按各模块自己的目录落盘，所以每个模块的 `target/dependency-tree.txt` 各是一份。这些命令在写卡时**没有在本机实测**（当时同机门禁在跑）；执行者第一次使用时先在 `github/main` 上跑正向对照，结果不符合预期就停工上报，不要改用 `-q` 加管道 grep 的写法。
  - 包目录：`docker run --rm --entrypoint sh shop-app:local -c 'ls /app/plugins/<能力>-<code>-*/lib/' | grep -c <artifactId>`。
- **门禁与部署**：每张卡过 `bash scripts/ci/local-ci.sh <worktree> github/main` 的 14 道（以 `target/local-ci/summary.md` 全部「通过」为准），合并前跑 `scripts/ci/merge-check.sh`。跑门禁与部署前先停 staging 容器，结束后再启动（记忆「门禁偶发失败多为资源争用」）。合并后核对 `tail -n 2 ~/.config/yuanyuan/dev.releases`，然后在 dev 跑卡内列出的演示脚本。
- **完成定义**：同主计划「任务卡格式」六条。另外：模块 `CLAUDE.md` 写明新旧两条路径与开关；`docs/handoff.md`「上线前配置」写明开关的生产取值；`docs/runbook/incidents.md`「渠道熔断打开」一节补「切回旧实现」的操作。

### 工作量、派工顺序与冲突文件

| 任务 | 粗估 | 主要改动 | 可与谁并行 | 与谁改同一文件 |
|---|---|---|---|---|
| M1 | 中（4 人日） | `spi/shop-spi-messaging`、`plugins/shop-plugin-messaging-smtp`、`channel/channel-messaging-legacy`、channel-messaging 门面 | M2；波次 3 任意 | 根 `pom.xml`、`spi/pom.xml`、`plugins/pom.xml`、`app/pom.xml`、`application.yml` 的 `shop.biz` 段、`ArchitectureRules.java` |
| M2 | 小（2 人日） | `spi/shop-spi-support`、`plugins/shop-plugin-support-stub`、channel-open 门面、`web-hook` 新路径 | M1 | 同上；`web/web-hook` 的 `package-info.java` |
| M3 | 大（6 人日） | `spi/shop-spi-logistics`（`shop-spi-base` 补 `Address`）、`plugins/shop-plugin-logistics-easypost`、`channel/channel-logistics-legacy`、channel-logistics 门面、`web-hook` | M5 预开发 | 同上；`shop-spi-base`（加 `Address`，与 M4 读取） |
| M4 | 中（4–5 人日） | `spi/shop-spi-tax`、`plugins/shop-plugin-tax-stripe`、`channel/channel-tax-legacy`、`TaxProviderService` 重构 | M5 预开发 | 同上 |
| M5 | 大（10–12 人日） | `spi/shop-spi-payment`、两个支付接入包、`channel/channel-payment-legacy`、channel-payment 门面与绑定表、`modules/payment`（存连接 id、传业务身份）、`web-hook`、`provider_route` 读取 | M3、M4（只在预开发阶段） | 同上；`modules/payment` 的 `CheckoutPaymentService`、`PaymentApiService`、`SavedMethodService` |

合计约 26–29 人日。12/3–12/11 只有 7 个工作日，按主计划的串行链（M2 → M3 → M4 → M5）排不下。建议的派工顺序如下。同时开工不超过 4 个，**波次 2、3 的任务也占这 4 个名额**。

1. **R5 合并当天**（按主计划预计 12/1 前后）：派 M1、M2，同时派 **M5 预开发**。M5 预开发的范围是 `shop-spi-payment` 契约、TCK、两个接入包及其单测与线格式对比测试，都是新目录，不碰现有文件。在 M4 合并前不开合并请求。
2. **M2 合并后**：派 M3。
3. **M3 合并后**：派 M4。
4. **M4 合并后**：M5 变基，补上门面、迁移、`modules/payment` 改动与切换测试，开合并请求。目标在 12/10（周四）上午合并，以便赶上当天 18:00 UTC 的例行 staging 部署。赶不上就在合并当天手动触发 `deploy-staging` 工作流（`workflow_dispatch`，`ref = main`），保证在 staging 运行满一周。

冲突规则：
- 根 `pom.xml`、`spi/pom.xml`、`plugins/pom.xml`、`app/pom.xml`、`ArchitectureRules.java`、`application.yml` 的 `shop.biz` 段、`compose.yaml`、`db/table-owners.yml` 都只追加，先合并先得，后合并者变基。
- `application.yml` 的 `shop.biz.identities` 树是本波次各卡共同追加的配置：每卡只加自己能力的那几行，不重排。
- `shop-spi-base` 只由 M3 加 `Address`（M4 复用）。如果 M4 先于 M3 开工，就由 M4 加，M3 复用。

### 时间：12/8 评估点与 12/11 合并截止

| 日期 | 事项 |
|---|---|
| 12/3（周四） | 主计划波次 5a 起点。M1、M2 应已在编码；M5 预开发应已开始 |
| 12/8（周二） | **总控评估点**。每张卡按下表判定，结论写进 `docs/handoff.md`「平台 SPI 计划进度」 |
| 12/10（周四） | M5 目标合并日（赶例行 staging 部署） |
| 12/11（周五） | **合并截止**。未合并的卡整项推迟到上线稳定之后，不在冻结期和上线前后两周内合并（主计划「冻结前的取舍规则」） |
| 12/11–12/18 | staging 运行一周；按各卡「staging 观察项」每天看一次，结果记入 `docs/handoff.md` |
| 12/18（周五） | 代码冻结。开关的生产取值写进「上线前配置」 |
| 2027-01-04 | 上线 |
| ≥ 2027-01-18 | ~~稳定两周后由总控决定是否派 MC 清理~~（作废：MC 先改到 12/18 冻结前，2026-11-21 用户决定再提前到 11-21，已完成，PR #{{MCPR}}） |

12/8 的判定：

| 状态 | 处理 |
|---|---|
| 已合并，dev 演示脚本结果不变 | 继续 |
| 合并请求已开，14 道门禁通过，线格式对比测试与切换测试通过，只差审阅 | 允许在 12/11 前合并 |
| 合并请求未开，或门禁、对比测试有失败 | 推迟。该卡的旧实现原样留在平台；后续卡不受影响，照常按顺序合并（各卡代码上没有依赖）。在 `docs/handoff.md` 记推迟原因，主计划里程碑「平台 classpath 上不再有渠道 SDK」相应缩小范围 |
| M5 专项 | 12/8 时 M5 的合并请求必须已开，并且已对 stripe-mock 与 paypal-mock 跑通 `PaymentFlowIntegrationTest`、`PayPalFlowIntegrationTest`、切换测试。否则 M5 整项推迟，支付保持旧实现上线 |

### 每张卡的回退方案（一键切回旧实现）

生产没有迁移前的镜像（见「先说结论」第 3 条），所以回退一律是改开关，不回滚镜像。

| 卡 | 开关 | 切回操作 | 生效 | 切回后的状态 |
|---|---|---|---|---|
| M1 | `spi.cutover.messaging` | 管理后台「功能开关」页把它关掉；或执行 SQL `UPDATE feature_flag SET enabled = 0, version = version + 1, updated_at = UTC_TIMESTAMP(3) WHERE flag_key = 'spi.cutover.messaging'` | ≤ 30 秒，不重启 | 邮件经旧的 `SmtpEmailProvider`（在 `channel-messaging-legacy`）发送。发送失败的通知仍按发送日志重试，不丢 |
| M2 | `spi.cutover.support` | 同上 | ≤ 30 秒 | 回到进程内的 `StubSupportProvider` |
| M3 | `spi.cutover.logistics` | 同上 | ≤ 30 秒 | 回到旧的 `EasyPostLogisticsProvider` 与 `EasyPostAddressVerifier`。在途购买靠平台侧的 `logistics_outbound_call` 加 `findPurchased`，不会重复买面单 |
| M4 | `spi.cutover.tax` | 同上 | ≤ 30 秒 | 回到旧的 `StripeTaxClient`。另有两种不切实现的降级办法：关闭 `tax.stripe`，或用 R6 停用 `tax-stripe` 包，两者都会走备用税率 |
| M5 | `spi.cutover.payment` | 同上；`docs/runbook/incidents.md` 新增「支付切回旧实现」一节，写明步骤与核对项 | ≤ 30 秒 | 回到旧的 `StripePaymentProvider` 与 `PayPalPaymentProvider`。在途支付与退款的处理见 M5 卡「新旧并存」。**MC（2026-11-21）后不再可用**：旧实现与开关已删除，回退用回退 PR 或热修（runbook 该节改为「支付接入包异常」） |

R6 的「停用包」是降级，不是回退：停用后改走父身份或平台默认实现。对 M4，平台默认实现是备用税率；对 M1、M3、M5，没有平台默认实现，停用包即渠道不可用。所以 M1、M3、M5 回退只用开关。

---

## M1 消息（`ChannelProvider` → `shop-spi-messaging` + SMTP 接入包）

> **执行结果（2026-11-18，PR #79，设计变更 platform-spi #860–#869）**：按「总控决定」W5-1 / W5-7 执行，卡内 `channel-messaging-legacy`、`@LegacyImpl`、`MessagingCutoverRouter`、`spi.cutover.messaging` 迁移（V202612229701）、指标 `impl` 标签、`MessagingCutoverIntegrationTest` 都不做；线格式对比改为对照迁移前录制的样本（#864）；包 code `messaging-smtp`、提供方 code `smtp`、包名 `com.yuanyuan.plugin.messagingsmtp`（#862）；身份绑定写 `providers` 列表、连接取值仍来自 `spring.mail.*`（#867）；M1-1 已由 bmf 1.2.0 的 `NEVER_SHARED_PACKAGES` 解决，JavaMail 四个坐标进包的 lib/。`SmtpFailuresTest` 末尾 4 个供应商用例搬到 app，其中 1 处断言把 `SmtpEmailProvider.CODE` 写成它的值 `"smtp"`，用户 2026-11-18 批准（#866）。

- **目标**：邮件经 SMTP 接入包发出，JavaMail 只在包目录里；通知相关测试不改断言通过；保留一键切回旧的进程内 SMTP。
- **前置**：R1、R2、R5（由这些任务新增运行时、`plugins/` 工程、TCK 基类）；A2（站点身份可解析）。
- **规格**：SPI 规范页「能力提供方的统一外形」「业务包」「配置」「迁移方案」（`ChannelProvider` 行）；通知页 §3（渠道 SPI、事务类与营销类分开发送）；非功能基线 §4（单次 ≤ 5 秒）；`channel/channel-messaging/CLAUDE.md`。
- **改动范围**：
  - 新契约 `spi/shop-spi-messaging`，包含：
    - `MessagingProvider extends CapabilityProvider`，带 `Optional<EmailPort> email()` 与 `Optional<SmsPort> sms()`；
    - `EmailPort`、`SmsPort`；
    - `EmailMessage(to, subject, textBody, htmlBody, headers, promotional)`，`toString` 掩码；
    - 密封类型 `SendOutcome permits Accepted(providerMessageId), Rejected(reasonCode)`；
    - 能力枚举 `MessagingCapability { EMAIL, EMAIL_HTML, EMAIL_HEADERS, SMS }`。

    TCK 为 `spi/shop-spi-tck` 的 `com.yuanyuan.spi.messaging.tck.MessagingProviderTck`。
  - 新接入包 `plugins/shop-plugin-messaging-smtp`（code `smtp`，包 `com.yuanyuan.plugin.messaging.smtp`）：直接用 `jakarta.mail` 的 `Session` 与 `Transport`，不用 Spring 的 `JavaMailSender`。私有依赖 `org.eclipse.angus:angus-mail`，打包方式见待定 M1-1。从 `SmtpFailures` 移植来 `SmtpOutcomeClassifier`。
  - 新模块 `channel/channel-messaging-legacy`：从原模块原样搬入 `SmtpEmailProvider`、`SmtpFailures`（包改为 `com.yuanyuan.channel.messaging.infrastructure.legacy`，加 `@LegacyImpl`）及其测试 `SmtpEmailProviderTest`、`SmtpFailuresTest`；`spring-boot-starter-mail` 依赖随之移到这里。
  - `channel/channel-messaging`：
    - `application/RoutingMessageDispatcher`：路由解析增加接入包来源；
    - 新增 `application/MessagingSpiAdapter`（实现 `api.ChannelProvider`，`code()` 返回包的 code）；
    - 新增 `application/MessagingCutoverRouter`；
    - 新增 `api/LegacyImpl`（若其他卡已在 common 定义通用注解，则复用）；
    - `pom.xml` 去掉 mail 依赖，加 `shop-spi-runtime`（由 R1 新增）与 `shop-spi-messaging`；
    - `CLAUDE.md`。
  - `app/pom.xml` 加 `channel-messaging-legacy`。`app/src/main/resources/application.yml`：
    - 在 `shop.biz.identities.2c.capabilities.messaging` 下加 `providers: [smtp]`；
    - 加连接 `shop.biz.connections.smtp-main`：`provider: smtp`，`environment: ${MAIL_ENVIRONMENT:SANDBOX}`，`credentialRef: env:MAIL_PASSWORD`；`settings` 为 `host`、`port`、`username`、`auth`、`starttls`、`from`、`marketing-from`、`connect-timeout-ms`、`read-timeout-ms`、`write-timeout-ms`，取值与现有 `spring.mail.*`、`shop.messaging.email.*` 同源（同一组环境变量）。
  - 迁移 `db/migration/V202612229701__config__spi_cutover_messaging.sql`（`spi.cutover.messaging`，enabled = 1）。
  - 测试：`app/src/test/java/com/yuanyuan/spi/cutover/MessagingCutoverIntegrationTest.java`、`SmtpWireParityTest.java`；`app/src/test/java/com/yuanyuan/ArchitectureRules.java` 加规则。
- **步骤**：
  1. 先写契约与 TCK。TCK 断言以下几点：
     - 描述里声明了 `EMAIL` 就必须有 `email()`；
     - `Rejected` 只用于终态拒绝；
     - 临时故障抛 `SpiException`，类别 `RETRYABLE` 或 `RATE_LIMITED`，消息里不含收件地址（TCK 用一个带地址的消息触发失败，断言异常文本不含该地址）；
     - 实现类与 `EmailMessage` 的 `toString` 都不含地址与正文。
  2. 接入包：
     - 连接参数从 `CallContext.settings()` 取，口令用 `credentials().require("password")` 取（`auth = false` 时不取）。
     - `promotional = true` 时用 `marketing-from`，为空则同 `from`。
     - 附加邮件头去掉换行（沿用 `SmtpEmailProvider` 现有做法）。
     - 分类规则照搬 `SmtpFailures`：5xx、地址错、构造错返回 `Rejected("CHANNEL_EMAIL_REJECTED")`；4xx、连接失败、超时、鉴权失败抛 `SpiException`，类别依次为 `RETRYABLE`、`RETRYABLE`、`RETRYABLE`、`AUTH_FAILED`；发送成功后关闭连接失败按已发出处理。
     - 包里复制一份 `SmtpEmailProviderTest`、`SmtpFailuresTest` 的用例，改成对包的调用，断言不变。
  3. `MessagingSpiAdapter.send(OutboundMessage)`：
     - 组装 `BizContext`：消息带业务身份时用它；否则用站点身份（`shop.biz.site-identity`）。见待定 M1-3。
     - 调用方式：`spiInvoker.provider(MessagingProvider.class, biz).byCode(code).call(p -> p.email().orElseThrow().send(ctx, msg))`。
     - 翻译规则：`Accepted` 转 `SendReceipt(channel, code, id)`；`Rejected` 抛 `BizException(MessagingError.CHANNEL_EMAIL_REJECTED)`；`SpiException` 抛 `ChannelTemporaryException(CHANNEL_EMAIL_UNAVAILABLE, kind)`，不带原始异常（沿用 #302 的约定，防止事件登记把地址写进日志）。
     - 消息渠道不经过熔断，与现状一致：契约方法声明 `breaker = false`，见待定 W5-2。
  4. 路由：
     - `RoutingMessageDispatcher` 的提供方集合 = Spring 里的 `ChannelProvider` bean（测试替身 `capture`、旧实现 `smtp`）加上 `MessagingCutoverRouter` 提供的接入包 code。
     - 路由键 `shop.messaging.routes.email` 仍是 `smtp`。开关为 1 且包已加载、状态 UP 时用接入包，否则用 `@LegacyImpl` 的同名 bean。
     - `capture` 只有 Spring bean，一律用它。12 个捕获替身测试因此不用改。
     - 启动校验保持原语义：路由键指向两边都没有的 code 时，启动失败。
     - 指标 `shop_messaging_send_total` 的 `provider` 标签保持为 `smtp`，另加 `impl = legacy | spi`；所有注册点（含 `outcome=no_provider` 分支，此时 `impl=none`）都带这个标签键，见总览「熔断与指标连续」。
  5. 迁移只写开关。新功能开关默认 0，这里写 1，原因与备选见待定 W5-7。
  6. ArchitectureRules：
     - 新增「`jakarta.mail..`、`org.eclipse.angus..` 只能被 `..channel.messaging.infrastructure.legacy..` 引用」；
     - `channelOnlyFrom(messaging, ...)` 不变。
  7. 文档：
     - `channel/channel-messaging/CLAUDE.md` 的「新增一个供应商」改为：先写接入包；进程内 `ChannelProvider` 只留给测试替身。
     - 新建 `channel/channel-messaging-legacy/CLAUDE.md`，写明删除条件。
- **验收**：
  - 原样通过（文件不改）：
    - 通知类：`NotificationMailpitIntegrationTest`、`NotificationRetryIntegrationTest`、`RemainingFeaturesIntegrationTest`、`SecuritySelfCheckIntegrationTest`；
    - 捕获替身类（12 个）：`AccountFlowIntegrationTest`、`AdminContentOpsIntegrationTest`、`BreakGlassIntegrationTest`、`BuyerAssetIntegrationTest`、`ComplaintReportIntegrationTest`、`FulfillmentFlowIntegrationTest`、`NotificationPreferenceIntegrationTest`、`PrivacyRightsIntegrationTest`、`ReviewFlowIntegrationTest`、`RiskIntegrationTest`、`SocialLoginIntegrationTest`、`TradeFlowIntegrationTest`；
    - 单测：`RoutingMessageDispatcherTest`，notification 的 `NotificationSendServiceTest`、`TradeMailRetryTest`。

    其中 `NotificationRetryIntegrationTest` 在开关为 1 时跑的是接入包路径，证明 SMTP 失败分类与重试次数不变。
  - 随类迁移、断言不变：`SmtpEmailProviderTest`、`SmtpFailuresTest` 搬进 `channel-messaging-legacy`，在接入包里各有一份同断言的副本。
  - `MessagingCutoverIntegrationTest`（Testcontainers Mailpit）：
    - `pluginPathSendsToMailpit`：开关为 1，Mailpit 收到 1 封，主题与 List-Unsubscribe 头齐全，发送日志里 provider 为 `smtp`。
    - `flagOffFallsBackToLegacyWithin30s`：翻成 0 并调用 `DbFeatureFlags.invalidate()` 后，下一封走旧实现；另一个用例不调 `invalidate()`，用 Awaitility 在 35 秒内等到切换，指标 `impl=legacy` 加 1。
    - `rejectedIsTerminalAndTemporaryIsRetried`：脚本化 SMTP 先回 550 后回 451。550 那封发送日志为 FAILED，错误码 `CHANNEL_EMAIL_REJECTED`；451 那封保留重试，异常文本不含收件地址。
  - `SmtpWireParityTest`：同一封营销邮件，新旧两套发到 `ScriptedSmtpServer`。断言 MAIL FROM、RCPT TO、Subject、`List-Unsubscribe`、`List-Unsubscribe-Post`、`Content-Type` 的 multipart 结构逐项相同。
  - `plugins/shop-plugin-messaging-smtp` 的 `SmtpMessagingProviderTckTest` 通过；`./mvnw -B -pl plugins/shop-plugin-messaging-smtp -am verify` 通过。
  - SDK 检查：
    - 正向对照：`github/main` 上 `channel/channel-messaging` 的计数 ≥ 1。
    - 合并时：

      ```bash
      ./mvnw -B -pl app -am dependency:tree -Dincludes=org.eclipse.angus,jakarta.mail,org.springframework.boot:spring-boot-starter-mail -DoutputFile=target/dependency-tree.txt
      grep -c -E 'angus|jakarta\.mail|starter-mail' channel/channel-messaging/target/dependency-tree.txt   # 0
      grep -c -E 'angus|jakarta\.mail|starter-mail' channel/channel-messaging-legacy/target/dependency-tree.txt   # ≥ 1
      ```

      在 `app/target/dependency-tree.txt` 里，每条命中路径的上一级都是 `com.yuanyuan:channel-messaging-legacy`，用 `grep -B1 -E 'angus|jakarta\.mail' app/target/dependency-tree.txt` 人工核对后贴进合并请求描述。
    - 包目录：`docker run --rm --entrypoint sh shop-app:local -c 'ls /app/plugins/messaging-smtp-*/lib/' | grep -c angus-mail` 为 1。
    - MC 清理后：`app/target/dependency-tree.txt` 的计数为 0（不在本卡）。
  - ArchitectureRules 新规则有一个故意违规的夹具证明它生效：在测试源里放一个引用 `jakarta.mail.Session` 的非 legacy 类，规则报错。
  - dev 演示：`scripts/demo/iteration-6/mail-templates.py` 全部通过；四套 E2E 结果与基线一致（75 / 46 / 54 / 8）。
  - **staging 观察项**（一周）：
    - `shop_messaging_send_total{outcome=error|rejected}` 的日计数不高于切换前一周；
    - 发送日志 FAILED 率不变；
    - Mailpit（staging）每天能收到演示邮件；
    - `spiPlugins` 健康检查中 `messaging-smtp` 为 UP；
    - 期中做一次「关开关、发一封、开开关」的演练。
- **不做**：
  - 接 Twilio、SES API（没有账号；SES 仍走 SMTP 端点）；
  - 退信与投诉 webhook；
  - 站内信（INBOX 归 notification 自建）；
  - 删除旧实现（MC 做）。
- **并行与冲突**：与 M2 并行。共享文件见总览冲突规则；notification 模块不改。
- **待定**：
  - **M1-1 JavaMail 与 bmf 共享白名单冲突。**
    - 现象：`PluginClassLoader.BUILT_IN_SHARED_PACKAGES` 含 `jakarta`，所以 `jakarta.mail.*` 一律先问平台；`PluginRepackager` 又不把 `jakarta.*` 的 groupId 打进 `lib/`。
    - 后果：清理之前，平台里有旧模块带来的 jakarta.mail，包会用平台那一份，能运行，但没有隔离。清理之后，包的 `lib/` 里没有 `jakarta.mail-api`，就会报找不到类。
    - 方案 A：在 bmf 加「共享白名单内的自有例外」配置，例如 `bmf.plugin.manager.selfFirstPackages=jakarta.mail,jakarta.activation`；`bmf-repackage-maven-plugin` 允许用 `privateArtifacts` 把这两个打进 `lib/`。由 B 泳道出 1.2.1 补丁。
    - 方案 B：JavaMail 留在平台 classpath，M1 只把适配器代码移进包，「SDK 移出」不适用于 M1。
    - 无论选哪个方案，回退窗口内平台 classpath 上都有旧模块带来的 `jakarta.mail-api`，包里的 API 类会从平台加载，实现类（angus-mail）从包加载。所以包里的 `angus-mail` 版本必须与平台 Spring Boot BOM 管理的 `jakarta.mail-api` 版本配套（取 `./mvnw -B -pl channel/channel-messaging-legacy dependency:tree` 里的版本），由 `MessagingCutoverIntegrationTest` 在开关为 1 时实际发一封邮件来证明。
    - 推荐 A：隔离按 SPI 规范页「白名单之外的库各带各的」执行，只有规范接口才共享；Shopify 的应用扩展与 Amazon SP-API 的客户端示例都是各自带传输库。B 泳道补丁不超过 1 人日，须在 M1 开工前合并。在补丁合并前，M1 先按 B 的状态开发，验收里清理后那一条暂不检查。
  - **M1-2 主计划写的「SES、Twilio」在代码里不存在。** 现状是 SMTP 一个实现，生产经 SES 的 SMTP 端点发送。推荐本卡只做 `smtp` 接入包，主计划与 SPI 规范页能力清单「现有实现」一栏改为「SMTP（生产为 SES SMTP 端点）」。SES API 与 Twilio 等账号到位后，各自作为新接入包加入，不改平台。
  - **M1-3 非订单消息的业务身份。** `OutboundMessage` 没有业务身份字段。推荐：
    - 给 `OutboundMessage` 追加可空组件 `bizCode`，保留旧构造器；
    - notification 发订单类通知时，不在本卡改（不在改动范围内），统一按站点身份 `vsmall.2c` 发。

    理由：消息能力的绑定配在 `2c`，与订单的业务形态无关，所以站点身份就够用，不必回落到根身份。订单类通知带上订单身份，留给二期多商家时再做。

## M2 客服工具（`SupportProvider` → `shop-spi-support` + 通用桩接入包）

> **执行结果（2026-11-18，PR #81，设计变更 platform-spi #880–#889）**：按「总控决定」W5-1 执行，卡内 `infrastructure/legacy`、`@LegacyImpl`、`SupportCutoverRouter`、`spi.cutover.support` 迁移（因此没有 Flyway 迁移）、`flagOffUsesLegacyStub`、ArchUnit「Stub 只在 legacy」都不做；`StubSupportProviderTest` 搬到 app、断言逐字不变（同名测试替身经运行时与接入包，#888）；包 code `support-stub`、提供方 code `stub`、包名 `com.yuanyuan.plugin.supportstub`；凭证引用读旧配置的同一属性、身份绑定写 `providers` 列表（#884）；载荷不合规与字段过长另设原因码以保留两个文案变体，签名类失败回通用文案（#880）；新增错误码 CHANNEL_OPEN_UNAVAILABLE（包不可用时 503，#883）；卡写的设计变更号段 #810–#819 按总控派工改为 #880–#899（本卡用 #880–#889）。

- **目标**：客服工具的验签、解析与出站调用经接入包完成；cs 与 web-hook 不改；可一键切回进程内桩。
- **前置**：R1、R2、R5；A2；A6（`cs_case.biz_code`，侧栏与回写调用按工单身份）。
- **规格**：SPI 规范页「能力提供方的统一外形」「Webhook」；客服页；`channel/channel-open/CLAUDE.md`；`docs/design-changes/iteration-3.md` #133（通用协议）。
- **改动范围**：
  - 新契约 `spi/shop-spi-support`，包含：
    - `SupportToolProvider extends CapabilityProvider`，提供 `Optional<TicketPort> tickets()` 与 `WebhookPort webhooks()`；
    - `TicketPort`：`fetchTicket`、`updateTicketFields`、`deleteConversation`；
    - `WebhookPort`：`parseWebhook(ctx, WebhookRequest)`、`verifySidebar(ctx, WebhookRequest)`；
    - 标准模型 `ParsedTicketWebhook`、`SidebarRequest`、`TicketSnapshot`（字段同现有 record，`toString` 掩码）；
    - 能力 `SupportCapability { TICKET_READ, TICKET_WRITE, CONVERSATION_DELETE, WEBHOOK, SIDEBAR }`；
    - 属性 `callsExternal`：契约里用能力 `EXTERNAL_CALLS` 表达，桩不声明。

    TCK 为 `com.yuanyuan.spi.support.tck.SupportToolProviderTck`。
  - 新接入包 `plugins/shop-plugin-support-stub`（code `stub`，包 `com.yuanyuan.plugin.support.stub`）：移植 `StubSupportProvider` 与 `SharedSecretSigner`。
  - `channel/channel-open`：
    - `infrastructure/StubSupportProvider` 挪到 `infrastructure/legacy/`，加 `@LegacyImpl`（不建旧模块，因为没有 SDK）；
    - `domain/SharedSecretSigner` 留在平台，旧实现还要用；
    - 新增 `application/SupportSpiAdapter`（实现 `domain.SupportProvider`）、`application/SupportCutoverRouter`；
    - `application/SupportToolService` 与 `SupportWebhookService` 改为从路由器取提供方；
    - `CLAUDE.md`。
  - `web/web-hook/.../support/SupportWebhookController`：新增 `POST /webhooks/support/{code}/{connectionId}`，原 `POST /webhooks/support/{provider}` 保留为默认连接的别名。
  - `application.yml`：
    - 在 `shop.biz.identities.vsmall.2c.capabilities.support` 下加 `provider: stub`；
    - 加连接 `support-stub`：`provider: stub`，`environment: SANDBOX`，`credentialRef: env:SUPPORT_TOOL_STUB_SECRET`，`settings.tolerance-seconds: 300`。
  - 迁移 `V202612229711__config__spi_cutover_support.sql`（`spi.cutover.support`，enabled = 1）。
  - 新演示脚本 `scripts/demo/e2e/support_webhook.py`。测试 `app/src/test/java/com/yuanyuan/spi/cutover/SupportCutoverIntegrationTest.java`。
- **步骤**：
  1. 契约与 TCK。TCK 断言：
     - 篡改签名、超出时间窗、密钥为空时，抛 `SpiException(INVALID_REQUEST, reasonCode = "SIGNATURE_INVALID")`；
     - 超长字段（`id` 128、`ticket.id` 64、`message.id` 40）同样拒绝；
     - 不认识的事件类型返回 `eventType = null`。
  2. 接入包按 `StubSupportProvider` 原样移植。密钥从 `credentials().require("secret")` 取，时间窗从 `settings` 取。`fetchTicket` 返回空，写操作什么都不做。
  3. code 的大小写：
     - 现有库里 `support_tool_call_log`、`open_webhook_inbox` 的 provider 列存的是 `STUB`，`ProviderDescriptor.code` 只允许小写（A1 正则）。
     - 适配器对外仍报 `code() = "STUB"`，选包时用小写 `stub`。
     - 库里的取值不变，见待定 M2-1。
  4. `SupportSpiAdapter` 翻译验签失败：
     - `SpiException` 且 `reasonCode = SIGNATURE_INVALID` 时，抛 `BizException(CHANNEL_OPEN_SIGNATURE_INVALID)`，文案变体沿用 `malformedPayload` 与 `malformedPayloadFieldTooLong`，web-hook 返回 400；
     - 其他 `SpiException` 抛 `BizException(CHANNEL_OPEN_PROVIDER_UNKNOWN)` 之外的临时错误（沿用 `SupportToolService` 现有的调用失败记录）；
     - 调用日志的 `STUBBED / OK` 按接入包是否声明 `EXTERNAL_CALLS` 判断。
  5. 业务身份：
     - webhook 与侧栏请求：入口时还没有工单，用站点身份；
     - `updateTicketFields` 与 `deleteConversation`：cs 调用时没有传身份，`SupportToolApi` 签名不变，门面按站点身份调用（cs 工单身份的使用留到出现多个客服工具时再做）。
  6. 新路径与别名都调 `SupportWebhookApi.receive`；新路径的 `{code}` 不区分大小写。
  7. `support_webhook.py`：
     - 读取 dev 的 `SUPPORT_TOOL_STUB_SECRET`；
     - 按 `x-support-timestamp`、`x-support-signature` 规则自签 `ticket.created` 与 `message.created`，分别投递到新旧两个路径；
     - 再投递一个错签名的请求；
     - 期望：返回 200 / 200 / 400；重复投递返回 `DUPLICATE`；`open_webhook_inbox` 增加 2 行。
- **验收**：
  - 原样通过：`CsFlowIntegrationTest`、`CsAgentsPassportShadowIntegrationTest`、`SecuritySelfCheckIntegrationTest`。
  - 随类迁移、断言不变：`StubSupportProviderTest`（跟着类进 `infrastructure/legacy`），接入包里有一份同断言的副本；`SharedSecretSignerTest` 不动。
  - `SupportCutoverIntegrationTest`：
    - `newAndLegacyPathsBothAccepted`：同一个签名请求打到新旧两个路径都是 PUBLISHED / DUPLICATE；
    - `flagOffUsesLegacyStub`：开关为 0 时调用日志的实现标签为 legacy；
    - `badSignature400OnBothImpls`：签名错误时，两种实现都返回 400。
  - 接入包 `StubSupportToolProviderTckTest` 通过。
  - 类级检查：ArchUnit 规则「`..channel.open..` 下名字含 `StubSupportProvider` 的类只在 `..legacy..`」；`docker run --rm --entrypoint sh shop-app:local -c 'ls -d /app/plugins/support-stub-*'` 有结果。
  - dev：`scripts/demo/e2e/support_webhook.py` 通过；四套 E2E 结果不变。
  - **staging 观察项**：`open_webhook_inbox` 无新增的验签失败（除演示脚本那一条）；`support_tool_call_log` 每日调用量与切换前持平。
- **不做**：
  - 接 Gorgias / Zendesk（用户决定 #3，未选定）；
  - Turnstile `HumanVerificationApi`（不在 SPI 规范页能力清单里，见待定 M2-2）；
  - 买家端「联系客服」入口（iteration-3 #127）。
- **并行与冲突**：与 M1 并行。`web/web-hook` 与 M3、M5 都会加控制器方法（不同文件），`web-hook/package-info.java` 的依赖声明只追加。
- **待定**：
  - **M2-1 provider 编码的大小写。** 现有库存大写 `STUB`，规范的 code 是小写。推荐：保持库内大写（存量数据与调用日志口径不变），选包时统一转小写；二期接入 Gorgias 等时，新 code 用小写，库也存小写。
  - **M2-2 Turnstile 是否也做成接入包。** 它是外部渠道，但不在 SPI 规范页的一期能力清单里，只被用户模块风控调用，而且没有 SDK。推荐本波次不迁，在 SPI 规范页能力清单加一行「人机验证：平台内置，暂不做成 SPI」；需要换供应商（如 hCaptcha）时，再按本波次做法迁移。

## M3 物流（`LogisticsProvider` 与地址校验 → `shop-spi-logistics` + EasyPost 接入包）

- **目标**：取号、面单、作废、轨迹、交接、webhook 解析和地址校验都经 EasyPost 接入包完成；履约与逆向演示结果不变；对 `easypost-mock` 的测试通过；可一键切回旧实现。
- **前置**：M2 已合并（合并顺序，不是代码依赖）；R1、R2、R5；A5（履约单与发货单上的 `biz_code`）。
- **规格**：SPI 规范页（`LogisticsProvider` 行：「已有能力声明，改动最小」）；履约页「物流供应商扩展：Logistics SPI」；非功能基线 §4（地址校验 3 秒、不重试，失败时调用方跳过）；`channel/channel-logistics/CLAUDE.md`；`deploy/docker/easypost-mock/README.md`；`docs/runbook/easypost-test-mode.md`。
- **改动范围**：
  - `spi/shop-spi-base` 补 `Address` 值对象（`com.yuanyuan.spi.Address`，字段同 `ChannelLogisticsApi.PostalAddress`，`toString` 掩码，只留州与邮编前 3 位）。SPI 规范页「契约模块」写明由第一个需要它的契约补，这里就是第一个。
  - 新契约 `spi/shop-spi-logistics`，包含：
    - `ShippingProvider extends CapabilityProvider`，端口：
      - `Optional<RatePort> rates()`；
      - `Optional<LabelPort> labels()`：`createShipment`、`findPurchased`、`downloadLabel`、`voidShipment`；
      - `Optional<TrackingPort> tracking()`：`subscribe`、`query`；
      - `Optional<HandoverPort> handover()`；
      - `Optional<AddressVerificationPort> addresses()`；
      - `WebhookPort webhooks()`；
    - 标准模型从 `ChannelLogisticsApi` 的 record 搬过来，改用 `Address`、`Money`；
    - 能力枚举 `ShippingCapability` 与现有 `LogisticsCapability` 同值（`LABEL`、`RETURN_LABEL`、`VOID`、`TRACKING`、`TRACKING_PUSH`、`RATE`、`ADDRESS`、`HANDOVER`）。

    TCK 为 `com.yuanyuan.spi.logistics.tck.ShippingProviderTck`。
  - 新接入包 `plugins/shop-plugin-logistics-easypost`（code `easypost`，包 `com.yuanyuan.plugin.logistics.easypost`）：移植 `EasyPostLogisticsProvider`、`EasyPostCodec`、`EasyPostSignature`、`EasyPostAddressVerifier`、`AddressClassifier`。用 JDK `HttpClient` 取代 `RestClient`，JSON 用包私有的 Jackson。
  - 新模块 `channel/channel-logistics-legacy`（包 `com.yuanyuan.channel.logistics.infrastructure.legacy`）：原样搬入：
    - `EasyPostLogisticsProvider`、`EasyPostCodec`、`EasyPostSignature`、`EasyPostAddressVerifier`、`AddressClassifier`、`ChannelCircuitBreakingLogisticsProvider`；
    - `LogisticsChannelConfiguration` 里与 EasyPost 有关的两个 bean；
    - 对应测试：`EasyPostCodecTest`、`EasyPostMockAdapterTest`、`EasyPostSignatureTest`、`LogisticsTimeoutTest`、`AddressVerifierTest`、`AddressVerifierBreakerTest`、`LogisticsCircuitBreakerTest`。

    `CarrierMappingMapper`、`CarrierMappingRow` 留在原模块并改为 public（旧实现还要用）。
  - `channel/channel-logistics`：
    - 新增 `application/ShippingSpiAdapter`（实现 `api.LogisticsProvider` 与 `domain.PurchaseLookup`）、`application/AddressVerifierSpiAdapter`（实现 `api.AddressVerifier`）、`application/LogisticsCutoverRouter`、`application/CarrierMappingSettings`（把 `carrier_mapping` 表转成 settings，见待定 M3-1）；
    - `StubAddressVerifier` 留在平台，作为地址校验的平台默认实现；
    - `ChannelLogisticsService` 与 `LogisticsWebhookService` 改为从路由器取提供方；
    - `pom.xml`、`CLAUDE.md`。
  - `web/web-hook/.../logistics/LogisticsWebhookController`：新增 `/webhooks/logistics/{code}/{connectionId}`；旧路径 `/webhooks/logistics/{provider}` 保留为别名。
  - `application.yml`：
    - 在 `shop.biz.identities.vsmall.2c.capabilities.logistics` 下加 `{provider: easypost, settings: {connection: easypost-main}}`；
    - 加连接 `easypost-main`：`provider: easypost`，`environment: ${EASYPOST_ENVIRONMENT:SANDBOX}`，`credentialRef: env:EASYPOST_API_KEY`（webhook 密钥是同一连接下的第二个凭证名 `webhookSecret`，指向 `env:EASYPOST_WEBHOOK_SECRET`）；
    - `settings`：`base-url`、`label-fetch-base-url`、`connect-timeout`、`read-timeout`、`address-connect-timeout`、`address-read-timeout`，取值与 `shop.channel.easypost.*` 同源；
    - `shop.channel.logistics.address-verifier` 的语义保持：`stub` 时不调包。
  - 告警与看板：`deploy/docker/grafana/provisioning/alerting/shop-alert-rules.yaml`（`shop-channel-breaker-degraded`）、`deploy/docker/grafana/dashboards/trade-health.json`、`scripts/test_check_alert_rules.py`（见总览「熔断与指标连续」）。
  - 迁移 `V202612229721__config__spi_cutover_logistics.sql`（`spi.cutover.logistics`，enabled = 1）。
  - 测试 `app/src/test/java/com/yuanyuan/spi/cutover/LogisticsCutoverIntegrationTest.java`、`EasyPostWireParityTest.java`；接入包里的 `EasyPostShippingProviderMockTest`（Testcontainers 构建 `deploy/docker/easypost-mock`，用例照抄 `EasyPostMockAdapterTest`）。
- **步骤**：
  1. 契约与 TCK。TCK 断言：
     - 声明 `LABEL` 必须有 `labels()`；
     - `createShipment` 在 402 时返回被拒（原因 `INSUFFICIENT_BALANCE`），422 地址错误返回被拒（原因 `ADDRESS_INVALID`），其他 422 返回 `CARRIER_REJECTED`，超时与 5xx 抛 `SpiException(UNKNOWN_OUTCOME)`；
     - 地址校验对 400、404、422 返回结果而不抛异常；
     - webhook 错签名抛 `INVALID_REQUEST`，原因 `WEBHOOK_SIGNATURE_INVALID`。
  2. 接入包：
     - 移植时保留「先登记后购买、重试前先查已购」的前提：`findPurchased` 在端口上；
     - 面单下载用不带认证的独立客户端，按 `label-fetch-base-url` 改写 host；
     - 测试模式事件按负载标记 `testMode`，是否丢弃仍由平台的 `LogisticsWebhookService` 按 `accept-test-events` 判断；
     - 承运商码双向映射从 `settings["carrier-mapping"]`（JSON）读，见待定 M3-1。
  3. 熔断按方法声明（见待定 W5-2），与现状逐项一致：
     - 旧模块里的两个熔断改名为 `easypost-legacy`、`easypost-address-legacy`（配置仍读 `easypost`、`easypost-address`），告警与看板按总览「熔断与指标连续」放宽；
     - 熔断名 `easypost`：`rates().quote` 与 `labels().createShipment` 经过熔断；`findPurchased`、`downloadLabel`、`voidShipment`、轨迹、交接、webhook 不经过；
     - 熔断名 `easypost-address`：`addresses().verify` 单独一个熔断，400、404、422 不计入故障。

     熔断打开时，`ShippingSpiAdapter` 抛 `CHANNEL_LOGISTICS_UNAVAILABLE`（履约记 `PROVIDER_ERROR`，进入重试与待办）；`AddressVerifierSpiAdapter` 抛 `CHANNEL_ADDRESS_VERIFY_UNAVAILABLE`（调用方跳过校验）。
  4. 业务身份：
     - 履约调用（`quote`、`createShipment`、`void`、`createHandover`）：门面签名里没有身份。`ChannelLogisticsApi` 签名不变，门面用 `cmd.reference()`（发货单号或售后单号）组装 `BizContext.documentNo`，身份取站点身份。
     - 履约单的 `biz_code`（A5）要等 fulfillment 侧传进来才能用，本卡不改 fulfillment（见待定 M3-2）。
     - 地址校验与轨迹轮询用站点身份。
  5. 新旧切换：`LogisticsCutoverRouter` 按开关返回 legacy 或 SPI 适配器。`ChannelLogisticsService` 的 `logistics_outbound_call` 先登记、后购买的逻辑不动，所以切换前后幂等语义一致。
  6. 线格式对比：
     - 对同一个 `CreateShipmentCommand`，新旧两套打到录制服务器，断言路径 `/v2/shipments`、`/v2/shipments/{id}/buy`、Basic 认证头、请求 JSON（含 insurance、options.hazmat、reference）逐字段相同；
     - 同样比较 `/v2/trackers`、`/refund`、`/v2/scan_forms` 与地址校验 `/v2/addresses`。
  7. 文档：`channel/channel-logistics/CLAUDE.md` 的「非功能收尾 N」一节改为指向运行时熔断与方法声明；`docs/runbook/easypost-test-mode.md` 补「切换到真实测试 key 时，改连接 `easypost-main` 的 base-url 与凭证」。
- **验收**：
  - 原样通过：
    - app 集成：`FulfillmentFlowIntegrationTest`、`FulfillmentReturnChainIntegrationTest`、`ServiceAppointmentChainIntegrationTest`（三者用 easypost-mock，开关为 1 时跑接入包路径）、`AftersaleChainIntegrationTest`、`AftersaleFlowIntegrationTest`、`MultiWarehouseFreightIntegrationTest`；
    - 单测：fulfillment 的 `LabelServiceTest`、`VoidServiceTest`、`FulfillmentJobRowsTest`；user 的 `BuyerAddressZipStateTest`；channel-logistics 的 `LogisticsInboxRetentionJobTest`。
  - 随类迁移、断言不变：`EasyPostCodecTest`、`EasyPostMockAdapterTest`、`EasyPostSignatureTest`、`LogisticsTimeoutTest`、`AddressVerifierTest`、`AddressVerifierBreakerTest`、`LogisticsCircuitBreakerTest` 进 `channel-logistics-legacy`。接入包里有 `EasyPostShippingProviderMockTest` 与 `EasyPostShippingProviderTckTest`，前者覆盖比价、购买、可预测失败（666 oz 返回 422）、作废、轨迹、交接降级、面单下载，断言与 `EasyPostMockAdapterTest` 相同。
  - `LogisticsCutoverIntegrationTest`（easypost-mock 容器）：
    - `legacyBoughtThenSpiFindsPurchased`：用旧实现购买，让购买后的写库失败；翻开关后重试，新实现经 `findPurchased` 拿到同一张面单，easypost-mock 的购买计数仍为 1；
    - `spiBreakerOpensOnlyForQuoteAndBuy`：把 easypost-mock 置为全部返回 5xx，熔断打开后 `quote` 被挡，`voidShipment` 与 `queryTracking` 仍发出请求，`shop_channel_breaker_state{channel="easypost"}` 为 2；
    - `addressVerifier422IsNotOutage`：连续 422 不会让 `easypost-address` 熔断打开；
    - `webhookOldAndNewPath`：同一个签名事件打到 `/webhooks/logistics/easypost` 与 `/webhooks/logistics/easypost/easypost-main`，收件箱去重为 1 行。
  - `EasyPostWireParityTest` 通过（步骤 6）。
  - 类级检查：
    - ArchUnit 规则「简单名以 `EasyPost` 开头的类只在 `..channel.logistics.infrastructure.legacy..`」；
    - 正向对照：先 `./mvnw -B -q -pl channel/channel-logistics -am -DskipTests package`，`github/main` 上 `unzip -l channel/channel-logistics/target/channel-logistics-*.jar | grep -c EasyPost` ≥ 1，本卡后为 0；
    - `docker run --rm --entrypoint sh shop-app:local -c 'ls /app/plugins/logistics-easypost-*/plugin.jar'` 有结果。
  - dev 演示：`scripts/demo/e2e/reverse_flows.py` 46 / 46、`scripts/demo/e2e/gap_flows.py` 75 / 75、`scripts/demo/iteration-3.py` 全部通过、`scripts/demo/e2e/payment_flows.py` 54 / 54（L05 自动打单），都加 `--fast-label`。网关检查 `scripts/ops/gateway-domain-check.sh` 通过（旧 webhook 路径仍可达）。
  - **staging 观察项**（一周）：
    - 面单购买失败率与 `PROVIDER_ERROR` 待办数不高于切换前；
    - `logistics_outbound_call` 无「同一包裹两次购买」（SQL：按包裹幂等键 `GROUP BY` 后 `HAVING COUNT(*) > 1` 为 0）；
    - 轨迹 webhook 验签失败为 0；
    - `shop_channel_breaker_state{channel=~"easypost.*"}` 无打开；
    - 地址校验 p95 ≤ 3 秒；
    - 期中做一次切换演练（演练时有在途的自动打单）。
- **不做**：
  - 接真实 EasyPost 测试 key（P1 外部条件，复演按 `docs/runbook/easypost-test-mode.md`）；
  - 改 fulfillment 的调用方式或传入 `biz_code`；
  - 新增承运商；
  - 删除旧实现（MC）。
- **并行与冲突**：与 M5 预开发并行（不同目录）。`shop-spi-base` 加 `Address` 时 M4 的契约会用到：M4 在 M3 合并后变基。`application.yml` 的 `shop.channel.easypost.*` 原样保留，旧实现还要读。
- **待定**：
  - **M3-1 承运商映射表在数据库里，接入包不能直连数据库。** `EasyPostLogisticsProvider` 注入了 `CarrierMappingMapper`，读 `carrier_mapping` 表做双向映射，缓存 TTL。
    - 方案 A：平台把该提供方的映射行转成 JSON，放进 `CallContext.settings()["carrier-mapping"]`，用同样的 TTL 缓存。包内代码几乎不变，契约里只出现标准承运商码。
    - 方案 B：契约里透传 EasyPost 原始承运商码，由平台在调用前后做映射。
    - 推荐 A：符合规范页「外部系统的专有概念不进契约」，与 Shopify Carrier Service 由平台持有映射、调用时下发的做法一致。
  - **M3-2 履约调用拿不到订单的业务身份。** `ChannelLogisticsApi` 的方法只有 provider 与命令，没有 `biz_code`。
    - 方案 A：本卡按站点身份调用，`documentNo` 填发货单号（物流在一期只有 `vsmall.2c` 一套配置，结果相同）。
    - 方案 B：给命令加 `bizCode`，并改 fulfillment 的 9 个调用类。
    - 推荐 A：改动现有链路最少；B 留到二期出现商家自有物流账号时再做。
  - **M3-3 地址校验的平台默认实现。** `shop.channel.logistics.address-verifier=stub` 是 dev 默认值。推荐 `StubAddressVerifier` 作为平台默认实现留在平台。这个配置键的语义不变：`stub` 时根本不调包，`easypost` 时经接入包。

## M4 税（`TaxProvider` → `shop-spi-tax` + Stripe Tax 接入包；备用税率表作为平台默认实现）

> **执行结果（2026-11-18，PR #75，设计变更 platform-spi #820–#829）**：按「总控决定」W5-1 执行，卡内 `channel-tax-legacy`、`LegacyStripeTaxEngine`、`TaxCutoverRouter`、`spi.cutover.tax` 迁移、`stripe-tax-legacy` 改名与告警放宽、`TaxCutoverIntegrationTest#legacyCommitThenSpiReverse` 都不做；线格式对比改为对照迁移前录制的样本（#824）；包 code `tax-stripe`、提供方 code `stripe-tax`、包名 `com.yuanyuan.plugin.taxstripe`；身份绑定写 `providers` 列表（#826）。其余差异见 #820–#829。

- **目标**：Stripe Tax 的计算、提交、冲回经接入包完成；备用税率表（含 PR 11.5%）留在平台、作为平台默认实现；计价与税的测试不改断言通过；税务服务不可用时仍按备用税率收单；可一键切回旧客户端。
- **前置**：M3 已合并（合并顺序）；R1、R2、R5；A3（`trade_order.biz_code`；计价阶段还没有订单，用 A2 的 `BizIdentityApi.resolve` 按分组的商家与履约类型算）。
- **规格**：SPI 规范页（`TaxProvider` 行：补 `descriptor()`，备用税率表作为平台默认实现保留）；交易页「计价流水线」`TaxProvider`；专题「价格与金额一致性」§4.3；非功能基线 §4（Stripe Tax 降级）；`channel/channel-tax/CLAUDE.md`；`docs/design-changes/iteration-2.md` #12、#13、#53–#55、#58；iteration-5 #253、#450、#452、#538、#751。
- **改动范围**：
  - 新契约 `spi/shop-spi-tax`，包含：
    - `TaxEngineProvider extends CapabilityProvider`，端口：
      - `CalculationPort calculations()`：`calculate(ctx, TaxCalculationRequest) → TaxCalculation`，一次一个分组（一个发货地）；
      - `Optional<TransactionPort> transactions()`：`createFromCalculation(ctx, calculationId, reference, idempotencyKey) → TaxTransaction`、`reverse(ctx, TaxReversalRequest) → TaxReversal`、`lineItems(ctx, transactionId)`；
    - 标准模型：
      - `TaxCalculation(calculationId, lines(lineRef → taxAmount), shippingTax, expiresAt)`；
      - `TaxTransaction(transactionId, lines: List<TaxTransactionLine(providerLineId, lineRef, amount, taxAmount)>)`，`providerLineId` 承接现在存在 `tax_transaction` 里的 `original_line_item`；
      - 地址用 M3 新增的 `com.yuanyuan.spi.Address`；
    - 能力 `TaxCapability { CALCULATE, COMMIT, REVERSE_FULL, REVERSE_PARTIAL }`。

    TCK 为 `com.yuanyuan.spi.tax.tck.TaxEngineProviderTck`。
  - 新接入包 `plugins/shop-plugin-tax-stripe`（code `stripe-tax`，包 `com.yuanyuan.plugin.tax.stripe`）：移植 `StripeTaxClient`（calculations、`transactions/create_from_calculation`、`create_reversal`、line_items 分页；超时 1.5 秒，重试 1 次；写操作的 Idempotency-Key 为 `commit-{calculationId}` 与 `reverse-{refundNo}`；2xx 空响应或非 JSON 按网络错误处理）。
  - 新模块 `channel/channel-tax-legacy`（包 `com.yuanyuan.channel.tax.infrastructure.legacy`）：搬入 `StripeTaxClient`、`StripeApiException`、`TaxChannelConfiguration` 与测试 `StripeTaxClientTest`（连同 `src/test/resources/stripe/` 的样本）。新增 `LegacyStripeTaxEngine`，把 `StripeTaxClient` 包装成平台内部接口 `TaxEngine`。
  - `channel/channel-tax`：
    - 新增 `application/TaxEngine`（平台内部接口，方法与 `TaxEngineProvider` 的端口一一对应，异常统一为 `TaxEngineException(kind, outage, reason)`）、`application/SpiTaxEngine`、`application/TaxCutoverRouter`；
    - `application/TaxProviderService` 改为依赖 `TaxEngine`，不再依赖 `StripeTaxClient`。分支条件从 `StripeApiException.status` 与 `outage()` 换成 `TaxEngineException.outage()`，语义逐项对应；
    - `domain/FallbackRates`、`FallbackTaxCalculator`、`RegulatoryFees` 与 `application/TaxSettings` 不动；
    - 新增 `application/FallbackTaxEngineProvider`：进程内的平台默认实现，code `fallback`，挂在根身份 `2c`，用于身份没有绑定税务提供方或包被停用的情况；
    - `CLAUDE.md`。
  - `application.yml`：
    - 在 `shop.biz.identities.2c.capabilities.tax` 下加 `{provider: stripe-tax, settings: {connection: stripe-tax-main}}`（与 SPI 规范页配置示例一致）；
    - 加连接 `stripe-tax-main`：`provider: stripe-tax`，`environment: ${STRIPE_TAX_ENVIRONMENT:SANDBOX}`，`credentialRef: env:STRIPE_TAX_API_KEY`（未设时同旧配置一样回落到 `STRIPE_API_KEY`，由凭证读取实现支持 `env:A|B` 写法，或在部署脚本里把 `STRIPE_TAX_API_KEY` 补成同值，见待定 W5-3）；
    - `settings.base-url = ${STRIPE_TAX_BASE_URL:${STRIPE_BASE_URL:https://api.stripe.com}}`，`timeout = PT1.5S`，`retries = 1`。
  - 告警与看板：同 M3 的三个文件（追加 `stripe-tax-legacy`）。
  - 迁移 `V202612229731__config__spi_cutover_tax.sql`（`spi.cutover.tax`，enabled = 1）。
  - 测试 `app/src/test/java/com/yuanyuan/spi/cutover/TaxCutoverIntegrationTest.java`、`StripeTaxWireParityTest.java`。
- **步骤**：
  1. 契约与 TCK。TCK 断言：
     - 一次计算只有一个发货地；
     - 金额与税额是 `Money`，币种一致；
     - 写操作带幂等键，重复调用返回同一结果；
     - 网络错误、超时、429、5xx、鉴权失败抛 `SpiException`，类别依次为 `RETRYABLE`、`UNKNOWN_OUTCOME`、`RATE_LIMITED`、`RETRYABLE`、`AUTH_FAILED`；
     - 响应不一致（返回行与请求行对不上）抛 `SpiException(INVALID_REQUEST, reasonCode = "inconsistent_response")`，不计入熔断故障；
     - 地址无法定位抛 `BUSINESS_REJECTED`，原因 `ADDRESS_INVALID`。
  2. 重构 `TaxProviderService`，行为不变：
     - 先给现有的选择、降级、冷却、费用合并、提交与冲回幂等分支补一组以 `TaxEngine` 替身驱动的单测，测试名带 `Engine` 前缀，放进 `TaxProviderServiceTest`，原有用例不动；
     - 然后把 `Optional<StripeTaxClient>` 换成 `TaxEngine`（经路由器）。原来用 `stripe.isEmpty()` 判断「没配密钥」，改为判断 `TaxEngine.available()`：新路径看包是否 UP、连接凭证是否齐全；旧路径看 `StripeTaxClient` bean 是否存在；
     - 功能开关 `tax.stripe` 的语义不变：关闭时一律按备用税率估算，不调任何引擎。
  3. 平台默认实现 `FallbackTaxEngineProvider`：只实现 `calculations()`（`FallbackTaxCalculator` 加 `TaxSettings.fallbackRates()`，包含 PR 11.5%、`tax.registered-states` 门控、`tax.fallback.zip-rates`）；不声明 `COMMIT` 与 `REVERSE_*`。`TaxProviderService` 走到降级分支时，直接调这个默认实现，不经运行时，保证熔断打开或包被停用时也能收单。
  4. 熔断：
     - 旧模块的 `StripeTaxClient.breaker` 改名为 `stripe-tax-legacy`（配置仍读 `stripe-tax`），告警与看板同步放宽；
     - 熔断名 `stripe-tax`，`calculate`、`createFromCalculation`、`reverse` 经过熔断，`lineItems` 不经过；`inconsistent_response` 与 4xx 不算故障；
     - 熔断打开时 `SpiTaxEngine` 抛 `TaxEngineException(outage = true, reason = "circuit_open")`，调用方分支不变：计价走备用税率，提交与冲回抛 `CHANNEL_TAX_UNAVAILABLE`，由事件发布登记重试；
     - 冷却期 `tax.stripe.failure-cooldown` 仍在 `TaxProviderService` 里，不进运行时。
  5. 业务身份：
     - `quote`：按 `TaxGroup` 对应的分组身份（trade 在 A3 之后已经算出），门面签名不变。
     - `TaxRequest` 追加可空组件 `bizCode`，保留旧构造器；trade 不改，为空时用站点身份。见待定 M4-1。
     - `commit`、`reverse`、`adjust`：用 `orderNo` 作 `documentNo`，身份用站点身份。
  6. 线格式对比：同一个 SUBMIT 计算与一次部分冲回，新旧两套发到录制服务器。断言：
     - `POST /v1/tax/calculations` 的表单参数逐项相同（`line_items[n][reference]`、`[amount]`、`[tax_code]`、`shipping_cost[amount]`、`customer_details[address]...`）；
     - `create_from_calculation` 与 `create_reversal` 的 `Idempotency-Key` 相同。
- **验收**：
  - 原样通过：
    - app 集成：`TaxPromotionIntegrationTest`（stripe-mock，打开 `tax.stripe`，开关为 1 时走接入包）、`TradeChainIntegrationTest`、`DisputeChainIntegrationTest`、`FulfillmentReturnChainIntegrationTest`、`AdminContentOpsIntegrationTest`、`PriceFlowIntegrationTest`、`PromotionIntegrationTest`；
    - 单测：trade 的 `TaxEstimatedNoticeTest`、`AddressChangeRulesTest`、`OrderDisputeListenerTest`；channel-tax 的 `ZipFallbackRatesTest`、`FallbackAndFeesTest`。
  - 随类迁移、断言不变：
    - `StripeTaxClientTest` 进 `channel-tax-legacy`，接入包里有同断言的 `StripeTaxEngineProviderTest`（复用同一批样本 json）；
    - `TaxCircuitBreakerTest` 与 `TaxProviderServiceTest` 留在 channel-tax，只允许改构造方式（`StripeTaxClient` 改为 `LegacyStripeTaxEngine` 或 `TaxEngine` 替身），断言与用例名不变。
  - `TaxCutoverIntegrationTest`（stripe-mock 加 MySQL）：
    - `pluginDownStillCollectsWithFallback`：`tax.stripe` 打开，stripe-mock 暂停（Testcontainers `pause`）时下单成功，订单税标记为估算，provider 为 `FALLBACK`；收货地 PR 时税率为 11.5%；`shop_tax_fallback_total{stripe_enabled="true"}` 加 1；
    - `fallbackDisabledRejects`：`tax.fallback.enabled = false` 且 stripe-mock 暂停时，计价返回 `CHANNEL_TAX_UNAVAILABLE`，与 `gap_flows.py` 的税务场景一致；
    - `legacyCommitThenSpiReverse`：用旧实现提交，翻开关后用新实现部分冲回；`tax_reversal` 写入 1 行，stripe-mock 收到的冲回请求引用的是同一个交易 id；
    - `pluginDisabledUsesPlatformDefault`：用 R6 停用 `tax-stripe` 包后计价仍成功（平台默认实现）。
  - `StripeTaxWireParityTest` 通过；接入包 `StripeTaxEngineProviderTckTest` 通过。
  - 类级检查：
    - ArchUnit 规则「`StripeTaxClient`、`StripeApiException` 只在 `..channel.tax.infrastructure.legacy..`」；
    - 正向对照：先 `./mvnw -B -q -pl channel/channel-tax -am -DskipTests package`，`github/main` 上 `unzip -l channel/channel-tax/target/channel-tax-*.jar | grep -c StripeTaxClient` ≥ 1，本卡后为 0；
    - `ls /app/plugins/tax-stripe-*/plugin.jar` 在镜像里有结果。
  - dev 演示：`scripts/demo/e2e/gap_flows.py` 75 / 75（含税务场景）；其余三套结果不变。
  - **staging 观察项**（一周）：
    - **staging 的 `tax.stripe` 必须打开**（dev 默认关闭，不打开则接入包根本没有被调用）；
    - `shop_tax_fallback_total{stripe_enabled="true"}` 的日计数不高于切换前；
    - `tax_transaction` 中 PENDING 超过 1 小时的行数为 0；
    - 冲回失败重试次数不升；
    - `shop_channel_breaker_state{channel="stripe-tax"}` 无打开；
    - 计价 p95 不高于切换前加 50 毫秒（类加载与线程切换的开销）。
- **不做**：
  - 改 trade 的调用方式；
  - 改备用税率表与州规定费用的规则；
  - 接 Avalara；
  - 真实 Stripe Tax 核对（P0 外部条件：Stripe 测试 key）；
  - 删除旧实现（MC）。
- **并行与冲突**：与 M5 预开发并行。M4 与 M5 都把 `STRIPE_API_KEY` 作为凭证来源（Stripe Tax 未单独配 key 时），两张卡的连接各自独立，`application.yml` 只追加。
- **待定**：
  - **M4-1 计价阶段的业务身份。** 计价发生在下单前，`TaxRequest` 没有身份字段，一期的税务配置只在 `2c` 一层。
    - 方案 A：本卡加可空字段、为空时用站点身份，trade 不改。
    - 方案 B：trade 的 `TaxStep` 按分组传 `bizCode`。
    - 推荐 A，理由同 M3-2；B 等某个业务身份需要单独的税务账号时再做。
  - **M4-2 「平台默认实现」的含义。** SPI 规范页说备用税率表作为平台默认实现。这里有两种用法：没有绑定或包停用时作为提供方被选中；包调用失败时作为降级路径。推荐两种都由同一个 `FallbackTaxEngineProvider` 承担。降级路径不经运行时直接调用，理由是 SPI 规范页「降级路径写在平台一侧」，也和 Shopify Tax 在外部引擎超时时退回本地税率表的做法一致。

## M5 支付（`PaymentProvider` 拆五个端口 → `shop-spi-payment` + Stripe、PayPal 两个接入包；收款账号按业务身份配置的连接）

- **目标**：
  - 收款、退款、拒付、对账、钱包五个端口经两个接入包完成。
  - 收款账号由业务身份配置的连接决定，选中的提供方与连接落到单据上。
  - 退款按单据回到原提供方与原连接。
  - stripe-java 只在包目录里，清理前另经旧模块进入平台。
  - 支付演示脚本全过；对 paypal-mock 与 Stripe 测试模式各复演一遍。
  - 保留一键切回旧实现的开关，直到上线后稳定运行两周。
- **前置**：
  - M4 已合并（合并顺序）；
  - R1、R2、R5；
  - A4（`pay_order`、`refund_order` 的 `biz_code`）；
  - **12/11 前合并**（目标 12/10）。
  - 预开发不受前置限制，见总览派工第 1 步。
- **规格**：SPI 规范页「能力提供方的统一外形」（胖接口拆端口）、「SPI 调用规范」（`byCode` 定向、选中的提供方与连接落到单据、外部调用不在事务内）、「配置」（`vsmall.2c` 的 `payment` 绑定与 `connections`）、「迁移方案」（`PaymentProvider` 行）；支付页「渠道扩展：Provider SPI」「注册与路由」「Stripe 对接映射」；专题「交易状态机与钱货一致性」（先锁货再退钱）；`channel/channel-payment/CLAUDE.md`；`docs/runbook/stripe-test-mode.md`、`docs/runbook/paypal-test-mode.md`。
- **改动范围**：
  - 新契约 `spi/shop-spi-payment`（包 `com.yuanyuan.spi.payment`）：
    - 根接口 `PaymentProvider extends CapabilityProvider`，必备方法：
      - `WebhookPort webhooks()`：`parse(ctx, WebhookRequest) → ParsedWebhook`；
      - `Map<String, String> clientConfig(ctx)`：前端公开参数，如 PayPal 的 clientId 与 environment。
    - 五个端口：

      | 端口 | 方法 | 对应现有方法 |
      |---|---|---|
      | 收款 `Optional<PaymentsPort> payments()` | `create`、`inspect`、`confirm`、`query`、`cancel` | `createPayment`、`inspect`、`confirm`、`queryPayment`、`cancelPayment` |
      | 退款 `Optional<RefundsPort> refunds()` | `refund`、`query` | `refund`、`queryRefund` |
      | 拒付 `Optional<DisputesPort> disputes()` | `query`、`submitEvidence`、`accept` | `queryDispute`、`submitDisputeEvidence`、`acceptDispute` |
      | 对账 `Optional<ReconciliationPort> reconciliation()` | `fetchSettlement(day)`、`listEvents(since)` | `fetchSettlement`、`listEvents`（事件补拉归对账端口，因为它是「拿渠道侧事实与本地对齐」） |
      | 钱包 `Optional<WalletPort> wallet()` | `createWalletOrder`、`queryWalletOrder`、`ensureCustomer`、`detachPaymentMethod` | 同名方法（钱包类订单与已保存的支付工具都放这里，见待定 M5-6） |

    - 标准模型从 `ChannelPaymentApi` 的 record 搬过来（金额用 `Money`，枚举随契约复制一份）。写操作的结果用密封类型：`PaymentOutcome permits Succeeded, RequiresAction, Processing, Failed(failReason, channelCode)`，`RefundOutcome` 同理。业务结果（卡被拒、PayPal `INSTRUMENT_DECLINED`、`REFUND_TIME_LIMIT_EXCEEDED`）在结果里表达，不抛异常。
    - 能力枚举 `PaymentCapability`：`CARD`、`APPLE_PAY`、`GOOGLE_PAY`、`PAYPAL_WALLET`、`SAVED_METHODS`、`REFUND`、`PARTIAL_REFUND`、`DISPUTE_EVIDENCE`、`DISPUTE_ACCEPT`、`SETTLEMENT_REPORT`、`EVENT_BACKFILL`、`WALLET_ORDER`。
    - 包的声明：Stripe 声明 `CARD`、`APPLE_PAY`、`GOOGLE_PAY`、`SAVED_METHODS`、`REFUND`、`PARTIAL_REFUND`、`DISPUTE_*`、`SETTLEMENT_REPORT`、`EVENT_BACKFILL`；PayPal 声明 `PAYPAL_WALLET`、`WALLET_ORDER`、`REFUND`、`PARTIAL_REFUND`、`DISPUTE_*`、`SETTLEMENT_REPORT`、`EVENT_BACKFILL`。

    TCK 为 `com.yuanyuan.spi.payment.tck.PaymentProviderTck`。
  - 新接入包：
    - `plugins/shop-plugin-payment-stripe`（code `stripe`，包 `com.yuanyuan.plugin.payment.stripe`）：私有依赖 `com.stripe:stripe-java:34.0.0`；移植 `StripePaymentProvider` 与 `StripeJson`；SDK 网络重试 1 次，连接 2 秒、读取 10 秒，取自现配置。
    - `plugins/shop-plugin-payment-paypal`（code `paypal`，包 `com.yuanyuan.plugin.payment.paypal`）：JDK `HttpClient` 加私有 Jackson；移植 `PayPalPaymentProvider`、`PayPalJson`、`PayPalWebhookVerifier`；OAuth token 改存 `CallContext.tokens()`，`TokenCache` 由 R1 新增，见待定 W5-3。
  - 新模块 `channel/channel-payment-legacy`（包 `com.yuanyuan.channel.payment.infrastructure.legacy`）：原样搬入：
    - `StripePaymentProvider`、`StripeJson`、`StripeProperties`；
    - `PayPalPaymentProvider`、`PayPalJson`、`PayPalProperties`、`PayPalWebhookVerifier`；
    - `ChannelCircuitBreakingPaymentProvider`、`PaymentChannelConfiguration`；
    - 测试 `StripeJsonTest`、`StripePaymentProviderTest`、`StripeChannelStubTest`、`PayPalJsonTest`、`PayPalPaymentProviderTest`（连同 `src/test/resources/stripe/balance_transactions_2026-11-20.json`）。

    stripe-java 依赖移到这里；`channel/channel-payment/pom.xml` 去掉 stripe-java。
  - `channel/channel-payment`：
    - 新增 `application/PaymentSpiAdapter`：实现 `domain.PaymentProvider`，一个 code 一个实例，内部用全名引用 `com.yuanyuan.spi.payment.PaymentProvider`；
    - 新增 `application/PaymentCutoverRouter`、`application/PaymentConnectionResolver`、`application/PaymentErrorTranslator`、`infrastructure/PaymentConnectionBindingMapper`；
    - `application/ChannelPaymentService` 改为从路由器取提供方；
    - `application/PaymentWebhookService` 增加按连接验签；
    - `api/ChannelPaymentApi`：只追加，不改已有签名。`ChannelCreatePaymentCommand`、`ChannelConfirmCommand`、`ChannelRefundCommand`、`WalletOrderCommand`、`DisputeEvidenceCommand` 加可空组件 `bizCode`，保留旧构造器；`ChannelPaymentResult`、`WalletOrderView` 加组件 `connectionId`，保留旧构造器；
    - `CLAUDE.md`。
  - `modules/payment`：
    - `CheckoutPaymentService`、`PaymentApiService`（建支付尝试处）传入 `pay_order.biz_code`（A4）；
    - `SavedMethodService` 用站点身份；
    - 建 `pay_transaction`、`refund_order`、`pay_dispute` 时写入 `connection_id`：从结果取，退款与拒付从原交易复制；
    - 同一批类的 Mapper / Row 加列；
    - `ChannelRouter` 增加「身份允许的提供方」过滤，见待定 M5-2。
  - `web/web-hook/.../payment/`：新增 `PaymentWebhookController`（`POST /webhooks/payment/{code}/{connectionId}`）；`StripeWebhookController`（`/webhooks/stripe`）与 `PayPalWebhookController`（`/webhooks/paypal`）保留为默认连接的别名。
  - `application.yml`：
    - `shop.biz.identities.vsmall.2c.capabilities.payment`：`providers: [stripe, paypal]`，`settings: {stripe: {connection: stripe-vsmall, statementDescriptor: VSMALL}, paypal: {connection: paypal-vsmall}}`；
    - 连接 `stripe-vsmall`：`provider: stripe`，`environment: ${STRIPE_ENVIRONMENT:SANDBOX}`，凭证 `apiKey = env:STRIPE_API_KEY`、`webhookSecret = env:STRIPE_WEBHOOK_SECRET`，settings 为 `base-url`、`connect-timeout-ms`、`read-timeout-ms`、`max-network-retries`、`webhook-tolerance-seconds`、`return-url`；
    - 连接 `paypal-vsmall`：凭证 `clientSecret = env:PAYPAL_CLIENT_SECRET`、`webhookId = env:PAYPAL_WEBHOOK_ID`，settings 为 `base-url`、`client-id`、`webhook-verification`、`cert-hosts`、`cert-trust-pem`、`environment`、`brand-name`、超时；
    - `shop.biz.default-connections.payment: {stripe: stripe-vsmall, paypal: paypal-vsmall}`。

    以上取值都与现有 `shop.channel.stripe.*`、`shop.channel.paypal.*` 同源，旧配置原样保留给旧实现读。
  - 迁移：
    - `V202612229741__payment__connection_id.sql`：`pay_transaction`、`refund_order`、`pay_dispute`、`pay_customer`、`saved_payment_method` 各加 `connection_id VARCHAR(64) NOT NULL DEFAULT ''`。同一脚本回填存量：`provider = 'stripe'` 填 `stripe-vsmall`，`provider = 'paypal'` 填 `paypal-vsmall`。读取时空串按该提供方的默认连接处理。
    - `V202612229742__channel-payment__payment_connection_binding.sql`：新表 `payment_connection_binding`（`provider`、`object_type` 取 PAYMENT / CHARGE / REFUND / DISPUTE / CUSTOMER / WALLET_ORDER、`object_id VARCHAR(128)`、`connection_id`、`biz_code`、`created_at`，唯一键 `(provider, object_type, object_id)`），`db/table-owners.yml` 登记 `channel-payment`。
    - `V202612229743__config__spi_cutover_payment.sql`：`spi.cutover.payment`，enabled 取值见待定 M5-4。
  - 告警与看板：同 M3 的三个文件（`shop-channel-breaker-payment` 追加 `stripe-legacy|paypal-legacy`）。
  - `app/src/test/java/com/yuanyuan/ArchitectureRules.java`：第 90–95 行的「Stripe SDK 只在 channel-payment 的 infrastructure」改为「只在 `..channel.payment.infrastructure.legacy..`」。
  - 测试：
    - `app/src/test/java/com/yuanyuan/spi/cutover/PaymentCutoverIntegrationTest.java`、`PaymentRefundConnectionIntegrationTest.java`、`StripePaymentWireParityTest.java`、`PayPalWireParityTest.java`；
    - 接入包里的 `StripePaymentProviderTckTest`、`PayPalPaymentProviderTckTest`、`StripePluginStubTest`（由 `StripeChannelStubTest` 改写，断言不变）、`PayPalPluginTest`（由 `PayPalPaymentProviderTest` 改写，断言不变）。
  - 文档：`docs/runbook/incidents.md` 新增「支付切回旧实现」；`docs/runbook/stripe-test-mode.md` 与 `paypal-test-mode.md` 改为「改连接的凭证与 base-url」；`docs/handoff.md`「上线前配置」。
- **步骤**：
  1. **契约与 TCK（预开发）**。TCK 断言：
     - 声明的能力与端口一致，例如声明 `WALLET_ORDER` 必须有 `wallet()`；
     - 写操作必带幂等键：`create` 用 txnNo，`confirm` 用 txnNo 加令牌哈希（使用已保存的卡时为 `txnNo:saved`），`refund` 用 attemptNo，`submitEvidence` 用提交记录号，PayPal 建单用 requestId；
     - 错误分类按下面第 3 步的映射表；
     - webhook 错签名抛 `INVALID_REQUEST`，原因 `WEBHOOK_SIGNATURE_INVALID`；
     - 业务拒绝不抛异常；
     - 标准模型的 `toString` 不含卡号后四位以外的卡信息与邮箱。
  2. **两个接入包（预开发）**：
     - 照搬现有实现的请求形态，包括：Stripe 的 `allowed_payment_method_types=[card]`、`transfer_group = 父单号`、钱包按 `card.wallet.type` 识别、`queryPayment` 展开 `latest_charge.balance_transaction`、Balance Transactions 按 UTC 日翻页（超过 100 页报错）、`listEvents` 超过 50 页截断；PayPal 的 `PayPal-Request-Id`、401 刷新 token 后重试一次、next 链接只取路径、Transaction Search 映射、争议状态归一。
     - 截断与鉴权失败这类原来在包里打点的指标，改为在结果或异常里带标志：`EventPage.truncated`，`SpiException` 的 `reasonCode`。由平台打点。
     - 包里复制 `StripeJsonTest`、`PayPalJsonTest` 的样本与断言。
  3. **错误翻译**（`PaymentErrorTranslator`，与旧实现逐项一致）：

     | 接入包或运行时给出的 | 平台抛出 |
     |---|---|
     | `RETRYABLE`、`UNKNOWN_OUTCOME`（含运行时超时）、2xx 空响应 | `CHANNEL_PAYMENT_UNAVAILABLE`（结果未知，走补偿；不带 `notSent`） |
     | `RATE_LIMITED` | `CHANNEL_PAYMENT_RATE_LIMITED` |
     | `AUTH_FAILED`、`ACCOUNT_SUSPENDED` | `CHANNEL_PAYMENT_AUTH_FAILED` |
     | `INVALID_REQUEST` 且原因 `TOKEN_INVALID`（PayPal 404 同此） | `CHANNEL_PAYMENT_TOKEN_INVALID` |
     | `INVALID_REQUEST` 且原因 `STATE`（其余 4xx） | `CHANNEL_PAYMENT_STATE` |
     | `BUSINESS_REJECTED` 且原因 `ALREADY_REFUNDED`（Stripe `charge_already_refunded`、PayPal `CAPTURE_FULLY_REFUNDED`） | `CHANNEL_PAYMENT_ALREADY_REFUNDED` |
     | `UNSUPPORTED` 或端口缺失 | `CHANNEL_PAYMENT_PROVIDER_UNKNOWN`（同旧接口默认方法） |
     | 运行时熔断打开、并发上限拒绝（请求未发出） | `CHANNEL_PAYMENT_UNAVAILABLE`，文案变体 `circuitOpen`，details 带 `notSent = true` |

     `shop_payment_channel_errors_total{provider, kind = auth | rate_limited | unavailable}` 在这里打点。
  4. **熔断与「是否接受请求」**：
     - 旧模块 `PaymentChannelConfiguration.breaker(...)` 的渠道名改为 `stripe-legacy`、`paypal-legacy`（配置仍用 `Settings.from(env, "stripe" / "paypal")`），告警与看板同步放宽；
     - 熔断名 `stripe`、`paypal`（默认连接）。
     - 经过熔断的方法：`payments().create / inspect / confirm`、`refunds().refund`、`wallet().createWalletOrder / queryWalletOrder / ensureCustomer`。
     - 不经过：`query`、`cancel`、`refunds().query`、`disputes()`、`reconciliation()`、`detachPaymentMethod`、webhook。
     - 计入故障：`RETRYABLE`、`UNKNOWN_OUTCOME`、`RATE_LIMITED`、`AUTH_FAILED`。
     - 连接凭证不齐（等同旧实现 `ready()` 为假）时不经过熔断，直接抛 `CHANNEL_PAYMENT_UNAVAILABLE`。
     - `PaymentSpiAdapter.accepting()` 读运行时该熔断的状态，需要 R1 提供只读查询，见待定 W5-2。
     - `ready()` 为「包 UP 且默认连接凭证齐全」。`ChannelRouter.route` 与 `CheckoutPaymentService.confirm` 写本地状态前看 `isAccepting` 的逻辑不变。
  5. **连接的选择与落单**：
     - 新建支付：`PaymentConnectionResolver.forNew(provider, bizCode)` 沿身份链取 `capabilities.payment.settings.<provider>.connection`，例如 `dropship.self.vsmall.2c` 继承 `vsmall.2c` 的 `stripe-vsmall`。
     - 调用：`spiInvoker.provider(PaymentProvider.class, biz).byCode(provider).connection(connectionId).call(...)`。`.connection(...)` 若 R1 没有提供，由本卡在 `spi/shop-spi-runtime` 补，见待定 W5-2。
     - 结果回来后，写 `payment_connection_binding`（PAYMENT、CHARGE、CUSTOMER、WALLET_ORDER 各一行），并在 `ChannelPaymentResult.connectionId` 返回；payment 模块把它写进 `pay_transaction.connection_id`。
     - 已有单据：`queryPayment(provider, channelPaymentId)` 这类签名不带连接的方法，门面按 `(provider, object_type, object_id)` 查绑定表定连接；查不到（迁移前由旧实现建的单）时，用 `shop.biz.default-connections.payment.<provider>`。
     - **退款**：用 `ChannelRefundCommand` 里的 `channelChargeId`（PayPal 为 capture）或 `channelPaymentId` 查绑定，**不按当前身份配置重新路由**。退款单的 `connection_id` 从原交易复制。拒付、证据提交、接受拒付同理。
     - `fetchSettlement(provider, day)` 与 `listEvents(provider, since)`：遍历该提供方已配置的连接（一期只有一个），每个连接调一次，再合并结果。见待定 M5-3。
  6. **Webhook**：
     - 新路径 `/webhooks/payment/{code}/{connectionId}` 用该连接的 `webhookSecret`（Stripe）或 `webhookId`（PayPal）验签；
     - 旧路径用默认连接；
     - 收件箱 `payment_webhook_inbox` 的去重键 `(provider, channel_event_id)` 不变，所以同一事件不管从哪条路径进来、由哪套实现解析，都只发布一次 `ChannelPaymentEvent`；
     - PayPal 的 `api` 验签方式要回调 PayPal 的 `verify-webhook-signature`，这一步在包内完成，用该连接的 token。
  7. **新旧并存**：
     - 开关 `spi.cutover.payment`（feature_flag，缓存 30 秒）。`PaymentCutoverRouter.provider(code)` 每次调用读开关：1 返回 `PaymentSpiAdapter`，0 返回 `@LegacyImpl` 的旧 bean（旧 bean 仍套着 `ChannelCircuitBreakingPaymentProvider`）。
     - 切换安全的不变式，每条都有测试：
       - 同一 provider code；
       - 同一外部账号：启动时 `PaymentCutoverConsistencyCheck` 比较 `shop.channel.stripe.api-key` 与连接 `stripe-vsmall` 凭证的 SHA-256，PayPal 比较 client-id 与 secret，不一致时非 local profile 启动失败；
       - 同样的幂等键与请求形态（线格式对比测试）；
       - 收件箱与补偿在平台侧。
     - **切换时在途的支付**：
       - 支付尝试由旧实现创建、状态为处理中或需要验证时，后续的 confirm、query、cancel 由新实现处理。走的是同一 PaymentIntent 或 PayPal Order，同一幂等键，渠道侧去重。
       - 3DS 回跳后的确认同理。
       - 反方向也成立。
     - **切换时在途的退款**：`RefundEngine` 按 `attemptNo` 重发，渠道按 Idempotency-Key 或 PayPal-Request-Id 去重。退款失败进入待办的条件（TRANSIENT 集合）不变。
     - **webhook**：切换前后到达的事件都按收件箱去重；两套实现用同一个密钥验签。
     - **对账**：按 provider 加日跑，与实现无关；`settlement_line` 的匹配键 `(provider, channel_ref, type)` 不变。
     - **熔断状态**：两套各有各的熔断（旧的在包装类里，新的在运行时）。切换后新路径的熔断从关闭开始计。切换不会把正在打开的熔断「带过去」，这是可接受的：切回通常就是因为新路径异常。
     - **保留期**：开关和旧模块保留到上线后稳定运行两周（不早于 2027-01-18），由 MC 删除。在此之前，旧模块的单测与 `PaymentCutoverIntegrationTest` 的切回用例每次门禁都要跑。（作废：2026-11-21 MC 已删除旧模块与开关，PR #{{MCPR}}；切回用例随旧实现删除，与切换无关的 webhook 与熔断用例移到 `com.yuanyuan.spi.payment.PaymentChannelIntegrationTest`。）
  8. **身份与路由**：`ChannelRouter`（`provider_route`）只在「身份配置允许的提供方」里选。一期 `vsmall.2c` 允许 `[stripe, paypal]`，与现状等价。收银台可用支付方式的计算不变，见待定 M5-2。
  9. **线格式对比**：
     - Stripe 比较：建 PaymentIntent、服务端确认（ConfirmationToken）、用已保存的卡确认、部分退款、提交拒付证据、Balance Transactions 翻页、建 Customer、detach。逐项断言 method、path、`Idempotency-Key`、表单参数（含 `expand[]`、`metadata[...]`）。
     - PayPal 比较：建单、capture、退款、OAuth 取 token、`verify-webhook-signature`（原始请求体逐字节拼入）、Transaction Search 翻页。逐项断言 `PayPal-Request-Id` 与 JSON 体。
  10. ArchitectureRules：
      - 改 Stripe 规则（见改动范围）；
      - 新增「`PayPal*` 与 `Stripe*Provider` 类只在 `..channel.payment.infrastructure.legacy..`」；
      - 新增「`com.stripe..` 不得被 `..channel.payment.infrastructure.legacy..` 以外的平台类引用」，并配一个故意违规的夹具证明它生效。
- **验收**：
  - 原样通过（文件不改）：
    - app 集成：`PaymentFlowIntegrationTest`、`PayPalFlowIntegrationTest`、`DisputeChainIntegrationTest`（含 `channelDisputeCallsMatchStripeMock`）、`TradeChainIntegrationTest`、`AftersaleChainIntegrationTest`、`FulfillmentReturnChainIntegrationTest`、`ServiceAppointmentChainIntegrationTest`、`VirtualGoodsChainIntegrationTest`、`PrivacyRightsIntegrationTest`。开关为 1，经 `ChannelPaymentOverrides` 包装的是新门面。
    - payment 单测：`ChannelRouterTest`、`DisputeServicesTest`、`PaymentCompensationTest`、`PaymentMappingsTest`、`PaymentPrivacyHandlerTest`、`PaymentResultProcessorTest`、`ReconcileJobTest`、`ReconcileServiceTest`、`RefundEngineTest`、`SavedMethodServiceTest`、`ZeroSettleTest`。
    - channel-payment：`WebhookInboxRetentionJobTest`。

    若因 `ChannelRouter` 增加过滤需要给 `ChannelRouterTest` 加用例，只能新增用例，原用例不动。
  - 随类迁移、断言不变：`StripeJsonTest`、`StripePaymentProviderTest`、`StripeChannelStubTest`、`PayPalJsonTest`、`PayPalPaymentProviderTest` 进 `channel-payment-legacy`，接入包里各有同断言的副本（见改动范围）。
  - `PaymentRefundConnectionIntegrationTest`（**退款回到原收款提供方与连接**）：
    - 两个连接 `stripe-a`、`stripe-b`，分别指向两个 WireMock，按 Stripe 形态应答；
    - `vsmall.2c` 绑定 `stripe-a` 时下单并支付，`pay_transaction.connection_id = stripe-a`；
    - 把配置改为 `stripe-b`（经 `BizConfigSource` 刷新，由 R1 新增）后发起部分退款：WireMock A 收到 `POST /v1/refunds`，B 收不到任何请求；`refund_order.connection_id = stripe-a`；
    - 再下一单：走 `stripe-b`；
    - 一笔 PayPal 支付的订单，在身份的 providers 改为 `[stripe]` 后退款，仍发往 paypal-mock。
  - `PaymentCutoverIntegrationTest`（stripe-mock 与 paypal-mock 容器）：
    - `legacyCreatedSpiRefunds`：开关为 0 时支付成功，翻到 1 后退款，退款成功，`refund_attempt` 的幂等键与渠道请求头一致；
    - `spiCreatedLegacyRefunds`：反方向；
    - `webhookParsedByOtherImplPublishesOnce`：旧实现创建的支付，其 `payment_intent.succeeded` 由新实现验签解析，`ChannelPaymentEvent` 只发布一次；重复投递返回 `DUPLICATE`；
    - `circuitOpenCarriesNotSent`：新路径熔断打开后 `confirm` 收到的异常 `ChannelPaymentError.notSent(e) == true`，`isAccepting("stripe")` 为 false，`CheckoutPaymentService.confirm` 撤回提交；
    - `inconsistentKeyFailsStartup`：两边密钥不一致时，staging profile 的上下文启动失败。
  - `StripePaymentWireParityTest`、`PayPalWireParityTest` 通过；两个接入包的 TCK 测试通过。
  - **SDK 检查**：
    - 正向对照：`github/main` 上 `channel/channel-payment` 的计数为 1。
    - 合并时（回退窗口内）：

      ```bash
      ./mvnw -B -pl app -am dependency:tree -Dincludes=com.stripe:stripe-java -DoutputFile=target/dependency-tree.txt
      grep -c 'com.stripe:stripe-java' channel/channel-payment/target/dependency-tree.txt          # 0
      grep -c 'com.stripe:stripe-java' channel/channel-payment-legacy/target/dependency-tree.txt   # 1
      grep -B1 'com.stripe:stripe-java' app/target/dependency-tree.txt                             # 上一行是 com.yuanyuan:channel-payment-legacy
      docker run --rm --entrypoint sh shop-app:local -c 'ls /app/plugins/payment-stripe-*/lib/' | grep -c stripe-java   # 1
      ```

    - MC 清理后（不在本卡）：`grep -c 'com.stripe:stripe-java' app/target/dependency-tree.txt` 为 0，`unzip -l app/target/shop-app.jar | grep -c 'BOOT-INF/lib/stripe-java'` 为 0。（MC 已验收，两项均为 0，见 platform-spi #895。）
  - `python3 scripts/check-table-owners.py` 退出码 0。
  - dev 演示（合并后）：
    - `scripts/demo/e2e/payment_flows.py --fast-label` 54 / 54；
    - `scripts/demo/iteration-5/paypal.py` 全部通过（paypal-mock 复演）；
    - `scripts/demo/iteration-3.py`（stripe-mock 自签 webhook 到旧路径 `/webhooks/stripe`）通过；
    - `reverse_flows.py` 46 / 46、`gap_flows.py` 75 / 75、`oversell.py` 8 / 8（错开一小时）。
  - **Stripe 测试模式复演**：拿到 Stripe 测试 key（P0 外部条件）后，按 `docs/runbook/stripe-test-mode.md` 在 dev 改连接 `stripe-vsmall` 的凭证与 base-url，开关为 1 跑一遍 `payment_flows.py` 的卡类场景与 3DS，再翻成 0 跑一遍。（MC 后只跑接入包一遍。）复演前本项记「对 stripe-mock 通过」，不记为达成，见待定 M5-5。
  - **staging 运行一周的观察项**（12/11–12/18 每天看一次，记入 `docs/handoff.md`）：
    1. 支付成功率与切换前一周持平（`pay_transaction` 中 SUCCEEDED 占非放弃尝试的比例）；处理中超过 15 分钟的尝试数为 0。
    2. `shop.spi.calls{spi="payment", outcome!="ok"}` 与 `shop_payment_channel_errors_total` 的日计数不升；`shop_channel_breaker_state{channel=~"stripe|paypal"}` 无打开。
    3. webhook：收件箱验签失败为 0；从发布到 `ChannelPaymentEvent` 被处理的延迟不升。
    4. 退款：`refund_order` 中失败或进入待办（`RefundExceptionService`）的数量为 0；所有退款单的 `connection_id` 与原交易一致（SQL 用本模块两张表的 `txn_no` 关联，不跨模块）。
    5. 对账：`payment.reconcile` 每天跑完，`settlement_diff` 无新增的未解释差异（stripe-mock 下只能看批次跑通；PayPal 对账在 staging 默认关闭，不看）。
    6. 运行时：`spiPlugins` 中 `payment-stripe`、`payment-paypal` 为 UP；JVM 的 metaspace 与线程数在一周内不单调上涨。
    7. 延迟：`createPayment` 与 `confirm` 的 p95 不高于切换前加 100 毫秒。
    8. 切换演练（周中一次）：有在途支付（一笔停在需要 3DS）与在途退款时把开关翻成 0，完成这两笔；再翻回 1，跑 `payment_flows.py --only L02 --only L03`。全程无重复扣款、无重复退款。（MC 后不再适用：没有开关可翻，staging 只看第 1–7 项）
  - **生产取值**：`docs/handoff.md`「上线前配置」写明 `spi.cutover.payment` 的生产取值与切回步骤。（MC 后作废：开关已停用、代码不读，没有切回步骤；handoff 该项改为「无需配置」。）
- **不做**：
  - Stripe Connect 与入驻商家各自的收款账号（二期；本卡只把模型做好，`s1024.vsmall.2c` 配置示例不落地）；
  - 新增支付方式；
  - 改 `RefundEngine`、`DisputeProcessor` 等业务规则；
  - 改 `payment_webhook_inbox` 结构；
  - 删除旧实现与开关（MC；原写上线后稳定两周，2026-11-21 用户决定提前，已完成，PR #{{MCPR}}）；
  - 改收银台前端（`clientConfig` 的取值不变）。
- **并行与冲突**：预开发与 M3、M4 并行（只碰新目录）。合并前变基，与 M2、M3 都改 `web/web-hook`（不同控制器）。`modules/payment` 只有本卡在本波次改，但与 A4 改同一批类：A4 必须先合并。根 `pom.xml` 的 `stripe-java.version` 留在 `dependencyManagement` 里，因为旧模块与接入包都用它。
- **待定**：
  - **M5-1 连接 id 怎样落到单据、怎样在后续调用里找回。**
    - 方案 A：`ChannelPaymentApi` 里 `(provider, id)` 形式的方法都加带 `connectionId` 的重载，payment 模块调用处改用重载。问题在于 payment 有 11 个单测用 Mockito 打桩旧签名，调用处一改，这些打桩就失配，等于改测试。
    - 方案 B（本卡采用）：渠道模块自己记一张 `payment_connection_binding`，按渠道对象 id 找回连接；同时把 `connection_id` 写进 `pay_transaction` 等单据，供查询与报表使用。
    - 推荐 B：领域模块与其测试基本不动，符合「上线前只加不改」。Stripe Connect 平台也是按对象所属账号（`Stripe-Account` 头）定向，与按对象记账号的做法一致。代价是连接信息有两处：路由以绑定表为准，单据上的是副本。若总控更看重单一来源，可选 A，但需要允许修改 payment 单测里的打桩参数。
  - **M5-2 `provider_route` 表与身份配置的 `providers` 是两套路由。** 推荐：身份配置决定「允许哪些提供方、各用哪个连接」；`provider_route` 在允许范围内按支付方式、币种、金额、灰度选。一期两者结果等价。这与 Shopify Payments 的做法一致：店铺级启用渠道，结账规则在启用范围内选择。
  - **M5-3 对账按连接还是按提供方。** `settlement_batch` 的唯一键是 `(provider, settle_date)`，多连接时会冲突，改唯一键不属于「只加列」。推荐：一期每个提供方只有一个连接，按提供方对账不变；二期多连接时新增带 `connection_id` 的唯一索引，并另建一张批次表迁移，不改旧表。
  - **M5-4 开关的迁移默认值，以及生产何时打开。**
    - 方案 A：迁移里写 1，dev、staging、生产一致，门禁里的集成测试自动覆盖新路径。
    - 方案 B：写 0，staging 部署后手动打开，生产在「上线前配置」打开。
    - 推荐 A：B 会让 CI 默认测旧路径，而「在 staging 运行一周」测的必须是新路径。若总控担心 dev 上的其他演示被影响，可在 12/11 合并时用 A，同时在 runbook 写明「出现支付异常先切回再排查」。
  - **M5-5 Stripe 测试模式复演依赖外部 key。** 主计划要求「对 Stripe 测试模式复演一遍」，但 Stripe 测试 key 仍是 P0 外部条件（`docs/handoff.md`）。推荐：12/11 合并的条件只要求 stripe-mock 加线格式对比测试通过；测试模式复演在拿到 key 后补做。新旧两套都没有在真实 Stripe 上跑过，对比测试已证明请求逐项相同，所以生产按新路径上线不比旧路径多出风险。key 到 12/18 仍未到位时，在 `docs/handoff.md` 风险栏记明。
  - **M5-6 「钱包」端口的范围。** 主计划只写了「钱包」。现有代码里与钱包相关的有两类：PayPal 钱包订单（`createWalletOrder`、`queryWalletOrder`），以及已保存的支付工具（`ensureCustomer`、`detachPaymentMethod`）。Apple Pay、Google Pay 是卡的子类型，归收款端口。推荐两类都放钱包端口，并在支付页补一句定义。
  - **M5-7 已保存的卡与连接绑定。** Stripe 的 Customer 与 PaymentMethod 属于具体账号；换连接后，已保存的卡在新账号下不可用。推荐一期不处理迁移，保存卡时记录连接，换连接时由收银台按连接过滤已保存的卡（二期多账号时再做）。本卡只写入 `pay_customer`、`saved_payment_method` 的 `connection_id`。

## 全波次待定

- **W5-1 SDK 移出与「切回开关」的时序矛盾（影响主计划里程碑口径）。**
  - 现象：主计划里程碑写「12/11–12/18 平台 classpath 上不再有渠道 SDK」，同时要求 M5「保留一键切回旧实现，直到上线后稳定两周」。旧实现本身依赖 stripe-java（M1 同理依赖 JavaMail）。生产第一个镜像就包含迁移，没有可以回滚的旧镜像。
  - 方案 A：本波次全部保留旧实现，放进 `*-legacy` 模块；合并时验「SDK 只经 legacy 一条路径进入平台」，上线后稳定两周再由 MC 删除并验「依赖树为 0」。
  - 方案 B：M1–M4 不保留旧实现，只有 M5 保留。M1–M4 出问题时只能热修或用 R6 降级。
  - 推荐 A：生产只能靠开关回退。主计划里程碑改为「新实现为默认路径；SDK 只经 legacy 模块进入，2027-01-18 后清零」。
- **W5-2 运行时要支持「按方法声明熔断」与「只读熔断状态」。**
  - 现象：现有熔断是逐方法挑选的（物流的 `findPurchased`、支付的查询与补偿都刻意不经过熔断），支付还依赖熔断状态的只读查询（`isAccepting`）和「未发出」标记（`notSent`）。R1 卡只写了「用 `ChannelCircuitBreaker` 实现 `InvocationGuard`」，B3 卡写了按包的超时与并发。
  - 方案 A：R1 在 `shop-spi-base` 加方法级注解，例如 `@SpiOperation(breaker = true/false, timeoutMs)`；`SpiInvoker` 提供 `isAccepting(contract, code, connectionId)` 与 `.connection(id)`；运行时拒绝时 `SpiException` 带「未发出」标记。
  - 方案 B：先由 M3 在 `shop-spi-runtime` 补上。
  - 推荐 A，在 R1 开工前补进 R1 卡。若 R1 已合并而没有这些能力，M3 是第一个需要它们的卡，由 M3 在 `spi/shop-spi-runtime` 补（改动范围随之扩大，需总控批准），M5 复用。熔断名按总览「熔断与指标连续」取，保证告警规则不用改。
- **W5-3 凭证读取、`credentialRef` 语法与 `TokenCache` 的实现由谁提供。**
  - 现象：R1 卡的步骤里没有 `CredentialAccessor` 与 `TokenCache` 的实现；波次 3 的 K2、N1 也要用。
  - 推荐：
    - R1 提供 `credentialRef` 两种写法：`env:<变量>`（支持 `env:A|B` 回落）与 `secret:<路径>`（Secrets Manager，一期 Docker 部署时由部署脚本注入成环境变量）。
    - `TokenCache` 一期用进程内实现，带过期与提前刷新：PayPal token 有效约 9 小时，多副本各换一次可以接受。
    - 若 R1 未提供，由波次 3、5 中第一个需要它的任务补，其余复用。
- **W5-4 集成测试怎样拿到包目录。**
  - 现象：app 的集成测试要加载 `plugins/*` 的产物，但 app 的运行时 classpath 不能依赖接入包。
  - 推荐（由 R2 定，本波次照用）：
    - app 以 test 范围、`<type>zip</type>` 依赖各接入包的产物；
    - 在 `process-test-resources` 阶段解压到 `app/target/test-plugins`，测试配置 `SHOP_PLUGINS_DIR` 指向它；
    - 依赖上加 `<exclusions><exclusion><groupId>*</groupId><artifactId>*</artifactId></exclusion></exclusions>`，否则 stripe-java 等会经传递依赖进入测试 classpath，线格式对比测试与 SDK 检查都会失真。
- **W5-5 新契约与仍保留的旧接口同名。** 旧的 `channel.payment.domain.PaymentProvider`、`channel.logistics.api.LogisticsProvider`、`channel.tax.api.TaxProvider`、`channel.open.domain.SupportProvider`、`channel.messaging.api.ChannelProvider` 在本波次都保留，测试替身与门面要用。推荐：新契约用不同的名字，即 `MessagingProvider`、`SupportToolProvider`、`ShippingProvider`、`TaxEngineProvider`；支付保留规范页示例里的 `PaymentProvider`，旧接口在 MC 时删除。SPI 规范页「迁移方案」表同步改名。
- **W5-6 「调用点改为经 SpiInvoker」的范围。** 推荐解读为渠道模块的 application 层（见总览「先说结论」第 5 条）。领域模块（payment 16 个类、fulfillment 9 个、trade 9 个、notification 9 个、cs 2 个）不改调用方式。主计划该句改为「渠道模块内部改为经 `SpiInvoker` 调接入包，领域模块调用的门面不变」。
- **W5-7 切换开关的默认值违背「新功能开关默认 0」的约定。** 波次 3 的约定是新功能开关默认 0。本波次的开关不是新功能，而是「用哪套实现」，而且 staging 那一周必须测新实现。推荐迁移写 1（M5 见 M5-4），在 `docs/handoff.md`「上线前配置」写明这是有意的例外。
- **W5-8 排期。** 五张卡合计约 26–29 人日；按主计划的串行链（M2 → M3 → M4 → M5），在 12/3–12/11 内排不下。推荐：
  - 串行只约束合并顺序；
  - M5 的契约、TCK、两个接入包与线格式对比测试在 R5 合并后立即开始预开发；
  - 若 R 泳道晚于 12/1 合并，12/8 时优先保 M5（主计划指定的支付迁移）与 M4，M1–M3 可以推迟（各卡代码上互不依赖）。
- **W5-9 Webhook 新旧路径并存与下线。** 推荐：
  - 新路径与旧路径并存；
  - 外部后台（Stripe Dashboard、PayPal Developer、EasyPost）登记新路径的时机，放在上线稳定后，由 MC 一并处理；
  - 旧路径在外部登记全部改完后再下线。

  这也是 Stripe、Shopify 换 webhook 端点的通行做法：先加新端点、两边同时收，确认后删旧的。
- **W5-10 业务身份前置。** SPI 规范页要求「业务身份必传，不默认成根身份」。门面签名不带身份的调用，按「识别」一节用单据身份或站点身份（`vsmall.2c`），不回落到根身份 `2c`。所以本波次需要 A2，以及 A3–A6 中对应的单据列（见总览「依赖与前置调整」）。A 泳道如果推迟，对应的 M 卡改为全部用站点身份；落单的 `biz_code` 由 A 任务合并后补。

## 上线后，不在本次范围

- **AI2 影子模式与首批 L2**、**AI3 限额内的钱与上新**：主计划已定在上线后。AI2 要在 AI1 运行满 30 天后，用真实运行数据出影子期报告；AI3 要在 AI2 稳定运行后。两者都依赖「限额初始值」与律师意见（主计划「需要你处理的事项」）。进入时由总控按本文件同样的格式展开，存为 `docs/plans/platform-spi-wave5b.md`。
- **MC 渠道旧实现清理**（本文件新增，见 W5-1；原写上线后稳定两周，总控决定改到 12/18 冻结前，2026-11-21 用户决定再提前到当天，**已完成**，见本节末「执行结果」）。内容：
  - 删除 `channel/channel-{messaging,logistics,tax,payment}-legacy` 四个模块、`channel-open` 的 `infrastructure/legacy` 包、五个 `spi.cutover.*` 开关（迁移脚本把它们置为已删除，不删行）、`@LegacyImpl` 与各 `*CutoverRouter`；
  - 旧接口改名或删除；
  - 外部后台改登记新 webhook 路径后，下线旧路径。

  验收：

  ```bash
  ./mvnw -B -pl app -am dependency:tree -Dincludes=com.stripe:stripe-java,org.eclipse.angus,jakarta.mail -DoutputFile=target/dependency-tree.txt
  grep -c -E 'stripe-java|angus|jakarta\.mail' app/target/dependency-tree.txt   # 0
  unzip -l app/target/shop-app.jar | grep -c -E 'BOOT-INF/lib/(stripe-java|angus-mail|jakarta\.mail)'   # 0
  ```

  另外，ArchUnit 规则「平台类不引用 `com.stripe..`、`jakarta.mail..`」通过。M1 的 JavaMail 计数为 0 还取决于 M1-1 采用方案 A。

  > **执行结果（2026-11-21，PR #{{MCPR}}，设计变更 platform-spi #891–#896）**：用户 2026-11-21 决定不等 staging 一周、立即做（见 W5-1）。M1–M4 按总控决定没有建旧模块与开关，所以 MC 只清理支付：删除 `channel/channel-payment-legacy`、`@LegacyImpl`、`PaymentCutoverConsistencyCheck`，`PaymentCutoverRouter` 改为 `PaymentProviderRegistry`；开关 `spi.cutover.payment` 由 `V202612229406` 标已停用（不删行、enabled 保持 1，回退到 MC 之前的镜像时仍走接入包）。与本节的差异：`domain.PaymentProvider` 是模块内部端口，保留不改名；旧 webhook 路径按 W5-9 保留为别名，不下线。验收：上面三条命令（stripe-java、angus、jakarta.mail）与 `grep -c 'com.stripe:stripe-java' app/target/dependency-tree.txt`、`unzip -l app/target/shop-app.jar | grep -c 'BOOT-INF/lib/stripe-java'` 均为 0；ArchUnit「平台类不引用 `com.stripe..`」去掉 legacy 豁免后通过；删除与保留的测试清单见 platform-spi #895。
