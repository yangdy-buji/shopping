# shop-plugin-payment-stripe — Stripe 支付

| 项 | 值 |
|---|---|
| 包 code | `payment-stripe` |
| 提供方 | `stripe` |
| 契约 | `shop-spi-payment` `[1.0,2.0)` |
| 关键包 | **是**（加载失败时应用起不来，所有站点的部署都一样） |

## 作用
美国站的银行卡、Apple Pay、Google Pay 收款：建单、确认、退款、争议证据、webhook 验签、事件补拉、日对账。用 stripe-java SDK（包的私有依赖）。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站：`application.yml` 中 `vsmall.2c` 的 `payment.providers: [stripe, paypal]`，连接 `stripe-vsmall`。中国站（profile `cn`）的 `vsshop.2c` 不绑定它，site-init 还会停用 USD 支付路由。B2B 站不绑定 |
| 支付路由 | 表 `provider_route` 第 1 行（`stripe`，CARD / APPLE_PAY / GOOGLE_PAY，USD）缺省启用；收银台只展示路由命中且密钥已配置的渠道 |
| 凭证 | `apiKey` ← 环境变量 `STRIPE_API_KEY`；`webhookSecret` ← `STRIPE_WEBHOOK_SECRET`（经 `shop.channel.stripe.*`，引用写法 `env:`） |
| 参数 | `STRIPE_BASE_URL`（缺省 `https://api.stripe.com`；dev / staging 曾指 stripe-mock）、`STRIPE_RETURN_URL`（可空）、`STRIPE_ENVIRONMENT`（连接环境，缺省 `SANDBOX`） |
| 功能开关 | 日对账任务 `payment.reconcile`（缺省关）；不影响收款 |

## 未启用或不可用时
- 密钥为空：应用照常启动，调用报渠道不可用，webhook 一律拒绝，收银台不展示卡支付。
- 包加载失败：因为是关键包，web / worker 启动失败、就绪检查不过。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 切换测试 key：[`docs/runbook/stripe-test-mode.md`](../../docs/runbook/stripe-test-mode.md)
