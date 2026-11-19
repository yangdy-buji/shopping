# shop-spi-analytics — 分析服务能力契约

> 规格：引流页「交易漏斗分析」（`docs/design/01-总纲/19-引流与流量分析.md`）；工程与规范“商业能力 SPI 与业务身份规范”“能力提供方的统一外形”；计划 `docs/plans/platform-spi-wave3.md` K2（待定 K2-1：新契约）；设计变更 `docs/design-changes/platform-spi.md` #429–#439。

## 职责
产品分析服务（当前 PostHog）与平台之间的契约：接口、标准模型、能力枚举与上限常量，不含实现。包（`plugins/shop-plugin-analytics-*`）以 provided 依赖它；平台只有 analytics 模块（`ServerEventForwarder`、`TrafficReportService`）以 compile 依赖它并经 `SpiInvoker` 调用（ArchUnit「分析服务只经 analytics 模块调用」）。

## 对外
- `AnalyticsSinkProvider extends CapabilityProvider`（`@SpiContract(capability = "analytics", version = "1.0")`）：`capture(ctx, List<AnalyticsEvent>) → CaptureOutcome`（`@SpiOperation(breaker = true, timeoutMs = 30 秒)`）；可选端口 `funnels()` → `FunnelQueryPort.funnel(ctx, FunnelQuery) → FunnelResult`（不经熔断，60 秒兜底）。
- 模型：`AnalyticsEvent(eventId UUID, name, distinctId, occurredAt, properties)`（属性值只能是字符串、数字、布尔；`toString` 不输出值与访客标识；`$identify` 关联事件带 `$anon_distinct_id`）；`CaptureOutcome`（`Accepted(count)` / `Rejected(eventIds, reason)`）；`FunnelQuery(steps, from, to, timezone)`、`FunnelResult(steps[event, count])`。
- `AnalyticsCapability { BATCH_CAPTURE, IDENTIFY, FUNNEL_QUERY }`（FUNNEL_QUERY ↔ 漏斗端口；IDENTIFY 声明了平台才发关联事件），TCK `com.yuanyuan.spi.tck.analytics.AnalyticsSinkProviderTck`。
- `AnalyticsLimits`：一批最多 500 条、漏斗最多 20 步、运行时超时。
- 错误：429 → RATE_LIMITED；5xx / 网络 / 超时 → RETRYABLE（按事件 id 去重，重发无害）；401 / 403 → AUTH_FAILED；额度 → QUOTA_EXHAUSTED；明确拒收 → `Rejected`（不抛）；超过批量上限 → INVALID_REQUEST（不发请求）。

## 依赖
只依赖 shop-spi-base（Enforcer `spi-contract-pure`）。

## 测试
`AnalyticsModelTest`（契约注解、事件校验、属性只收标量、toString 不泄露、漏斗查询校验）。契约行为由 shop-spi-tck 的 `AnalyticsSinkProviderTck` 校验。

## 规则
- 小版本只加不改；改签名升主版本并同步包的 `spiRequires`。
- 事件名与属性白名单、个人信息守卫、同意判定在平台（analytics 模块 `FunnelEvents`、`EventPropertyGuard`），不进契约。
