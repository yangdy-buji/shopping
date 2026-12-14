# shop-plugin-payment-paypal — PayPal 支付

| 项 | 值 |
|---|---|
| 包 code | `payment-paypal` |
| 提供方 | `paypal` |
| 契约 | `shop-spi-payment` `[1.0,2.0)` |
| 关键包 | **是**（加载失败时应用起不来，所有站点的部署都一样） |

## 作用
美国站 PayPal 收款：Orders v2 建单与扣款、退款、争议（Disputes v1）、Transaction Search 对账、webhook 验签（api 或证书模式）与事件补拉。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站：`vsmall.2c` 的 `payment.providers: [stripe, paypal]`，连接 `paypal-vsmall`。中国站、B2B 站不绑定（中国站 site-init 停用 USD 路由） |
| 支付路由 | 表 `provider_route` 第 2 行（`paypal`，方式 PAYPAL，USD，0.01–10000.00）缺省启用 |
| 凭证 | `clientSecret` ← `PAYPAL_CLIENT_SECRET`；`webhookId` ← `PAYPAL_WEBHOOK_ID`（经 `shop.channel.paypal.*`，`env:` 引用） |
| 参数 | `PAYPAL_CLIENT_ID`（必填）、`PAYPAL_BASE_URL`（缺省 `https://api-m.paypal.com`，沙箱 `https://api-m.sandbox.paypal.com`）、`PAYPAL_WEBHOOK_VERIFICATION`（`api` 缺省 / `cert`）、`PAYPAL_CERT_HOSTS`、`PAYPAL_ENVIRONMENT`（live / sandbox / mock）、`PAYPAL_BRAND_NAME`、`PAYPAL_CONNECTION_ENVIRONMENT`（连接环境，缺省 `SANDBOX`） |
| 功能开关 | 日对账 `payment.reconcile.paypal`（缺省关）；不影响收款 |

## 未启用或不可用时
- client id / secret 为空：收银台不展示 PayPal，调用报渠道不可用，webhook 一律拒绝。
- 包加载失败：关键包，web / worker 启动失败。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 沙箱切换与现有沙箱账号（凭证在 Roo 凭证库，编号见 runbook）：[`docs/runbook/paypal-test-mode.md`](../../docs/runbook/paypal-test-mode.md)
