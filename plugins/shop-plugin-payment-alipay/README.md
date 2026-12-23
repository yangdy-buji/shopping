# shop-plugin-payment-alipay — 支付宝

| 项 | 值 |
|---|---|
| 包 code | `payment-alipay` |
| 提供方 | `alipay` |
| 契约 | `shop-spi-payment` `[1.1,2.0)` |
| 关键包 | 否 |

## 作用
中国站支付宝开放平台经典网关（公钥模式 RSA2）：电脑网站支付（`page.pay`）与手机网站支付（`wap.pay`，请求头 `X-Client-Type: h5`）的跳转地址、查单关单、退款、异步通知（回 `success`）、交易账单对账。只收人民币；小程序 / App 发起不支持。

## 启用条件
| 条件 | 说明 |
|---|---|
| Profile | `cn`。美国站与 B2B 站不绑定 |
| 站点 / 身份 | `vsshop.2c` 的 `payment.providers: [wechatpay, alipay]`，连接 `alipay-main`；`shop.channel.payment.providers` 含 `alipay` |
| 支付路由 | 表 `provider_route` 第 102 行（ALIPAY，CNY）迁移里缺省**停用**，中国站 site-init 时启用 |
| 凭证（secrets 文件） | `appPrivateKey` → `SHOP_SECRET_<环境>_ALIPAY_APP_PRIVATE_KEY`；`alipayPublicKey` → `SHOP_SECRET_<环境>_ALIPAY_PUBLIC_KEY`（可用 `ALIPAY_*_REF` 改引用） |
| 必填参数 | `ALIPAY_APP_ID`；`ALIPAY_NOTIFY_URL`（缺省 `https://hooks.vsshop.cn/webhooks/payment/alipay/alipay-main`，须外网可达 https） |
| 可选参数 | `ALIPAY_SELLER_ID`（2088 开头，填了就核对通知）、`ALIPAY_RETURN_URL`（`{parent}` 换父单号）、`ALIPAY_GATEWAY_URL`（缺省正式网关，沙箱 `https://openapi-sandbox.dl.alipaydev.com/gateway.do`）、`ALIPAY_SUBJECT`、`ALIPAY_TIME_EXPIRE_MINUTES`（30）、`ALIPAY_ENVIRONMENT`（缺省 `SANDBOX`） |
| 功能开关 | 日对账 `payment.reconcile.alipay`（缺省关）；不影响收款 |

## 未启用或不可用时
- AppID、通知地址或两项密钥不齐：health 为 DOWN，收银台按渠道不可用处理。
- 包加载失败：应用照常启动，支付宝不可用。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 运维：[`docs/runbook/cn-alipay.md`](../../docs/runbook/cn-alipay.md)
