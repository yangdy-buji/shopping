# shop-plugin-payment-wechatpay — 微信支付

| 项 | 值 |
|---|---|
| 包 code | `payment-wechatpay` |
| 提供方 | `wechatpay`（直连商户）、`wechatpay-ecommerce`（平台收付通，多商家，iteration-5 #1070） |
| 契约 | `shop-spi-payment` `[1.5,2.0)` |
| 关键包 | 否 |

## 作用
中国站微信支付 APIv3 直连商户：JSAPI（小程序 / 公众号，有 openid 时）、H5（手机浏览器，须商户号开通）与 Native 扫码下单、查单关单、退款、回调验签解密、交易账单对账；另负责**小程序发货信息录入**（`upload_shipping_info`；合单付的款用 `upload_combined_shipping_info`，iteration-5 #1072）。只收人民币。

## 启用条件
| 条件 | 说明 |
|---|---|
| Profile | `cn`（`application-cn.yml`）。美国站与 B2B 站不绑定 |
| 站点 / 身份 | `vsshop.2c` 的 `payment.providers: [wechatpay, alipay, wechatpay-ecommerce]`，连接 `wechatpay-main`；`shop.channel.payment.providers` 含 `wechatpay` |
| 平台收付通（多商家） | 同一列表里的 `wechatpay-ecommerce`，连接 `wechatpay-ecommerce-main`；参数与密钥为 `WECHATPAY_ECOMMERCE_*`（`MCHID`、`MERCHANT_NAME`、`MERCHANT_SERIAL_NO`、`PUBLIC_KEY_ID`、`NOTIFY_URL`、`H5_ENABLED`）与 `SHOP_SECRET_<环境>_WECHATPAY_ECOMMERCE_MERCHANT_PRIVATE_KEY` / `_API_V3_KEY` / `_PUBLIC_KEY`；路由第 103 行；日对账开关 `payment.reconcile.wechatpay-ecommerce` |
| 支付路由 | 表 `provider_route` 第 101 行（WECHAT_PAY，CNY）迁移里缺省**停用**，中国站首次部署跑 site-init（`scripts/cn/init-site.sh`）时启用 |
| 凭证（secrets 文件） | `merchantPrivateKey` → `SHOP_SECRET_<环境>_WECHATPAY_MERCHANT_PRIVATE_KEY`；`apiV3Key` → `SHOP_SECRET_<环境>_WECHATPAY_API_V3_KEY`；`wechatpayPublicKey` → `SHOP_SECRET_<环境>_WECHATPAY_PUBLIC_KEY`。可用 `WECHATPAY_*_REF` 改引用 |
| 凭证（发货信息） | 两个连接都要：`miniProgramAppSecret` 缺省读环境变量 `WECHAT_MP_APP_SECRET`（与小程序登录同一个，可用 `WECHATPAY_MP_APP_SECRET_REF` 改） |
| 必填参数 | `WECHATPAY_MCHID`、`WECHATPAY_MERCHANT_SERIAL_NO`、`WECHATPAY_APP_ID`（缺省取小程序 AppID）、`WECHATPAY_NOTIFY_URL`（缺省 `https://hooks.vsshop.cn/webhooks/payment/wechatpay/wechatpay-main`，须 https、无查询串） |
| 可选参数 | `WECHATPAY_PUBLIC_KEY_ID`（填了就核对 Wechatpay-Serial）、`WECHATPAY_H5_ENABLED`（缺省 false；商户号开通 H5 支付后设 true，手机浏览器才列微信支付）、`WECHATPAY_RETURN_URL`（H5 付款后回到的页面，缺省 `https://www.vsshop.cn/checkout/result?parent={parent}`）、`WECHATPAY_BASE_URL`、`WECHATPAY_EXPRESS_CODES`（平台快递编码 → 微信 delivery_id，承运商字典里的中国九家已内置，新增快递公司才填）、`WECHATPAY_MP_BASE_URL`、`WECHATPAY_ENVIRONMENT`（缺省 `SANDBOX`） |
| 功能开关 | 日对账 `payment.reconcile.wechatpay`（缺省关）；不影响收款 |

## 未启用或不可用时
- 参数或密钥不齐：health 为 DOWN，收银台按渠道不可用处理。
- 包加载失败：应用照常启动，微信支付不可用。
- 快递编码映射不到：该包裹不上传发货信息，后台「小程序发货信息上传失败」列表可见（EXPRESS_CODE_MISSING）。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 运维：[`docs/runbook/cn-wechatpay.md`](../../docs/runbook/cn-wechatpay.md)；中国站 staging 用模拟服务见 [`docs/runbook/cn-staging-m6.md`](../../docs/runbook/cn-staging-m6.md)
