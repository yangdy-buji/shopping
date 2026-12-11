# shop-plugin-payment-paypal — PayPal 支付接入包

> 规格：支付页“渠道扩展：Provider SPI”、迭代 5 切片 5E（PayPal 直连）；`docs/runbook/paypal-test-mode.md`；计划 `docs/plans/platform-spi-wave5.md` M5；设计变更 `docs/design-changes/platform-spi.md` #845；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-payment` 的 `PaymentProvider`（包 code `payment-paypal`，提供方 code `paypal`，`critical=true`）：Orders v2、Payments v2、Disputes v1、Transaction Search、webhook 事件补拉与验签。移植自平台旧实现（M5 时的 `channel/channel-payment-legacy`，MC 已删除），请求形态逐项不变；HTTP 用 JDK `HttpClient`（固定 HTTP/1.1，不跟随重定向），JSON 用包私有的 Jackson。

## 代码结构（iteration-5 #878）
`PayPalPaymentProvider`（能力声明与装配）、`PayPalClient`（OAuth、HTTP、错误翻译）、`PayPalPayments`、`PayPalRefunds`、`PayPalDisputes`、`PayPalReconciliation`、`PayPalWallet`、`PayPalWebhooks`、`PayPalJson`（报文转换）、`PayPalWebhookVerifier`（证书验签）。

## 连接
- 凭证：`clientSecret`、`webhookId`。
- 参数：`base-url`（缺省 api-m.paypal.com）、`client-id`、`webhook-verification`（api | cert）、`cert-hosts`、`cert-trust-pem`、`environment`、`brand-name`、`connect-timeout-ms`（3000）、`read-timeout-ms`（15000）。
- OAuth token 存 `CallContext.tokens()`（键 `access-token`，过期前 5 分钟换新，401 清令牌重试一次）。

## 行为要点
- 幂等头 PayPal-Request-Id：建单 requestId、capture txnNo、退款 attemptNo、证据提交记录号、接受索赔 `accept:` + 争议号。
- next 链接只取路径与查询串，按连接的 base-url 请求。
- 验签：api 模式原始请求体逐字节拼进 `webhook_event`；cert 模式 `PayPalWebhookVerifier`（https、主机白名单、JDK 信任链、主题 paypal.com）。
- 日志只记状态码与 issue，不记请求 / 响应体。

## 依赖
provided：shop-spi-payment、bmf、spring-context、slf4j-api。私有：jackson-databind / jackson-core（3.x）、jackson-annotations（2.x）、shop-plugin-kit（接入包公共库，#843）。

## 测试
`PayPalPaymentProviderTckTest`、`PayPalJsonTest`、`PayPalPluginTest`。线格式与旧实现逐项相同曾由 app `PayPalWireParityTest` 核对（M5；MC 删除旧实现时一并删除）；对 paypal-mock 的端到端：app `PayPalFlowIntegrationTest`。
