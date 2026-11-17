# channel-payment-legacy — 支付渠道旧实现（待删除）

> 计划 `docs/plans/platform-spi-wave5.md` M5 与「总控决定」；设计变更 `docs/design-changes/platform-spi.md` #846。

## 职责
迁成接入包之前的进程内实现，原样搬自 `channel-payment` 的 `infrastructure`：`StripePaymentProvider`（stripe-java）、`PayPalPaymentProvider`（RestClient）、`StripeJson`、`PayPalJson`、`PayPalWebhookVerifier`、`*Properties`、`ChannelCircuitBreakingPaymentProvider`、`PaymentChannelConfiguration`。包 `com.yuanyuan.channel.payment.infrastructure.legacy` 仍属 Modulith 模块 channel.payment。

## 什么时候用
只在功能开关 `spi.cutover.payment` 为 0（或没有这一行）时由 `PaymentCutoverRouter` 使用；两个 bean 带 `@LegacyImpl`。读旧配置 `shop.channel.stripe.*`、`shop.channel.paypal.*`。熔断指标标签 `stripe-legacy`、`paypal-legacy`（配置键仍是 `shop.channel.breaker.stripe|paypal.*`）。

## 删除计划
staging 运行一周无异常后由清理任务 MC 删除本模块、开关与 `@LegacyImpl`（12/18 冻结前合并），之后验「依赖树里 stripe-java 为 0」。在此之前：
- 不在这里加功能；渠道行为改动要同时改接入包，并让线格式对比测试（app `com.yuanyuan.spi.cutover`）保持通过。
- stripe-java 只经本模块进入平台 classpath（ArchitectureRules）。

## 测试
`StripeJsonTest`、`StripePaymentProviderTest`、`StripeChannelStubTest`、`PayPalJsonTest`、`PayPalPaymentProviderTest`（随类迁移，断言不变）。
