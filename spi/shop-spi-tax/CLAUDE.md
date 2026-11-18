# shop-spi-tax — 税务能力契约

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“能力提供方的统一外形”“迁移方案”（`TaxProvider` 行）；交易页“计价流水线”TaxProvider；计划 `docs/plans/platform-spi-wave5.md` M4；设计变更 `docs/design-changes/platform-spi.md` #820–#839。

## 职责
税务引擎（Stripe Tax……）与平台之间的契约。只有接口、标准模型、能力枚举与原因码，不含任何实现。包（`plugins/shop-plugin-tax-*`）以 provided 依赖它，平台（channel-tax）以 compile 依赖它；运行时按共享白名单 `com.yuanyuan.spi` 从平台加载这些类。备用税率表不是包，是平台默认实现（channel-tax 的 `FallbackTaxEngineProvider`）。

## 对外
- `TaxEngineProvider extends CapabilityProvider`（`@SpiContract(capability = "tax", version = "1.0")`）：必备 `calculations()`（`calculate(ctx, TaxCalculationRequest) → TaxCalculation`，一次一个分组、一个发货地）；可选 `transactions()`（`createFromCalculation(ctx, calculationId, reference, idempotencyKey)`、`reverse(ctx, TaxReversalRequest)`、`lineItems(ctx, transactionId)`）。
- 熔断与超时写在方法上（`@SpiOperation`，`TaxTimeouts`）：`calculate`、`createFromCalculation`、`reverse` 经熔断（熔断名 = 提供方 code，Stripe 为 `stripe-tax`，与旧渠道名一致），`lineItems` 不经。
- 模型：`TaxCalculationRequest`（收货地、发货地用 shop-spi-base 的 `Address`）、`TaxCalculationLine`（应税金额已扣优惠）、`TaxCalculation`（行税保持引擎返回顺序）、`TaxTransaction` / `TaxTransactionLine`（`providerLineId` 即 Stripe 的 original_line_item）、`TaxReversalRequest` / `TaxReversalLine`（金额为正数）、`TaxReversal`。
- 错误：`SpiException` 分类加 `TaxReasons`：地址无法定位 `BUSINESS_REJECTED(ADDRESS_INVALID)`；响应不一致 `INVALID_REQUEST(inconsistent_response)`（不计入熔断）；计算过期或对象不存在 `INVALID_REQUEST(NOT_FOUND)`；网络错误与 5xx `RETRYABLE`，超时 `UNKNOWN_OUTCOME`，429 `RATE_LIMITED`，401 / 403 `AUTH_FAILED`。
- `TaxCapability { CALCULATE, COMMIT, REVERSE_FULL, REVERSE_PARTIAL }`：CALCULATE 对应计算端口，其余对应交易端口（TCK `com.yuanyuan.spi.tck.tax.TaxEngineProviderTck`）。

## 依赖
只依赖 shop-spi-base（Enforcer `spi-contract-pure`）。

## 测试
`TaxModelTest`（行税顺序与不可变、toString 不泄露街道与邮编、默认值）。契约行为由 shop-spi-tck 的 `TaxEngineProviderTck` 校验，每个税务包继承它。

## 规则
- 小版本只加不改；改签名升主版本并同步包的 `spiRequires`。
- 模型的 toString 不输出地址的街道、城市、邮编（`Address` 只打州与国家）。
