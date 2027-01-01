# channel-logistics — 物流渠道（平台侧编排；EasyPost 在接入包）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
物流渠道的平台侧编排（平台 SPI 计划 M3 起）：对外门面 `ChannelLogisticsApi` / `AddressVerifier` / `LogisticsWebhookApi` 签名不变；外呼登记（先登记后购买）、webhook 收件箱、承运商映射表、保留期任务留在这里；EasyPost 的 REST 客户端、编解码、验签与地址校验在接入包 `plugins/shop-plugin-logistics-easypost`（契约 `spi/shop-spi-logistics` 的 `ShippingProvider`），经 `SpiInvoker` 调用。详见设计分页：11-履约与物流；专题 01-系统交互；SPI 规范页。

## 平台 SPI 计划 M3（变更 platform-spi #870–#879、#890）
- `application.ShippingSpiAdapter`（实现模块内的 `api.LogisticsProvider` 与 `domain.PurchaseLookup`，code `easypost`）：经 `SpiInvoker.provider(ShippingProvider, 站点身份).byCode(code)` 调包；平台 DTO ↔ 契约模型；每次调用把 `carrier-mapping` 叠进 `CallContext.settings()`；`SpiException` 翻译回原错误码：熔断打开 → CHANNEL_LOGISTICS_UNAVAILABLE（circuitOpen 文案），面单 / 比价被拒 → CHANNEL_LOGISTICS_LABEL_REJECTED（details.reason、providerCode），webhook 请求非法（含不存在的连接）→ CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID，其余 → CHANNEL_LOGISTICS_UNAVAILABLE。业务身份用站点身份 `shop.biz.site-identity`（M3-2 方案 A），购买以 `cmd.reference()` 作单据号。
- `application.AddressVerifierSpiAdapter`：`shop.channel.logistics.address-verifier=easypost` 时经包的地址校验端口；任何失败抛 CHANNEL_ADDRESS_VERIFY_UNAVAILABLE（调用方跳过校验）。`stub`（缺省）时用平台默认实现 `infrastructure.StubAddressVerifier`，不调包（M3-3）。
- `application.CarrierMappingSettings`：`carrier_mapping` 表按提供方转成 JSON（5 分钟缓存，为空时每次重读），M3-1 方案 A。
- `application.LogisticsSpiConfiguration`：装配上面两个 Bean，并 `registerBreaker` 提前建好运行时熔断 `easypost`（地址校验为 easypost 时再建 `easypost-address`），指标启动即注册。
- 熔断由契约方法上的 `@SpiOperation` 决定，与迁移前逐项一致：比价、购买经过 `easypost`；查已购、下载面单、作废、轨迹、交接、webhook 不经过；地址校验单独 `easypost-address`（400 / 404 / 422 不计入）。配置键 `shop.channel.breaker.easypost[-address].*`、`CHANNEL_BREAKER_ENABLED`、告警与看板原样生效。
- webhook：`LogisticsWebhookApi.receive(provider, connectionId, headers, body)`（api 只加 default 方法），web-hook 新路径 `/webhooks/logistics/{code}/{connectionId}`；旧路径 `/webhooks/logistics/{provider}` 是默认连接的别名。收件箱去重键 (provider, provider_event_id) 不变。
- 连接与绑定（`application.yml`）：根身份 `2c` 的 `capabilities.logistics.providers: [easypost]`、`settings.easypost.connection: easypost-main`；连接 `easypost-main` 的凭证与参数引用 `shop.channel.easypost.*`（`shop.channel.easypost.*` 仍是唯一取值来源）。
- 没有旧实现、没有切换开关（总控决定 W5-1）；回退只有回退 PR 或 R6 停用包（停用后打单报渠道不可用、地址校验跳过）。

