# shop-spi-messaging — 消息能力契约

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“能力提供方的统一外形”“迁移方案”（`ChannelProvider` 行）；通知页 §3（渠道 SPI，事务类与营销类分开发送）；计划 `docs/plans/platform-spi-wave5.md` M1；设计变更 `docs/design-changes/platform-spi.md` #860–#869。

## 职责
消息供应商（SMTP / SES SMTP 端点，以后的 SES API、Twilio……）与平台之间的契约。只有接口、标准模型、能力枚举与原因码，不含任何实现。包（`plugins/shop-plugin-messaging-*`）以 provided 依赖它，平台（channel-messaging）以 compile 依赖它；运行时按共享白名单 `com.yuanyuan.spi` 从平台加载这些类。

## 对外
- `MessagingProvider extends CapabilityProvider`（`@SpiContract(capability = "messaging", version = "1.0")`）：可选端口 `email()`（`EmailPort.send(ctx, EmailMessage) → SendOutcome`）与 `sms()`（`SmsPort.send(ctx, SmsMessage) → SendOutcome`）。
- 结果：`SendOutcome.Accepted(providerMessageId)`（SMTP 为 Message-ID 头的值，写入发送日志）；`SendOutcome.Rejected(reasonCode, detail)` 只用于终态拒绝（`MessagingReasons.REJECTED`：5xx、地址无效、邮件构造错），平台记 FAILED。
- 临时故障抛 `SpiException`：4xx、连接失败、超时 → `RETRYABLE`（限流可用 `RATE_LIMITED`），鉴权失败 → `AUTH_FAILED`；平台一律按临时故障重投。
- 模型：`EmailMessage(to, subject, textBody, htmlBody, headers, promotional)`、`SmsMessage(to, textBody, promotional)`，`toString` 不输出地址、主题、正文与头的值。
- `MessagingCapability { EMAIL, EMAIL_HTML, EMAIL_HEADERS, SMS }`：前三项对应邮件端口，SMS 对应短信端口（TCK `com.yuanyuan.spi.tck.messaging.MessagingProviderTck`）。未声明 EMAIL_HTML / EMAIL_HEADERS 的包忽略 HTML / 附加头，不报错。
- 超时 `MessagingTimeouts.SEND_MS`（60 秒，只作兜底）；发送不经熔断（与迁移前一致）。

## 依赖
只依赖 shop-spi-base（Enforcer `spi-contract-pure`）。

## 测试
`MessagingModelTest`（toString 不泄露、必填项与默认值、结果类型、契约注解）。契约行为由 shop-spi-tck 的 `MessagingProviderTck` 校验，每个消息包继承它。

## 规则
- 小版本只加不改；改签名升主版本并同步包的 `spiRequires`。
- 模型、包的日志与异常消息不得包含收件地址、正文、退订链接里的令牌。

## 中国站 C2-1（变更 cn-#27）
- `SmsMessage` 末尾加 `templateKey`（通知模板编码）、`params`（模板变量，空值安全的只读拷贝）；保留 3 参构造器，`toString` 只打 promotional 与 templateKey；小版本，契约版本不升。模板短信服务商（阿里云）用它们，自由文本服务商照旧读 `textBody`
