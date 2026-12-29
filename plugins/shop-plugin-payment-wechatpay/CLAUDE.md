# shop-plugin-payment-wechatpay — 微信支付接入包

> 规格：中国站设计 §5.6（`docs/design/01-总纲/23-中国站（vsshop.cn）.md`）；变更 `docs/design-changes/cn-site.md` cn-#30；计划 `docs/plans/cn-site.md` C3-1b；运维 `docs/runbook/cn-wechatpay.md`；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-payment` 1.5 的 `PaymentProvider`（包 code `payment-wechatpay`，提供方 code `wechatpay`，`critical=false`）：微信支付 APIv3 直连商户。HTTP 用 JDK `HttpClient`（HTTP/1.1，不跟随重定向），签名、验签、AES-GCM 解密用 JCA（`WechatPayCrypto`），JSON 用包私有的 Jackson，不依赖微信 SDK。能力 WECHAT_PAY、REFUND、PARTIAL_REFUND、SETTLEMENT_REPORT。

## 代码结构（iteration-5 #879）
`WechatPayPaymentProvider`（能力声明与装配）、`WechatPayClient`（参数、请求签名、应答验签、错误分类）、`WechatPayMapping`（单号、金额、状态与报文转换）、`WechatPayPayments`、`WechatPayRefunds`、`WechatPayWebhooks`、`WechatPayReconciliation`、`WechatShippingInfo`、`WechatPayBill`、`WechatPayCrypto`。

## 连接
- 凭证：`merchantPrivateKey`（商户 API 私钥，PKCS#8 PEM）、`apiV3Key`（32 字节）、`wechatpayPublicKey`（微信支付公钥 PEM）。
- 参数：`mchid`、`appid`、`merchant-serial-no`、`notify-url`（必填，https、无查询串）、`wechatpay-public-key-id`（PUB_KEY_ID_…，填了就核对 Wechatpay-Serial）、`base-url`（缺省 https://api.mch.weixin.qq.com）、`description`、`verify-responses`（缺省 true，只有 TCK 关）、`webhook-tolerance-seconds`（300）、`bill-ready-hour`（10）、`h5-enabled`（缺省 false）、`return-url`（H5 付款后回到的页面，`{parent}` 换父单号）、`connect-timeout-ms`（3000）、`read-timeout-ms`（10000）。
- 以上齐全 health 才 UP（不访问微信）。

## 行为要点
- 单号：渠道支付号 = out_trade_no = 平台 txnNo；扣款号 = transaction_id；渠道退款号 = out_refund_no = attemptNo。幂等键在请求体里（没有幂等头）。单号先按 `[A-Za-z0-9_-|*@]` 校验再拼进路径。
- 建单：有 `payerOpenId` 走 JSAPI（`WECHAT_JSAPI` 参数包：appId、timeStamp、nonceStr、package、signType RSA、paySign）；发起端 `h5` 走 H5 支付（见下节）；否则 Native（`QR_CODE` = code_url）；只收 CNY，金额按分。
- 没有服务端确认：`inspect` / `confirm` 抛 UNSUPPORTED，结果以回调与查单为准。取消先查单：已支付抛 STATE（平台按成功推进），已关闭直接返回，否则关单。
- 退款先查单取 amount.total；400 INVALID_REQUEST → BUSINESS_REJECTED（ALREADY_REFUNDED，平台转人工）；403 NOT_ENOUGH → RETRYABLE。
- 回调：验签（微信支付公钥、序列号、时间差）→ 解密 resource → 核对 mchid；TRANSACTION.SUCCESS → PAYMENT_SUCCEEDED，REFUND.SUCCESS → REFUND_SUCCEEDED，REFUND.ABNORMAL / REFUND.CLOSED → REFUND_FAILED（失败码 = refund_status）。
- 对账：UTC 日取北京日当天与次日两份 ALL 账单（`WechatPayBill` 解析，反引号前缀、元、北京时间），SHA1 校验，按交易时间过滤；出账前「不存在 / 生成中」抛 RETRYABLE。
- 日志只记状态码与错误码，不记请求 / 应答体（含 openid）。