## 包结构
- `com.yuanyuan.channel.logistics.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.channel.logistics` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.channel.logistics.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `AddressVerifier`：地址校验。`shop.channel.logistics.address-verifier=stub`（默认，EasyPost 测试 key 到位前）或 `easypost`（`EASYPOST_API_KEY`）；超时 3 秒、不重试，失败抛 `CHANNEL_ADDRESS_VERIFY_UNAVAILABLE`
- EasyPost 连接配置 `shop.channel.easypost.{base-url, api-key, webhook-secret}`（环境变量 `EASYPOST_BASE_URL` / `EASYPOST_API_KEY` / `EASYPOST_WEBHOOK_SECRET`）。dev / staging 在测试 key 到位前指向本地模拟服务 easypost-mock（`deploy/docker/easypost-mock`，接口子集、可预测失败与 webhook 签名见其 README）；切换见 `docs/runbook/easypost-test-mode.md`
- 只被 fulfillment、user（地址校验，设计变更 iteration-1 #4）与 web-hook 调用（ArchUnit）
- 迭代 3 切片 0 契约（实现随切片 1：EasyPost 本地模拟服务与适配器，用户决定 #1；`docs/design-changes/iteration-3.md` #12、#13、#32）：
  - `ChannelLogisticsApi`（只被 fulfillment 调用）：`quote`、`createShipment`（幂等键 package.idempotency_key）、`voidShipment`、`subscribeTracking`、`queryTracking`、`createHandover`；DTO `PostalAddress`（toString 掩码）、`Parcel`、`ShipmentDraft`、`ShipmentOptions`、`RateQuote`、`CreateShipmentCommand` / `Result`、`VoidResult`、`TrackingEvent`、`HandoverResult`
  - `LogisticsProvider`（模块内的提供方接口，M3 起只有 `ShippingSpiAdapter` 实现；`parseWebhook(connectionId, request)` 为 M3 追加的 default 方法）：`code`、`capabilities`、`quote`、`createShipment`、`voidShipment`、`subscribeTracking`、`queryTracking`、`parseWebhook`、`createHandover`
  - `LogisticsWebhookApi`（只被 web-hook 调用）：`receive(provider, headers, body)` 验签 → logistics_webhook_inbox → 同事务发布事件
  - 枚举：`StandardTrackStatus`、`ShipmentDirection`、`VoidStatus`、`LogisticsCapability`、`NotificationKind`；`LogisticsError` 追加 CHANNEL_LOGISTICS_*
  - 事件（shop-events `events.channel.logistics`）：`ChannelTrackingEvent`（`TrackingPoint`）、`ChannelCostAdjustedEvent`、`ChannelVoidResultEvent`；不带原始负载与签收人姓名

## 实现（迭代 3 切片 1；M3 起 EasyPost 部分在接入包，下列类名指迁移前，现在对应 `plugins/shop-plugin-logistics-easypost`）
- `infrastructure.EasyPostLogisticsProvider`（LogisticsProvider + `domain.PurchaseLookup`）：/v2/shipments（报价，rateId = shp|rate）、/buy（可带 insurance）、/refund、/v2/trackers（订阅与查询共用）、/v2/scan_forms（失败返回空引用）、面单下载（label-fetch-base-url 改写 host）；错误翻译 402 → LABEL_REJECTED(INSUFFICIENT_BALANCE)、422 地址 → ADDRESS_INVALID、其他 422 → CARRIER_REJECTED、超时 / 5xx → UNAVAILABLE；连接 3 秒、读取 10 秒
- `infrastructure.EasyPostCodec`（JSON ↔ 标准模型，标准服务码、危险品 options、轨迹映射、webhook Event）、`EasyPostSignature`（X-Hmac-Signature v1，NFKD 密钥，常量时间比较）
- `application.ChannelLogisticsService`（ChannelLogisticsApi，按 provider 路由；create_shipment 先登记后购买、重试查已购，logistics_outbound_call）、`application.LogisticsWebhookService`（验签 → logistics_webhook_inbox 密文去重 → 同事务发布事件；mode = test 受 accept-test-events 控制）
- 配置 `shop.channel.easypost.{base-url, api-key, webhook-secret, accept-test-events, label-fetch-base-url}`
- 契约追加（default）：`ChannelLogisticsApi.fetchLabel`（合并打印下载面单，#45）
- 表：logistics_webhook_inbox、logistics_outbound_call、carrier_mapping（迁移 V202612081001）
- 测试：`EasyPostCodecTest`、`EasyPostMockAdapterTest` 已随实现迁入接入包（`EasyPostCodecTest`、`EasyPostShippingProviderMockTest`）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。另依赖 SPI 运行时 `shop-spi-runtime`（不是 Modulith 模块）与契约 `shop-spi-logistics`；不依赖任何接入包。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-logistics）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取

## 验收修复 A（变更 iteration-5 #303）
- （M3 起超时作为连接 `easypost-main` 的参数下发给接入包，取值仍引用下列配置）超时配置化 `shop.channel.easypost.{connect-timeout, read-timeout, address-connect-timeout, address-read-timeout}`（默认 3、10、2、3 秒）

## 验收修复 B（变更 iteration-5 #320–#349）
- `application/LogisticsInboxRetentionJob`（worker，channel-logistics.webhook-inbox-retention）：logistics_webhook_inbox 满 90 天删除；依赖追加 shedlock-spring

## 非功能收尾 N（变更 iteration-5 #450；M3 起改为运行时熔断）
- 熔断改由运行时按契约方法上的 `@SpiOperation` 执行（见上一节「平台 SPI 计划 M3」）：`easypost` 只挡 quote、createShipment，打开抛 CHANNEL_LOGISTICS_UNAVAILABLE（履约记 PROVIDER_ERROR，进重试与待办）；findPurchased（防重复买面单的唯一出路）、downloadLabel、void、轨迹、交接、webhook 不经过。`easypost-address` 单独一组，打开抛 CHANNEL_ADDRESS_VERIFY_UNAVAILABLE，调用方跳过校验；400、404、422 不算故障。原 `ChannelCircuitBreakingLogisticsProvider` 与 `EasyPostAddressVerifier.breaker` 已删除
- 测试搬到 app（只有 app 同时有运行时与包目录）：`com.yuanyuan.channel.logistics.application.LogisticsCircuitBreakerTest`、`AddressVerifierBreakerTest`、`LogisticsTimeoutTest`（用例名与断言不变，构造改为真实运行时 + zip 解压的包 + JDK HttpServer）

