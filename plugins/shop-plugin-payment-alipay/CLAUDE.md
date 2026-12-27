# shop-plugin-payment-alipay — 支付宝接入包

> 规格：中国站设计 §5.6（`docs/design/01-总纲/23-中国站（vsshop.cn）.md`）；变更 `docs/design-changes/cn-site.md` cn-#32；计划 `docs/plans/cn-site.md` C3-2；运维 `docs/runbook/cn-alipay.md`；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-payment` 1.1 的 `PaymentProvider`（包 code `payment-alipay`，提供方 code `alipay`，`critical=false`）：支付宝开放平台经典网关（`gateway.do`），公钥模式 RSA2。HTTP 用 JDK `HttpClient`（HTTP/1.1，不跟随重定向），签名与验签用 JCA（`AlipayCrypto`），JSON 用包私有的 Jackson，不依赖支付宝 SDK。能力 ALIPAY、REFUND、PARTIAL_REFUND、SETTLEMENT_REPORT。

## 代码结构（iteration-5 #880）
`AlipayPaymentProvider`（能力声明与装配）、`AlipayClient`（参数、请求签名、应答验签、错误分类）、`AlipayMapping`（单号、金额、状态与报文转换）、`AlipayPayments`、`AlipayRefunds`、`AlipayWebhooks`、`AlipayReconciliation`、`AlipayBill`、`AlipayCrypto`。

## 连接
- 凭证：`appPrivateKey`（应用私钥，PKCS#8，单行 Base64 或 PEM）、`alipayPublicKey`（支付宝公钥）。
- 参数：`app-id`、`notify-url`（必填）、`return-url`（`{parent}` 换父单号）、`seller-id`（填了就核对通知）、`gateway-url`（缺省 https://openapi.alipay.com/gateway.do）、`subject`（没有商品名时的缺省标题，后接父单号；有商品名时用商品名，cn-#133）、`time-expire-minutes`（30）、`verify-responses`（缺省 true，只有 TCK 关）、`bill-ready-hour`（10）、`connect-timeout-ms`（3000）、`read-timeout-ms`（10000）。
- AppID、通知地址与两项密钥齐全 health 才 UP（不访问支付宝）。

## 行为要点
- 单号：渠道支付号 = out_trade_no = 平台 txnNo；扣款号 = trade_no；渠道退款号 = `out_trade_no:out_request_no`（out_request_no = attemptNo，`refundId`）。单号按 `[A-Za-z0-9_-]{1,64}` 校验。
- 建单不访问支付宝：本地签 `alipay.trade.page.pay`（发起端 web）或 `alipay.trade.wap.pay`（h5，另带 quit_url）的网关地址，前端动作 REDIRECT_URL；biz_content 带 time_expire（北京时间）；只收 CNY；发起端 miniprogram / app 抛 STATE。
- 查单「交易不存在」（买家还没打开地址）按 REQUIRES_PAYMENT_METHOD 返回；WAIT_BUYER_PAY 同；TRADE_SUCCESS / TRADE_FINISHED 成功；TRADE_CLOSED 取消。没有付款失败状态。
- 取消：查单，不存在 / 已关闭直接返回，已支付抛 STATE，否则 `alipay.trade.close`（关单时 TRADE_STATUS_ERROR 再查一次）。
- 同步应答一律 HTTP 200：截取应答节点原文验签（`rawField`，不重新序列化）；成功应答必须验签通过，失败应答带签名时也验。错误分类见类注释。
- 退款 `alipay.trade.refund`：fund_change = Y 成功，否则 `alipay.trade.fastpay.refund.query` 为准（查不到按处理中）。
- 异步通知：表单解析（按通知里的 charset 解码），排除 sign、sign_type 验签，核对 app_id、seller_id；只把 TRADE_SUCCESS / TRADE_FINISHED 转为 PAYMENT_SUCCEEDED；`ackBody = "success"`；事件 id `out_trade_no:trade_status`（退款类加 out_biz_no）。
- 对账：`alipay.data.dataservice.bill.downloadurl.query`（trade）→ 下载 zip（`AlipayBill.parseZip`，GBK「业务明细」，按表头取列，服务费取反）；UTC 日取北京日当天与次日两份，按完成时间过滤；出账前「账单不存在」抛 RETRYABLE。
- 日志只记接口名与错误码，不记请求 / 应答体。

## 依赖
provided：shop-spi-payment、bmf、spring-context、slf4j-api。私有：jackson-databind / jackson-core（3.x）、jackson-annotations（2.x）、shop-plugin-kit（接入包公共库，#843）。

## 测试
`AlipayPaymentProviderTckTest`（支付 TCK；`createCallsChannel()` / `unknownPaymentIsAwaiting()` / `reportsDeclines()` 钩子，幂等键读 biz_content）；`AlipayFlowTest`（进程内网关桩 `StubAlipay`：跳转地址签名、应答伪造、查单 / 关单、退款与退款查询、通知验签与拒收、GBK zip 账单跨北京日、出账时间）。密钥测试时生成（`TestKeys`），不入库。app `CnSiteIntegrationTest#alipayRedirectsToThePagePayAndRecoversAMissedNotice` 从正式产物加载本包走整链。
