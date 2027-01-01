# plugins — 接入包一览

本目录每个子目录是一个**接入包**（外部服务商的对接实现）。包不进平台 classpath，构建后随后端镜像进 `/app/plugins`，web 与 worker 启动时各加载一次。工程约定、如何新建包见 [CLAUDE.md](CLAUDE.md)，构建、本机调试与凭证注入见 [`docs/runbook/spi-plugins.md`](../docs/runbook/spi-plugins.md)。

## 一个包什么时候真正生效

镜像里有包 ≠ 包会被调用。一个包被调用要同时满足：

1. **包已加载**：镜像（或本机 `SHOP_PLUGINS_DIR`）里有它，启动日志有 `SPI package <code> … active`。`plugins/` 下的包全部随镜像发布，不按站点挑选。
2. **业务身份绑定了它的提供方**：`shop.biz.identities."[<身份>]".capabilities.<能力>.providers` 列出了它（美国站写在 `application.yml` 的 `vsmall.2c` 上，中国站写在 `application-cn.yml` 的 `vsshop.2c` 上，B2B 站在 `2b` / `self.voyageseek.2b` 上）。中国站身份不继承美国站的绑定。
3. **连接配好**：绑定指向的连接（`shop.biz.connections.<连接 id>`）的必填参数与凭证都有值。凭证引用两种写法：
   - `env:<属性或变量>`：读普通环境变量 / Spring 属性；
   - `secret:<路径>`：读环境变量 `SHOP_SECRET_<路径大写，非字母数字换成下划线>`，放在仓库外的 secrets 文件（如 `secret:prod/cj/api-key` → `SHOP_SECRET_PROD_CJ_API_KEY`）。`<环境>` 是 `shop.env` 的值（dev / staging / prod 等）。
4. **业务开关打开**：不少能力另有 `feature_flag` 表里的功能开关（缺省大多关闭），或支付路由表 `provider_route` 的启用行。

不满足时的表现见各包 README 的“未启用或不可用时”。

## 包清单