## 验证修复（变更 iteration-5 #591；M3 起在接入包里）
- JDK HttpClient 指定 `HTTP_1_1`：dev / 测试指向明文模拟服务，默认 HTTP_2 会发 h2c 升级（模拟服务目前忽略升级头，Next.js 这类服务会断连，见 web-buyer #590）
- 面单下载 `EasyPostLogisticsProvider.downloadLabel` 用独立的 JDK 客户端（HTTP/1.1、连接 3 秒、读取 10 秒、跟随重定向），不带 EasyPost 认证；原 `RestClient.create()` 无超时

## 中国站 C0-5（变更 cn-#24）
- `PostalAddress` 末尾加 `district`、`regionCode`（11 参构造器保留）；`ShippingSpiAdapter.party` 传给契约 `Address`；测试 `ShippingSpiAdapterTest#chinaAddressFieldsReachTheContract`

## 中国站 C3-3a（变更 cn-#33）
- 启用的提供方 `shop.channel.logistics.providers`（缺省 easypost，profile cn 为 kdniao,sf；第一个为缺省，未启用的拒绝，只为启用的建熔断）；适配器 easypost、kdniao 两个 bean
- 预计送达与实际运费（契约 1.4，cn-#126）：`estimatesDeliveryTime` / `estimateDeliveryTime` / `queryShippingCost` 都带 provider；提供方没有声明能力时返回空，不报错。提供方 `sf` 只在 profile `cn` 启用，查时效单独一组熔断 `eta`
- `LogisticsProvider.parseWebhooks` → `WebhookBatch`（适配器经契约 `parseAll`）；`LogisticsWebhookService` 每条通知一行收件箱、各自去重与发布，`WebhookAck` 末尾加 `responseBody`、`responseContentType`（3 参构造器保留），状态取 PUBLISHED > DUPLICATE > IGNORED

## 中国站 C3-3b（变更 cn-#34）
- `ChannelLogisticsApi.siteProvider()`（启用列表第一个）与 `quotes(provider)`（是否声明 RATE，按提供方缓存）；接口缺省实现为 easypost / true，Mockito 桩会返回 null / false，用到时要自己桩
- `StubAddressVerifier` 只对美国地址套 USPS 规则，美国以外原样返回可投递

## 轨迹提示（中国站 C3-3e，变更 cn-#49）
- `ChannelLogisticsApi` / `LogisticsProvider` 加 `subscribeTracking(…, phoneLast4)`、`queryTracking(…, phoneLast4)` 缺省方法；`ShippingSpiAdapter` 转成物流契约 1.2 的 `TrackingHint` 调端口带提示的重载（只要 1.1 的包走端口缺省方法）。只传后四位，不记日志。

## 切换当前物流提供方（变更 cn-#126）
- `siteProvider()` 读运行参数 `logistics.current-provider`，空或没启用时用 `defaultProvider()`（启用列表第一个）；不看健康状态，不自动换另一家
- `purchaseProvider(幂等键)`：同一键在别家已买到或结果未知（CREATED、失败码不是 LABEL_REJECTED / NOT_PURCHASED）时仍走那家；先有未知结果、后来“没发出”或被拒的也不释放
- `providerOptions()`：能选 = `ready()`（接入包 health）且有 LABEL、RETURN_LABEL、VOID、TRACKING；测试 `ProviderSwitchTest`
- 顺丰推送：`LogisticsWebhookApi.PATH_TOKEN_HEADER` 带地址末段的密钥，由接入包核对并回查；密钥不写收件箱、不记日志

## 同城即时配送（变更 cn-#170）
- `api/InstantDeliveryApi`：`ready`、`quote`、`dispatch`、`previewCancel`、`cancel`、`query`，结果用枚举与 record 表达，不抛渠道异常；`dispatch` 的结果未知与明确被拒分开，未知时不能再叫一单。只有 fulfillment 能用（ArchUnit）
- `api/InstantWebhookApi`：`POST /webhooks/instant/{code}/{connectionId}`，接入包验签后复用收件箱表 `logistics_webhook_inbox` 去重，同一事务发布 `ChannelInstantDeliveryEvent`；事件不带骑手姓名电话，消费方要时再 `query`
- 状态可能倒退（骑手取消后重新派单），消费方按查单结果更新
- 提供方与连接来自业务身份能力 `instant`；没有绑定或凭证不齐时 `ready()` 为 false。测试 `InstantDeliveryServiceTest`
