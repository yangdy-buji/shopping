# shop-plugin-payment-stripe — Stripe 支付接入包

> 规格：支付页“Stripe 对接映射”；SPI 规范页“业务包”；计划 `docs/plans/platform-spi-wave5.md` M5；设计变更 `docs/design-changes/platform-spi.md` #844；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-payment` 的 `PaymentProvider`（包 code `payment-stripe`，提供方 code `stripe`，`critical=true`）。移植自平台旧实现（M5 时的 `channel/channel-payment-legacy`，MC 已删除），请求形态逐项不变：请求用 stripe-java 34.0.0，响应读原始 JSON（`StripeJson`）。

## 连接
- 凭证：`apiKey`、`webhookSecret`（平台按连接注入，包不读环境变量）。
- 参数：`base-url`（缺省 api.stripe.com）、`connect-timeout-ms`（2000）、`read-timeout-ms`（10000）、`max-network-retries`（1）、`webhook-tolerance-seconds`（300）、`return-url`。
- SDK 客户端按「连接 id + 密钥摘要 + 参数」缓存。

## 行为要点
- 幂等键：建单 txnNo、确认 txnNo + 令牌 SHA-256 前 16 位（已保存的卡 `txnNo:saved`）、退款 attemptNo、证据提交记录号、Customer `cus:` + payerRef。
- 商家转账（`StripeSellerPayouts`，iteration-5 #1068）：Accounts v2 收款方，手续费与亏损由平台承担；转账幂等键 `单号:次数`，`resend` 时先按 transfer_group（撤回按 metadata `reversal_no`）查。目前只对本地桩测过（`StripeSellerPayoutsTest`），没连过 Stripe 测试环境。
- 错误翻译见 `StripePaymentProvider.translate`；2xx 空响应与超时为 UNKNOWN_OUTCOME；补拉超过 50 页截断并置 `EventPage.truncated`；对账超过 100 页抛 RETRYABLE。
- 不打指标、不建线程；日志只记 code 与 request id。

## 依赖
provided：shop-spi-payment、bmf、spring-context、slf4j-api。私有（`privateArtifacts`，进 `lib/`）：stripe-java、gson、error_prone_annotations、jackson-databind / jackson-core（3.x）、jackson-annotations（2.x）、shop-plugin-kit（接入包公共库，#843）——改依赖后以 `dependency:tree` 核对，漏列只有 app 的 `com.yuanyuan.spi.payment` 测试（从 zip 加载）查得出。

## 测试
`StripePaymentProviderTckTest`（支付 TCK）、`StripeJsonTest`（样本与断言同平台）、`StripePluginStubTest`。线格式与旧实现逐项相同曾由 app `StripePaymentWireParityTest` 核对（M5；MC 删除旧实现时一并删除）；从 zip 加载的端到端：app `PaymentFlowIntegrationTest`、`com.yuanyuan.spi.payment.*`。