| 目录 | 包 code / 提供方 | 能力 | 站点 | 关键包 | 主要开关 |
|---|---|---|---|---|---|
| [_template](_template/README.md) | `template` / — | 无（加载探针） | 全部 | 否 | 无 |
| [shop-plugin-kit](shop-plugin-kit/README.md) | —（公共库，不是包） | — | — | — | — |
| [shop-plugin-payment-stripe](shop-plugin-payment-stripe/README.md) | `payment-stripe` / `stripe` | 支付（卡、Apple Pay、Google Pay） | 美国站 | **是** | 支付路由；对账 `payment.reconcile` |
| [shop-plugin-payment-paypal](shop-plugin-payment-paypal/README.md) | `payment-paypal` / `paypal` | 支付（PayPal） | 美国站 | **是** | 支付路由；对账 `payment.reconcile.paypal` |
| [shop-plugin-payment-wechatpay](shop-plugin-payment-wechatpay/README.md) | `payment-wechatpay` / `wechatpay` | 支付（微信支付）、小程序发货信息 | 中国站 | 否 | 支付路由（site-init 启用）；对账 `payment.reconcile.wechatpay` |
| [shop-plugin-payment-alipay](shop-plugin-payment-alipay/README.md) | `payment-alipay` / `alipay` | 支付（支付宝） | 中国站 | 否 | 支付路由（site-init 启用）；对账 `payment.reconcile.alipay` |
| [shop-plugin-tax-stripe](shop-plugin-tax-stripe/README.md) | `tax-stripe` / `stripe-tax` | 税务计算 | 美国站 | 否 | `tax.stripe` |
| [shop-plugin-invoice-nuonuo](shop-plugin-invoice-nuonuo/README.md) | `invoice-nuonuo` / `nuonuo` | 电子发票 | 中国站 | 否 | `shop.invoice.enabled`（profile `cn` 已开） |
| [shop-plugin-logistics-easypost](shop-plugin-logistics-easypost/README.md) | `logistics-easypost` / `easypost` | 物流面单、轨迹、地址校验 | 美国站 | 否 | 地址校验 `ADDRESS_VERIFIER=easypost` |
| [shop-plugin-logistics-kdniao](shop-plugin-logistics-kdniao/README.md) | `logistics-kdniao` / `kdniao` | 物流面单、轨迹 | 中国站 | 否 | 无 |
| [shop-plugin-logistics-sf](shop-plugin-logistics-sf/README.md) | `logistics-sf` / `sf` | 物流预计送达、实际运费（下单与轨迹待补） | 中国站 | 否 | 当前物流提供方是 `sf` 时 |
| [shop-plugin-instant-kdniao](shop-plugin-instant-kdniao/README.md) | `instant-kdniao` / `kdniao-instant` | 同城即时配送（叫骑手） | 中国站 | 否 | 没配凭证时不可用 |
| [shop-plugin-messaging-smtp](shop-plugin-messaging-smtp/README.md) | `messaging-smtp` / `smtp` | 邮件 | 全部（含 B2B） | 否 | 无（邮件路由缺省就是它） |
| [shop-plugin-messaging-aliyun-sms](shop-plugin-messaging-aliyun-sms/README.md) | `messaging-aliyun-sms` / `aliyun-sms` | 短信 | 中国站 | 否 | 短信路由 `SMS_PROVIDER`（profile `cn` 缺省 `aliyun-sms`） |
| [shop-plugin-support-stub](shop-plugin-support-stub/README.md) | `support-stub` / `stub` | 外部客服工具（通用桩） | 美国站 | 否 | 无 |
| [shop-plugin-ai-claude](shop-plugin-ai-claude/README.md) | `ai-claude` / `claude` | AI 模型 | 美国站、B2B | 否 | `agent.ai`、`chat.ai` 等；`AI_PROVIDER_2C` / `AI_PROVIDER_2B` |
| [shop-plugin-analytics-posthog](shop-plugin-analytics-posthog/README.md) | `analytics-posthog` / `posthog` | 漏斗分析 | 美国站 | 否 | `analytics.posthog` |
| [shop-plugin-trend-youtube](shop-plugin-trend-youtube/README.md) | `trend-youtube` / `youtube` | 选品热度来源 | 美国站 | 否 | `selection.enabled` + 后台启用来源 |
| [shop-plugin-publish-ayrshare](shop-plugin-publish-ayrshare/README.md) | `publish-ayrshare` / `ayrshare` | 社媒发布（主用） | 美国站 | 否 | `growth.enabled`、`growth.publish`、`growth.publish.<平台>` |
| [shop-plugin-publish-zernio](shop-plugin-publish-zernio/README.md) | `publish-zernio` / `zernio` | 社媒发布（备用） | 美国站 | 否 | 同上 |
| [shop-plugin-supply-cj](shop-plugin-supply-cj/README.md) | `supply-cj` / `cj` | 货源（CJdropshipping） | 美国站自营直发 | 否 | `supply.enabled` 等 + 后台登记供应商 |
| [shop-plugin-supply-manual](shop-plugin-supply-manual/README.md) | `supply-manual` / `manual` | 货源（人工供应商） | 美国站自营直发 | 否 | `supply.enabled`、`supply.manual` 等 + 后台登记供应商 |

“关键包”（`plugin.critical=true`）加载失败时应用起不来；其余包加载失败时应用照常启动，相关调用按渠道不可用处理。

场景包（大件、礼品、锂电池）不在本目录，见 [`scenes/README.md`](../scenes/README.md)。

## 核对

```bash
docker logs shop-web-1 2>&1 | grep 'SPI package'                       # 每个包一行 active，失败为 WARN … failed to load
docker exec shop-web-1 sh -c 'env | cut -d= -f1 | grep ^SHOP_SECRET_'  # secret: 凭证的变量名是否到位（不打印值）
```

管理后台「平台 → 扩展与接入」（`/platform/extensions`，权限 `spi:read`）可看包状态与启停、业务身份树与合并后的配置。各包的 health 只看配置是否齐全，不访问外部服务。
