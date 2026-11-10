# channel-logistics — 物流渠道（EasyPost）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
物流渠道（EasyPost）。详见设计分页：11-履约与物流；专题 01-系统交互。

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
  - `LogisticsProvider`（SPI，只在本模块内部实现与路由）：`code`、`capabilities`、`quote`、`createShipment`、`voidShipment`、`subscribeTracking`、`queryTracking`、`parseWebhook`、`createHandover`
  - `LogisticsWebhookApi`（只被 web-hook 调用）：`receive(provider, headers, body)` 验签 → logistics_webhook_inbox → 同事务发布事件
  - 枚举：`StandardTrackStatus`、`ShipmentDirection`、`VoidStatus`、`LogisticsCapability`、`NotificationKind`；`LogisticsError` 追加 CHANNEL_LOGISTICS_*
  - 事件（shop-events `events.channel.logistics`）：`ChannelTrackingEvent`（`TrackingPoint`）、`ChannelCostAdjustedEvent`、`ChannelVoidResultEvent`；不带原始负载与签收人姓名

## 实现（迭代 3 切片 1）
- `infrastructure.EasyPostLogisticsProvider`（LogisticsProvider + `domain.PurchaseLookup`）：/v2/shipments（报价，rateId = shp|rate）、/buy（可带 insurance）、/refund、/v2/trackers（订阅与查询共用）、/v2/scan_forms（失败返回空引用）、面单下载（label-fetch-base-url 改写 host）；错误翻译 402 → LABEL_REJECTED(INSUFFICIENT_BALANCE)、422 地址 → ADDRESS_INVALID、其他 422 → CARRIER_REJECTED、超时 / 5xx → UNAVAILABLE；连接 3 秒、读取 10 秒
- `infrastructure.EasyPostCodec`（JSON ↔ 标准模型，标准服务码、危险品 options、轨迹映射、webhook Event）、`EasyPostSignature`（X-Hmac-Signature v1，NFKD 密钥，常量时间比较）
- `application.ChannelLogisticsService`（ChannelLogisticsApi，按 provider 路由；create_shipment 先登记后购买、重试查已购，logistics_outbound_call）、`application.LogisticsWebhookService`（验签 → logistics_webhook_inbox 密文去重 → 同事务发布事件；mode = test 受 accept-test-events 控制）
- 配置 `shop.channel.easypost.{base-url, api-key, webhook-secret, accept-test-events, label-fetch-base-url}`
- 契约追加（default）：`ChannelLogisticsApi.fetchLabel`（合并打印下载面单，#45）
- 表：logistics_webhook_inbox、logistics_outbound_call、carrier_mapping（迁移 V202612081001）
- 测试：`EasyPostCodecTest`（映射、验签）、`EasyPostMockAdapterTest`（对 deploy/docker/easypost-mock 构建的容器：比价、购买、可预测失败、作废、轨迹、交接降级、面单下载）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-logistics）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取

## 验收修复 A（变更 iteration-5 #303）
- 超时配置化 `shop.channel.easypost.{connect-timeout, read-timeout, address-connect-timeout, address-read-timeout}`（默认 3、10、2、3 秒）

## 验收修复 B（变更 iteration-5 #320–#349）
- `application/LogisticsInboxRetentionJob`（worker，channel-logistics.webhook-inbox-retention）：logistics_webhook_inbox 满 90 天删除；依赖追加 shedlock-spring

## 非功能收尾 N（变更 iteration-5 #450）
- `infrastructure.ChannelCircuitBreakingLogisticsProvider`（渠道 easypost）：quote、createShipment 经过熔断，打开抛 CHANNEL_LOGISTICS_UNAVAILABLE（履约记 PROVIDER_ERROR，进重试与待办）。findPurchased 不经过（防重复买面单的唯一出路），downloadLabel、void、轨迹、交接、webhook 不经过。包装类仍实现 PurchaseLookup，新增方法时两边都要转发
- `EasyPostAddressVerifier`（渠道 easypost-address）：单独实例，打开抛 CHANNEL_ADDRESS_VERIFY_UNAVAILABLE，调用方跳过校验；400、404、422 不算故障
- 测试 `application/LogisticsCircuitBreakerTest`、`infrastructure/AddressVerifierBreakerTest`

## 验证修复（变更 iteration-5 #591）
- JDK HttpClient 指定 `HTTP_1_1`：dev / 测试指向明文模拟服务，默认 HTTP_2 会发 h2c 升级（模拟服务目前忽略升级头，Next.js 这类服务会断连，见 web-buyer #590）
- 面单下载 `EasyPostLogisticsProvider.downloadLabel` 用独立的 JDK 客户端（HTTP/1.1、连接 3 秒、读取 10 秒、跟随重定向），不带 EasyPost 认证；原 `RestClient.create()` 无超时
