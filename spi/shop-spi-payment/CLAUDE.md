# shop-spi-payment — 支付能力契约

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“能力提供方的统一外形”“迁移方案”；支付页“渠道扩展：Provider SPI”；计划 `docs/plans/platform-spi-wave5.md` M5；设计变更 `docs/design-changes/platform-spi.md` #840–#843。

## 职责
支付提供方（Stripe、PayPal……）与平台之间的契约。只有接口、标准模型、枚举与原因码，不含任何实现。包（`plugins/shop-plugin-payment-*`）以 provided 依赖它，平台（channel-payment）以 compile 依赖它；运行时按共享白名单 `com.yuanyuan.spi` 从平台加载这些类。

## 对外
- `PaymentProvider extends CapabilityProvider`（`@SpiContract(capability = "payment", version = "1.0")`）：必备 `webhooks()`、`clientConfig(ctx)`；可选端口 `payments()`（create / inspect / confirm / query / cancel）、`refunds()`（refund / query）、`disputes()`（query / submitEvidence / accept）、`reconciliation()`（fetchSettlement / listEvents）、`wallet()`（createWalletOrder / queryWalletOrder / ensureCustomer / detachPaymentMethod）。所有方法以 `CallContext` 为首参。
- 熔断与超时写在方法上（`@SpiOperation`，`PaymentTimeouts`）：经熔断的只有 create、inspect、confirm、refund、createWalletOrder、queryWalletOrder、ensureCustomer。
- 结果：`PaymentOutcome`、`RefundOutcome` 是密封类型（`of(status, …)` 按状态构造）；业务拒绝（卡被拒、渠道拒绝退款）在结果里，不抛异常。
- 错误：`SpiException` 的分类加 `PaymentReasons` 原因码（TOKEN_INVALID、STATE、WEBHOOK_SIGNATURE_INVALID 用 `invalidRequest(reason, msg)`；ALREADY_REFUNDED 用 `businessRejected`）。
- `PaymentCapability`：声明的能力必须与提供的端口一致（TCK `com.yuanyuan.spi.tck.payment.PaymentProviderTck`）。

## 依赖
只依赖 shop-spi-base（Enforcer `spi-contract-pure`）。

## 测试
`PaymentModelTest`（密封结果、toString 不泄露卡信息与令牌）。契约行为由 shop-spi-tck 的 `PaymentProviderTck` 校验，每个支付包继承它。

## 规则
- 小版本只加不改；改签名升主版本并同步两个包的 `spiRequires`。
- 枚举常量与平台 `channel.payment.api` 的同名枚举逐一相同（`PaymentErrorTranslatorTest#contractEnumsMirrorThePlatformEnums` 守护）。
- 模型的 toString 不输出卡号后四位以外的卡信息、邮箱、令牌、证据内容。

## 契约 1.1（中国站 C3-1a，变更 cn-#7、cn-#29）
- `@SpiContract` 版本 1.1；`MethodType` 加 `WECHAT_PAY`、`ALIPAY`；`FrontAction.Type` 加 `WECHAT_JSAPI`（wx.requestPayment 参数包 JSON）、`QR_CODE`（Native code_url）、`APP_PARAMS`（App 参数包 JSON）；`PaymentCapability` 加 `WECHAT_PAY`、`ALIPAY`（TCK 归收款端口）
- `ParsedWebhook` 末尾加 `ackBody`（C3-2，cn-#32：渠道要求的应答正文，支付宝 `success`；3 参构造器保留）
- `CreatePaymentRequest` 末尾加 `payerOpenId`（JSAPI / 小程序付款人 openid，不进日志）、`clientType`（web / h5 / miniprogram / app），11 参构造器保留

## 契约 1.2（中国站 C3-3d，变更 cn-#36）
- `PaymentProvider.shippingInfo()` 缺省 `Optional.empty()`（只加有缺省实现的端口，旧包不用改）；`ShippingInfoPort.upload` → `ShippingInfoResult`（UPLOADED / ALREADY_UPLOADED / RETRY / REJECTED，渠道结果不抛异常）
- `ShippingInfoRequest`（渠道支付号、付款人 openid（toString 不输出）、`LogisticsType`、包裹：运单号、**平台**快递编码、商品描述、已掩码联系方式）；`PaymentCapability.SHIPPING_INFO`（TCK 端口 shippingInfo）

## 契约 1.3（中国站网页支付，变更 cn-#87）
- `CreatePaymentRequest` 末尾加 `payerClientIp`（付款人公网 IP，微信 H5 支付下单必填，不进日志）；13 参、11 参构造器保留

## 契约 1.4（商家收款账户与转账，变更 iteration-5 #1068）
- `PaymentProvider.sellerPayouts()` 缺省 `Optional.empty()`（旧包不用改）；`SellerPayoutPort`：createAccount、onboardingLink、queryAccount、transfer、reverse；`PaymentCapability.SELLER_PAYOUT`（TCK 端口 sellerPayouts）
- `PayoutTransferRequest` / `PayoutReversalRequest` 的 `resend = true` 表示之前发过、结果未知，包须先查渠道有没有做成再决定是否发送
- `PayoutResult`：DONE / INSUFFICIENT_BALANCE / REJECTED；结果未知要抛异常，不要返回 REJECTED
- 对账行类型加 `SELLER_TRANSFER`

## 契约 1.5（合单支付、分账与商家进件，变更 iteration-5 #1070）
- `CreatePaymentRequest.splits`（缺省空）与 `RefundRequest.split`（缺省空），旧签名的构造器保留；`PayoutResult.Outcome.PROCESSING` 只有分账端口返回
- `SplitSettlementPort`：frozen、subsidize、settle、giveBack；能力 `SPLIT_SETTLEMENT`。有这个端口的提供方建单必须带子单
- `SellerApplymentPort`：uploadImage、submit、query；能力 `SELLER_APPLYMENT`。`ApplymentRequest` 含证件与银行账号，toString 不输出
- TCK：一个包有多个支付提供方时，测试类用 `providerCode()` 指明测哪个
