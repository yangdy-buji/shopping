# shop-plugin-messaging-smtp — SMTP 消息接入包

> 规格：通知页 §3（渠道 SPI）；非功能与安全基线 §4（邮件可降级，单次 IO ≤ 5 秒）；SPI 规范页“业务包”“迁移方案”；计划 `docs/plans/platform-spi-wave5.md` M1；设计变更 `docs/design-changes/platform-spi.md` #860–#869；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-messaging` 的 `MessagingProvider`（包 code `messaging-smtp`，提供方 code `smtp` = 路由键 `shop.messaging.routes.email` 与发送日志 provider，`critical=false`：加载失败时应用照常启动，邮件按通知的重投等包恢复）。只发邮件（`EMAIL`、`EMAIL_HTML`、`EMAIL_HEADERS`），没有短信端口。本地与 dev 指向 Mailpit，生产指向 SES 的 SMTP 端点。移植自平台迁移前的 `channel-messaging` `SmtpEmailProvider` 与 `SmtpFailures`（已从平台删除，不保留旧实现），线格式与分类逐项不变。

## 连接
- 参数（平台按连接 `smtp-main` 注入，取值与 `spring.mail.*`、`shop.messaging.email.*` 同源，包不读环境变量）：`host`（必填）、`port`（缺省 25）、`username`、`auth`、`starttls`、`connect-timeout-ms`（缺省 3000）、`read-timeout-ms`（5000）、`write-timeout-ms`（5000）、`from`、`marketing-from`（空则同 from）。
- 凭证：`password`（`auth=true` 时才取，缺失为 AUTH_FAILED）。
- health 只看参数与凭证是否齐全，不连接服务器。

## 行为要点
- `JavaMailSmtpSender`：移植 Spring `JavaMailSenderImpl#doSend`——每次发送一个 `Session.getInstance(属性)`；空用户名、口令按 null 连接；补发送时间；先取 Message-ID、`saveChanges()` 后写回（发送日志里的 id 与邮件头一致）；连接鉴权失败 / 连接失败 / 发送失败 / 关连接失败的异常与 Spring 相同。
- `MimeMessageHelper`：移植 Spring 同名类用到的部分。有 HTML 时 mixed → related → alternative（纯文本 + HTML），UTF-8；地址严格解析、恰好一个，显示名按 UTF-8 编码。附加邮件头去掉换行。营销邮件用 `marketing-from`。
- `SmtpFailures`（原样移入）：5xx、地址错、构造错 → `Rejected(REJECTED)`；关连接失败（邮件已被接受）→ `Accepted`；鉴权失败 → `AUTH_FAILED`；4xx、连接失败、超时 → `RETRYABLE`。
- `MailException` 等五个异常类型移植自 Spring（`org.springframework` 在运行时共享白名单里，包不能用平台的 Spring 邮件类，平台也已没有 JavaMail）；`getMessage()` 不拼接各封邮件的异常文本。
- 日志与异常消息只有返回码与异常类型（JavaMail 的异常文本会回显收件地址）。不打指标、不建线程（JavaMail 的写超时自带的计时线程是库内部的）。

## 依赖
provided：shop-spi-messaging、bmf、spring-context、slf4j-api。私有（`privateArtifacts`，进 `lib/`）：`org.eclipse.angus:angus-mail`、`jakarta.mail:jakarta.mail-api`、`jakarta.activation:jakarta.activation-api`、`org.eclipse.angus:angus-activation`（版本由 Spring Boot BOM 管理；bmf 1.2.0 起这些包不共享，一律用包自己的）。

## 测试
- `SmtpMessagingProviderTckTest`（消息 TCK，「供应商」是 TCK 的 `SmtpStubServer`）
- `SmtpEmailProviderTest`、`SmtpFailuresTest`（由平台同名测试迁来，断言不变；另有包这一层的契约结果用例）
- `SmtpWireParityTest`（与迁移前平台客户端的 SMTP 会话逐行相同，样本 `src/test/resources/smtp/wire-golden.txt`）
- 从 zip 加载、经运行时调用：app 的 `MessagingPackageIntegrationTest`、`SmtpProviderPathTest`、`NotificationRetryIntegrationTest`、`NotificationMailpitIntegrationTest`
