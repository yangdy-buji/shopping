# shop-spi-logistics — 物流能力契约

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“能力提供方的统一外形”“迁移方案”（`LogisticsProvider` 行）；履约页“物流供应商扩展：Logistics SPI”“EasyPost 适配器映射”；非功能与安全基线 §4（地址校验 3 秒、不重试）；计划 `docs/plans/platform-spi-wave5.md` M3；设计变更 `docs/design-changes/platform-spi.md` #870–#879、#890。

## 职责
物流供应商（EasyPost……）与平台之间的契约。只有接口、标准模型、能力枚举与原因码，不含任何实现。包（`plugins/shop-plugin-logistics-*`）以 provided 依赖它，平台（channel-logistics）以 compile 依赖它；运行时按共享白名单 `com.yuanyuan.spi` 从平台加载这些类。地址校验的本地桩不是包，是平台默认实现（channel-logistics 的 `StubAddressVerifier`）。

## 对外
- `ShippingProvider extends CapabilityProvider`（`@SpiContract(capability = "logistics", version = "1.0")`）：`carriers()`；可选端口 `rates()`（`quote`）、`labels()`（`createShipment`、`findPurchased`、`downloadLabel`、`voidShipment`）、`tracking()`（`subscribe`、`query`）、`handover()`（`createHandover`）、`addresses()`（`verify`）；必备 `webhooks()`（`parse`）。方法都以 `CallContext` 为首参。
- 熔断与超时写在方法上（`@SpiOperation`，`ShippingTimeouts`）：只有 `quote`、`createShipment` 经默认熔断（熔断名 = 提供方 code，EasyPost 为 `easypost`），`verify` 经分组 `address`（`easypost-address`）；`findPurchased`（防重复购买的唯一出路）、下载、作废、轨迹、交接、webhook 不经熔断。
- 模型：`ShippingParty`（联系人 + shop-spi-base 的 `Address` + 住宅标志）、`Parcel`、`ShipmentOptions`、`ShipmentDraft`、`RateQuote`（`rateId` 不透明）、`CreateShipmentRequest`、`PurchasedLabel`、`ShipmentOutcome`（`Purchased | Rejected(reason, providerCode)`）、`VoidResult` / `VoidStatus`、`TrackingEvent` / `TrackStatus`、`HandoverResult`、`WebhookRequest` / `ShippingNotification` / `NotificationKind`、`AddressCheck` / `AddressVerification`。枚举与平台 `LogisticsCapability`、`StandardTrackStatus`、`VoidStatus`、`NotificationKind`、`ShipmentDirection` 同值。
- 承运商码：契约里只有平台标准码；平台按 `carrier_mapping` 表把「标准码 → 供应商码」JSON 放进 `CallContext.settings()["carrier-mapping"]`（`ShippingSettings.CARRIER_MAPPING`）。
- 错误：购买被拒（`ShippingReasons`：INSUFFICIENT_BALANCE、ADDRESS_INVALID、CARRIER_REJECTED、NO_RATE）是结果 `ShipmentOutcome.Rejected`；比价与轨迹被拒是 `BUSINESS_REJECTED`（带原因码）；购买的超时、5xx、空响应 `UNKNOWN_OUTCOME`；连不上 `RETRYABLE`；401 / 403 `AUTH_FAILED`；429 `RATE_LIMITED`；地址校验 400 / 404 / 422 `INVALID_REQUEST`（不计入熔断）；webhook 验签失败 `INVALID_REQUEST(WEBHOOK_SIGNATURE_INVALID)`。
- TCK：`com.yuanyuan.spi.tck.logistics.ShippingProviderTck`（shop-spi-tck）。

## 依赖
只依赖 shop-spi-base（Enforcer `spi-contract-pure`）。

## 测试
`ShippingModelTest`（toString 不泄露姓名、电话、邮箱、街道与邮编；集合拷贝；枚举名）。契约行为由 TCK 校验。

## 规则
- 小版本只加不改；改签名升主版本并同步包的 `spiRequires`。
- 模型的 toString 不输出个人信息（`Address` 只打州与国家）。

## 契约 1.1（中国站 C3-3a，变更 cn-#33）
- `@SpiContract` 版本 1.1；`WebhookPort.parseAll(ctx, request)` 缺省返回 `ParsedWebhook.of(parse(...))`，平台调用它；`ParsedWebhook(notifications, ackBody, ackContentType)`：一次请求多条通知（快递鸟一次最多 10 单）与供应商要求的应答正文

## 契约 1.5（面单托寄物名称，变更 cn-#162）
- `@SpiContract` 版本 1.5；`ShipmentOptions` 末尾加 `goodsName`，保留 5、6 个参数的构造器；为空时包用自己的缺省名称（`goods-name`），没有这一栏的包（EasyPost）忽略。

## 契约 1.4（中国站顺丰时效与实际运费，变更 cn-#126）
- `@SpiContract` 版本 1.4；`ShippingProvider` 加两个缺省为空的可选端口：`deliveryTimes()`（`DeliveryTimePort.estimate`，能力 `DELIVERY_TIME`，熔断分组 `eta`、超时 2.5 秒）与 `costs()`（`ShippingCostPort.query`，能力 `SHIPPING_COST`，不经熔断）。只要 1.3 的包（EasyPost、快递鸟）不用改。
- 预计送达只到城市（`DeliveryTimeRequest.Place`），不带地址与个人信息；没有结果返回空，平台回退自己的时效表。实际运费没出清单返回空，平台以后再查。
- TCK 加可选钩子 `receivesWebhooks()`：不收推送的包（顺丰）返回假，改查任何推送都按验签失败拒绝。

## 契约 1.3（变更 cn-#119）
- `@SpiContract` 版本 1.3；`ShipmentOptions` 末尾加 `courierPickup`（下单时通知快递员上门取件），保留 5 个参数的构造器；不支持的包忽略。

## 契约 1.2（中国站 C3-3e，变更 cn-#49）
- `@SpiContract` 版本 1.2；`TrackingPort` 加 `subscribe(ctx, carrier, trackingNo, TrackingHint)` / `query(…, TrackingHint)` 缺省方法（忽略提示、调不带提示的方法），平台调用带提示的重载。
- `TrackingHint(phoneLast4)`：寄件人或收件人手机号后四位（顺丰查轨迹要），不是 4 位数字为空；`ofPhone` 由完整号码取后四位；toString 不输出号码。只要 1.1 的包（EasyPost）不用改。
