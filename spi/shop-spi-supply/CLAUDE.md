# shop-spi-supply — 货源能力契约

> 规格：供应链页「供应商 SPI 设计」「通用性验证」（`docs/design/01-总纲/17-供应链（货源与供应商对接）.md`）；工程与规范「商业能力 SPI 与业务身份规范」「契约模块」「版本与兼容」；计划 `docs/plans/platform-spi-wave3.md` S2；设计变更 `docs/design-changes/platform-spi.md` #306–#315。

## 职责
货源提供方（CJ、1688、美国分销商、人工供应商……）与平台之间的契约：接口、标准模型（record）、能力枚举、原因码，外加纯 JDK 的声明自洽校验 `SupplyProfileValidator`。不含任何实现。包（`plugins/shop-plugin-supply-*`）以 provided 依赖它；平台（S3 的 `modules/supply`）以 compile 依赖它，运行时按共享白名单 `com.yuanyuan.spi` 从平台加载这些类。

## 对外
- 入口 `SupplierProvider extends CapabilityProvider`（`@SpiContract(capability = "supply", version = "1.1")`（1.1 加 `WALLET_STATEMENT` 与 `PaymentPort.statement`，platform-spi #904、#914））：必备 `profile()`（静态声明，不带 `CallContext`）、`orders()`；可选端口 `catalog()`、`inventory()`、`quotes()`、`payment()`、`tracking()`、`claims()`、`webhooks()`（缺省 `Optional.empty()`）。端口方法都以 `CallContext` 为首参；`WebhookPort.ackBody()` 是静态内容，不带上下文。
- 端口：`OrderPort`（submit / get / getBatch / findByExternalRef，默认 UNSUPPORTED 的 cancel / updateAddress）、`CatalogPort`（categories / search / getProduct）、`InventoryPort.queryStock`、`QuotePort.quoteShipping`、`PaymentPort`（pay，默认 UNSUPPORTED 的 balance）、`TrackingPort.track`、`ClaimPort`（claimOptions / createClaim / getClaim / cancelClaim / reply）、`WebhookPort`（verify / parse / register / ackBody）。
- 下单协议：`submit(ctx, req, state)` 返回密封的 `SubmitOutcome`（InProgress / AwaitingPayment / Accepted / NeedsAction / Rejected），每种都带 `AdapterState`（JSON 对象、UTF-8 ≤ 4 KB，平台原样落库带回）。`purchaseOrderNo` 是幂等键。
- 事件：密封的 `SupplierEvent`（11 种嵌套 record，`dedupKey()`、`occurredAt()`）；平台同名领域事件用 `SupplierEvent.StockChanged` 限定名区分。
- 枚举：`SupplierCapability`（16）、`FulfillmentMode`、`PaymentMode`、`EventTopic`、`SupplierOrderStatus`、`RejectReasonCode`、`CancelReason`、`ClaimType`、`ClaimStatus`、`TrackingStatus`。
- 原因码 `SupplyReasons`（INVALID_REQUEST 的：WEBHOOK_SIGNATURE_INVALID、ADAPTER_STATE_TOO_LARGE / INVALID、MODEL_INVALID、PROFILE_INCONSISTENT、NOT_FOUND）；业务拒绝用 `RejectReasonCode` 名称。
- 超时与熔断写在方法上（`@SpiOperation`，`SupplyTimeouts`）：经默认熔断的只有 `submit`、`pay`；目录 / 库存 / 运费经 `sync` 分组熔断，`createClaim` 经 `claims` 分组；查询、对账、取消、改址、webhook 不经熔断（结果未知后必须能对账）。

## 能力与端口、方法
| 能力 | 对应 |
|---|---|
| CATALOG_SEARCH / STOCK_QUERY / FREIGHT_QUOTE | 目录 / 库存 / 运费端口（双向：声明必须提供，提供必须声明） |
| CLAIM_REFUND / CLAIM_RESHIP / CLAIM_RETURN | 索赔端口（双向，至少一项） |
| WALLET_BALANCE | 付款端口必须提供，且 `balance` 可用；付款端口本身还要求付款方式含 PREPAID_WALLET 或 PAY_PER_ORDER |
| WALLET_STATEMENT（1.1） | 付款端口必须提供，且 `statement` 可用（TCK 分页取完、extTxnId 稳定）；没声明时 `statement` 抛 UNSUPPORTED，平台不拉流水、不对账 |
| ORDER_LOOKUP_BY_EXTERNAL_REF | `findByExternalRef`；没有时可抛 UNSUPPORTED，平台对结果未知的提交转人工 |
| ORDER_BATCH_QUERY | `getBatch` 原生；没有时可逐单实现或抛 UNSUPPORTED（平台逐单 get） |
| ORDER_CANCEL_BEFORE_PAYMENT / AFTER_PAYMENT | `cancel` |
| ADDRESS_UPDATE_AFTER_SUBMIT | `updateAddress` |
| ORDER_MAY_SPLIT、PARTIAL_SHIPMENT、BRING_YOUR_OWN_LABEL、SANDBOX | 行为声明，不对应端口 |
| （推送主题 `pushTopics` 非空） | webhook 端口（双向），`webhookAckDeadline` 为正 |

`descriptor().capabilities()` 必须等于 `profile().capabilityNames()`。

## 依赖
只依赖 shop-spi-base（Enforcer `spi-contract-pure`；违规证明 shop-spi-tck 的 `ContractDependencyRulesTest`）。

## 测试
`AdapterStateTest`（4 KB 按 UTF-8 计、只收 JSON 对象）、`SupplyProfileValidatorTest`、`SupplyModelTest`（toString 不泄露收件人、模型校验抛请求非法）。契约行为由 shop-spi-tck 的 `com.yuanyuan.spi.tck.supply.SupplierProviderTck` 校验；参照实现是测试包 `spi/test-plugins/plugin-supply-memory`。

## 规则
- 小版本只加不删：新方法带默认实现（缺省抛 UNSUPPORTED），新能力加枚举值，新字段加在 record 末尾并保留旧构造器；改签名升主版本并同步各包的 `spiRequires`。
- 模型构造校验失败抛 `SpiException`（INVALID_REQUEST，`MODEL_INVALID`），不要抛 IllegalArgumentException：运行时把包的其他运行时异常当成结果未知（platform-spi #205）。
- 含收件信息的模型（`ShipTo`、`RawWebhook`、`VerifiedMessage`）toString 只输出非个人字段；`AdapterState` 里不要放收件信息与凭证。
- 金额用 `Money`（一期只支持 USD）：人民币等成本要等 common-core 支持多币种，或由包换汇后给出（S5 注意）。
