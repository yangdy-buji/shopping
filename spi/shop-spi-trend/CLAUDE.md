# shop-spi-trend — 热度来源能力契约

> 规格：选品页「热度来源 SPI」（`docs/design/01-总纲/18-智能选品.md`）；SPI 规范页「能力提供方的统一外形」；计划 `docs/plans/platform-spi-wave4.md` X1；设计变更 `docs/design-changes/platform-spi.md` #600、#601。

## 职责
热度来源提供方（YouTube、网页搜索、站内、人工导入，以后 Google Trends、Pinterest、TikTok 数据服务商）与平台之间的契约：接口、标准模型、能力枚举、声明自洽校验，不含实现。接入包（`plugins/shop-plugin-trend-*`）以 provided 依赖；平台只有 selection 模块以 compile 依赖（ArchUnit「热度来源只经 selection 模块调用」）。

## 对外
- `TrendSourceProvider extends CapabilityProvider`（`@SpiContract(capability = "trend", version = "1.0")`）：`profile()`；可选端口 `discover()`（`DiscoverPort.discover(ctx, DiscoverQuery, cursor) → Page<TrendSignal>`）、`verify()`（`VerifyPort.verify(ctx, VerifyQuery) → List<TrendSignal>`）、`series()`（`SeriesPort.series(ctx, keyword, region, Window) → TimeSeries`）、`inbound()`（`InboundPort.parse(ctx, InboundPayload) → List<TrendSignal>`，只解析不访问外部）。拉取端口经熔断，超时 `TrendTimeouts`。
- `TrendSourceProfile(capabilities, signalKinds, metricTypes, regions, compliance, suggestedCadence, quota, dataRetention, attributionRequired)`；`QuotaModel(unitsPerCall, dailyUnits, maxKeywordsPerVerify, maxDiscoverPages)`。
- `TrendSignal`（`dedupKey` 同一来源内稳定、≤ 128；原始值有限数；toString 不含摘录）、`ProductHint`、`Evidence`（https、摘录 ≤ 300）、`DiscoverQuery`、`VerifyQuery`、`InboundPayload`（`text/csv` 等）、`TimeSeries`、`Window`、`Page`。
- 枚举 `SourceCapability`（DISCOVER / VERIFY / TIME_SERIES / INBOUND ↔ 端口，PRODUCT_HINTS 不对应端口）、`SignalKind`、`MetricType`、`ComplianceClass`（`schedulable()`）。
- `TrendProfileValidator`（描述能力 = 声明能力、能力 ↔ 端口双向、OPERATOR_IMPORT 只能 INBOUND、各集合非空）、`TrendReasons`（PROFILE_INCONSISTENT、TOO_MANY_KEYWORDS、INBOUND_INVALID）、`TextGuards`（邮箱 / 电话形态）。

## 约定
外部调用前 `ctx.budget().acquire(操作, 单位)`；错误用 `SpiException.Kind`（429 RATE_LIMITED、5xx / 连接 RETRYABLE、401 / 403 AUTH_FAILED、配额 QUOTA_EXHAUSTED、其余 4xx INVALID_REQUEST）；信号与异常不含个人信息与凭证。

## 依赖与测试
只依赖 shop-spi-base（Enforcer `spi-contract-pure`）。`TrendContractTest`；行为由 shop-spi-tck 的 `trend.TrendSourceBehaviorTck` / `TrendSourceProviderTck` 校验。

## 规则
小版本只加不改；改签名升主版本并同步包的 `spiRequires`。
