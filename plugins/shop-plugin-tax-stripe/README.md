# shop-plugin-tax-stripe — Stripe Tax 税务计算

| 项 | 值 |
|---|---|
| 包 code | `tax-stripe` |
| 提供方 | `stripe-tax`（也是熔断器名） |
| 契约 | `shop-spi-tax` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
美国站计价时调用 Stripe Tax 计算销售税，下单后提交税务交易，退款时冲回（`/v1/tax/calculations`、`create_from_calculation`、`create_reversal`）。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站：`vsmall.2c` 的 `tax.providers: [stripe-tax]`，连接 `stripe-tax-main`。中国站用平台内置的价内含税（`cn-inclusive`），不绑定本包；B2B 站不绑定 |
| 功能开关 | **`tax.stripe`**（缺省关）：关闭时不调用 Stripe Tax，按备用税率估算并打标 |
| 凭证 | `apiKey` ← `STRIPE_TAX_API_KEY`，没设时回落 `STRIPE_API_KEY`（`env:` 引用 `shop.channel.tax.stripe.api-key`） |
| 参数 | `STRIPE_TAX_BASE_URL`（缺省同 `STRIPE_BASE_URL`，再缺省 `https://api.stripe.com`）、`STRIPE_TAX_ENVIRONMENT`（缺省 `SANDBOX`）；超时 1.5 秒、重试 1 次写在 `application.yml` |

## 未启用或不可用时
开关关闭、密钥没配、包加载失败、熔断打开或 Stripe 不可用时，平台按备用税率估算（平台默认实现），下单不受阻；计价失败后冷却期内直接降级（运行参数 `tax.stripe.failure-cooldown`）。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