## 手机浏览器 H5 支付（契约 1.3，cn-#87）
- 发起端 `h5` 且没有 openid：`/v3/pay/transactions/h5`，`scene_info` 带 `payerClientIp`（缺了抛 STATE，不发请求）与 `h5_info.type = Wap`；`REDIRECT_URL` = `h5_url` 原样 + `redirect_url`（微信只允许追加这一个参数）。地址 5 分钟有效，平台不留存、不复用
- `h5-enabled` 没开时拒绝（UNSUPPORTED），不退回扫码（手机扫不了自己的屏幕）；开了则 `clientConfig` 带 `h5Enabled=true`，平台据此决定手机浏览器列不列微信支付

## 依赖
provided：shop-spi-payment、bmf、spring-context、slf4j-api。私有：jackson-databind / jackson-core（3.x）、jackson-annotations（2.x）、shop-plugin-kit（接入包公共库，#843）。

## 测试
`WechatPayPaymentProviderTckTest`（支付 TCK，`idempotencyKey` 读请求体、`hasConfirmStep()=false`）；`WechatPayFlowTest`（进程内签名桩 `StubWechatPay`：请求签名、应答验签与伪造、JSAPI paySign、Native、只收人民币、路径注入、先查后关、退款带原总额、余额不足可重试、回调解密与拒收、跨北京日账单、出账时间、哈希不符）。密钥一律测试时生成（`TestKeys`），不入库 PEM。app `CnSiteIntegrationTest#wechatPayCallbacksAreVerifiedDecryptedAndInboxedOnce` 从正式产物 zip 加载本包走回调全链路。

## 小程序发货信息录入（契约 1.2，C3-3d，cn-#36）
- `WechatShippingInfo`：`/wxa/sec/order/upload_shipping_info`（商户号 + 商户订单号），stable_token **普通模式**（force_refresh=false，令牌缓存键 mp-stable-token，提前 5 分钟过期，失效只清缓存）；凭证 `miniProgramAppSecret`，参数 `mp-base-url`、`express-codes`（平台编码=微信编码，内置承运商字典里的中国九家，映射不到不发送 → EXPRESS_CODE_MISSING）
- errcode：10060002 / 10060023 → ALREADY_UPLOADED；-1、40001 / 42001 / 40014、网络 → RETRY；其余 → REJECTED。日志只记 errcode
- 单测 `WechatShippingInfoTest`

## 平台收付通（提供方 `wechatpay-ecommerce`，契约 1.5，iteration-5 #1070）
- 类：`WechatEcommerceProvider`（装配）、`WechatEcommercePayments`（合单下单 / 查单 / 关单）、`WechatEcommerceSplits`（冻结余额、补差、分账、完结、回退）、`WechatEcommerceRefunds`、`WechatEcommerceApplyments`（图片上传与进件）、`WechatEcommerceMapping`。客户端、签名、回调验签、账单下载与直连商户共用，连接与凭证分开；`mchid` 是平台商户号，另有可选参数 `merchant-name`（平台商户全称，填了就在进程内第一次分账前登记接收方）
- 单号：渠道支付号 = 扣款号 = 合单号 = 平台 txnNo；子单号 = `<txnNo>_<两位序号>`，由平台给，包据此从账单与退款通知找回合单。渠道退款号 = `<二级商户号>/<attemptNo>`：微信查退款必须带二级商户号
- 建单必须带子单，合计与总额不符、子单号不属于这笔支付都拒绝，不发请求
- 分账两步：先分给平台（`finish=false`），查到 SUCCESS 后再用 `<settleNo>-F` 完结。合成一步时，平台那一笔若被关闭（没登记接收方等），佣金会跟着解冻给商家
- `settle` 可反复调用：每次先查完结单和分账单再决定做哪步，没有结果返回 PROCESSING。余额不足、参数与规则拒绝放进返回值；鉴权、限流、5xx 抛出
- 补差金额须在下单时用 `subsidy_amount` 声明，分账前补，一笔子单一次
- 进件：姓名、证件号、银行账号、手机号用微信支付公钥加密（RSA-OAEP）；上传的图片不带商家原文件名。联系人只支持法定代表人或经营者本人。二级商户号在 FINISH 之后才返回给平台
- 官方文档：<https://pay.wechatpay.cn/doc/v3/partner/4012086891>
- **只对本地签名桩与 `wechatpay-mock` 核对过，没有连过微信真实接口**（要平台商户号）
- 测试：`WechatEcommerceTckTest`、`WechatEcommerceFlowTest`
