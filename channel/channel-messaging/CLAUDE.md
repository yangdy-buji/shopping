# channel-messaging — 消息渠道（平台侧编排；邮件经 SMTP 接入包发出）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
消息渠道的平台侧编排：路由（`MessageDispatcher`）、指标、把消息交给供应商。**平台 SPI 计划 M1 起真正发信的代码在接入包里**（契约 `spi/shop-spi-messaging`，SMTP 包 `plugins/shop-plugin-messaging-smtp`，包 code `messaging-smtp`、提供方 `smtp`；生产经 SES 的 SMTP 端点，dev 为 Mailpit），平台 classpath 上没有 JavaMail。详见设计分页：12-通知与统计 §3；SPI 规范页「迁移方案」；专题 01-系统交互 §1；非功能与安全基线 §4（邮件可降级）；计划 `docs/plans/platform-spi-wave5.md` M1、设计变更 `docs/design-changes/platform-spi.md` #860–#869。

## 包结构
- `com.yuanyuan.channel.messaging.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.channel.messaging` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.channel.messaging.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api（消息渠道 SPI，变更 iteration-4 #220–#229）
- `MessageChannel`：EMAIL / SMS / INBOX（与模板表 channel 取值一致）。INBOX 站内信归 notification 自建，本模块不为它注册供应商
- `ChannelProvider`（SPI，设计 12 §3）：`channel()`、`code()`（供应商标识，同渠道唯一，如 smtp）、`capabilities()`（是否支持主题 / HTML）、`send(OutboundMessage) → SendReceipt(channel, provider, providerMessageId)`。明确拒绝抛 BizException（调用方记 FAILED），临时故障抛其他运行时异常（调用方重试）；不得记录收件地址与正文
- `MessageDispatcher`（路由门面，实现 `application/RoutingMessageDispatcher`，装配 `application/MessagingConfiguration`）：按 `shop.messaging.routes.<渠道>` 选供应商发送；去掉供应商不支持的主题 / HTML；`routeOf(channel)` 查当前路由
  - 路由规则：配置了路由 → 必须指向该渠道已注册的供应商，否则**启动失败**；未配置 → 该渠道恰好一个供应商时用它、多个时启动失败；没有供应商 → 发送抛 `CHANNEL_MESSAGING_NO_PROVIDER`（一期短信即如此），不静默丢弃；同渠道重复 code 启动失败
  - 配置：`shop.messaging.routes.email: ${MAIL_PROVIDER:smtp}`、`shop.messaging.routes.sms: ${SMS_PROVIDER:}`（application.yml；修改后重启生效）
  - 指标 `shop_messaging_send_total{channel, provider, outcome = sent | rejected | error | no_provider}`（无供应商时 provider = none），不含地址
- 供应商来自两处（M1，`application/MessagingConfiguration`）：
  - **接入包**：路由指向的 code 没有同名 `ChannelProvider` bean 时，按站点身份 `shop.biz.site-identity`（缺省 `vsmall.2c`）身份链上 `capabilities.messaging.providers` 的绑定建 `application/MessagingSpiAdapter`（一期根身份 `2c` 绑 `smtp`，连接 `smtp-main`，见 app 的 application.yml）。既不是 bean 也没有绑定 → 启动失败。适配器经 `SpiInvoker.provider(MessagingProvider, 站点身份).byCode(code)` 调包：`Accepted` → `SendReceipt`；`Rejected` → `BizException(CHANNEL_EMAIL_REJECTED)`；任何 `SpiException`（4xx、连不上、鉴权失败、运行时超时、包被停用或加载失败）→ `ChannelTemporaryException(CHANNEL_EMAIL_UNAVAILABLE)`，不带原始异常。不经熔断。
  - **Spring 里的 `ChannelProvider` bean**：只剩测试替身。集成测试可注册替身（code = capture）并配置 `shop.messaging.routes.email=capture`，替身优先于接入包。
- SMTP 的连接参数与凭证：连接 `shop.biz.connections.smtp-main`，取值仍来自 `spring.mail.*`（MAIL_HOST、MAIL_PORT、MAIL_USERNAME、MAIL_PASSWORD、MAIL_SMTP_AUTH、MAIL_STARTTLS、三个超时）与 `shop.messaging.email.*`（MAIL_FROM、MAIL_MARKETING_FROM）。平台已没有 Spring 的邮件自动配置，这组键只是取值来源，由包按连接读取；口令引用 `env:spring.mail.password`（要换 Secrets Manager 时改成 `secret:<路径>`）
- 业务调用方只调 `MessageDispatcher`（一期为 notification；report 有依赖声明但未发信），不直接调某个 ChannelProvider

### 新增一个供应商（如邮件改 SES API / SendGrid、短信接 Twilio）（M1 起）
1. **先写接入包**，不在平台里写实现：照 `plugins/CLAUDE.md`「如何新建一个包」建 `plugins/shop-plugin-messaging-<code>`，实现契约 `MessagingProvider`（`email()` / `sms()` 端口，声明对应的 `MessagingCapability`），测试继承 TCK `com.yuanyuan.spi.tck.messaging.MessagingProviderTck`；第三方库列进 `privateArtifacts`。明确拒绝返回 `SendOutcome.Rejected`，临时故障抛 `SpiException`（RETRYABLE / RATE_LIMITED / AUTH_FAILED），日志与消息不含收件地址与正文；包内超时 ≤ 5 秒
2. app 的 application.yml：在身份上加绑定 `capabilities.messaging.providers`、连接 `shop.biz.connections.<id>`（凭证用 `secret:<路径>` 或 `env:`）
3. 配置 `shop.messaging.routes.<渠道>=<code>` 切换（重启生效）；同渠道保留旧包的绑定可随时切回。业务代码（notification）与本模块不改
4. 进程内 `ChannelProvider` 实现只留给测试替身；外部服务只用沙箱 / 测试模式；回调（退信、投诉、STOP）经 web-hook 验签后进入本模块，再写 notification 的抑制名单（后续迭代）

### 新增一个渠道（如 App 推送）
1. `MessageChannel` 加枚举值（键名即配置键 `shop.messaging.routes.<小写>`）
2. 外部渠道：按上面新增供应商；notification 的 `ExternalChannelDeliverer.channels()` 加入该渠道
3. 自建渠道（不经外部供应商，如站内信）：不在本模块实现，由 notification 内部投递器处理（见 notification CLAUDE.md）
4. 模板表 channel 用同名取值；发送日志 / 抑制名单的地址哈希规则在 `NotificationSendService.addressHash`

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。监听其他模块的事件只依赖 shop-events，不算模块依赖。Maven：shop-common、shop-events、shop-spi-runtime（运行时，不是 Modulith 模块）、shop-spi-messaging（契约）；不依赖 JavaMail 与 spring-boot-starter-mail（ArchUnit「JavaMail 与 Spring 邮件类不在平台」）。

## 测试
`RoutingMessageDispatcherTest`（路由）、`MessagingSpiAdapterTest`（模型映射、错误翻译）。经运行时与真实包的路径在 app：`com.yuanyuan.channel.messaging.application.MessagingPackageIntegrationTest`、`SmtpProviderPathTest`（迁移前 `SmtpFailuresTest` 的 4 个供应商用例）；SMTP 实现与分类的单测随类搬进包（`SmtpEmailProviderTest`、`SmtpFailuresTest`、`SmtpWireParityTest`）。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-messaging）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取

## 迭代 6 切片 6B（变更 iteration-5 #154）
- `OutboundMessage` 追加 headers、promotional（5 参构造器保留）；SMTP 供应商写附加邮件头（去换行）、营销邮件用 `shop.messaging.email.marketing-from`（MAIL_MARKETING_FROM，空则同 from）。M1 起在接入包 `SmtpEmailProvider`，测试随类搬到包里
- 上线前：SES 的 DKIM 须覆盖 List-Unsubscribe 与 List-Unsubscribe-Post（RFC 8058），未在真实 SES 上验证

## 验收修复 A（变更 iteration-5 #302）
- `api/ChannelTemporaryException`：临时故障（消息不含地址、不带原始异常）；SPI 约定：明确拒绝抛 BizException，临时故障抛它，调用方决定是否重投
- `SmtpFailures`（M1 起在接入包里，逻辑不变）：按 SMTP 返回码分类。5xx、地址错、构造错 → `CHANNEL_EMAIL_REJECTED`（终态）；4xx、连接失败、超时、鉴权失败 → 临时；发送成功后关连接失败 → 算已发。上文“失败抛 CHANNEL_EMAIL_UNAVAILABLE”不再成立（它现在只是同步路径写入发送日志的错误码）

## B2B 步 2–4 · T2 按业务身份选连接（变更 b2b-#20）
- `OutboundMessage.bizIdentity`（可空，末位；旧的 5 / 7 参构造器保留，为空即站点身份，零售不变）；`MessagingSpiAdapter` 按它选身份链上的连接：`self.voyageseek.2b` 的连接由 `B2B_MAIL_CONNECTION` 选：缺省 `smtp-b2b-shared`（零售的服务器与凭证）；`smtp-b2b` 只取 `B2B_MAIL_HOST/PORT/USERNAME/PASSWORD/SMTP_AUTH/STARTTLS`，**不回落 `MAIL_*`**（漏配时会把零售凭证发给别的主机）。两个的发件人都是 `B2B_MAIL_FROM`（缺省 `VoyageSeek <no-reply@voyageseekllc.com>`）。半配（配了 HOST 没选 smtp-b2b、选了而主机 / 账号 / 口令不齐）由 `B2bMailConnectionCheck` 拒绝启动
- 消息指定的身份没有自己的绑定与已登记的连接、连接的 from 为空、编码不合法 → `CHANNEL_MESSAGING_NO_PROVIDER` 终态失败：`byCode` 不看绑定，否则会落到默认连接 `smtp-main`，用零售的发件人发出去
- 路由仍只有一个（`shop.messaging.routes.email`），两个身份用同一个提供方 code；以后某个身份要换提供方再扩
- 测试：`RoutingMessageDispatcherTest`（去主题 / HTML 时保留身份）、app `MessagingPackageIntegrationTest`（两个身份同进程、没有绑定不落回零售）、`B2bMailConnectionTest`（正式 application.yml：半配启动失败、零售凭证不外发）

## B2B 发信可选经 xs（变更 b2b-#40）
- 规范来源：Roo 知识库 rpc/readme。`infrastructure/xs/XsEmailClient`（@Component）以 `@RpcReference(version = "1.0", timeoutMs = 15000)` 字段注入 xs 的 `EmailNotificationPort`（Pandora Spring Boot Starter，只做 Consumer；只支持字段注入，不在构造器里用）。依赖：`mw-pandora-springboot-starter`（排除 gaia-common）与 `xs-api`（vendor 副本在仓库根 `third_party/maven-repo`，排除全部传递依赖）；不直接依赖 mw-pandora、mw-light-rpc-client / server、nacos-client。只有本模块能引用 `com.yuanyuan.xs..`、`com.yuanyuan.mw..`（app 的 ArchitectureRules）
- 选择：`MessagingSpiAdapter` 对指定身份的消息，连接（身份上 `settings.<code>.connection`）的 provider 是 `xs-email`（`B2B_MAIL_CONNECTION=xs-b2b` → 连接 `xs-b2b`）时改走 `XsEmailClient`，参数是连接上的、身份上的覆盖（`from` 必填、`app-name` 缺省 shopping-b2b）；回执 provider `xs-email`、id 为 Resend 的消息 id。零售与 smtp 连接不变
- 映射与分类见类注释：裸地址；`OutboundMessage.messageNo`（发送日志消息号，ExternalChannelDeliverer 传入，旧构造器保留）作幂等键 `<app-name>:<messageNo>`；`INVALID_ARGUMENT` / `DOMAIN_NOT_FOUND` / `APP_FORBIDDEN` → `CHANNEL_EMAIL_REJECTED`；其余（含 Pandora 未开、找不到 provider、超时）→ `ChannelTemporaryException`。不用 xs 的 errorMessage（会回显地址）
- 开关：`pandora.enabled` / `pandora.rpc.enabled` = `PANDORA_ENABLED`（缺省 false），`pandora.sar-path` = `PANDORA_SAR_PATH`（缺省 `/opt/pandora/mw.sar`，必须是解压目录、绝对路径）。`infrastructure/xs/PandoraSarGuard`（EnvironmentPostProcessor，`META-INF/spring.factories`）在开启而 SAR 不可用时关掉 Pandora 并告警，应用照常启动。Nacos 凭证与命名空间在 `.credentials`（`[nacos]` 组，工作目录或用户目录），不在 Spring 配置里
- `B2bMailConnectionCheck` 接受 `xs-b2b`（配着 `B2B_MAIL_*` 不算半配；Pandora 没开只告警）
- 已知不改（评审 L3）：`RoutingMessageDispatcher` 的指标 `shop_messaging_send_total` 按路由 code 打 provider 标签，经 xs 的发送也记 `provider=smtp`；按提供方区分看发送日志（provider 为 `xs-email`）
- 评审修复（H1、L1、L2）：Starter 只带 mw-sdk-loader、mw-pandora-boot / sdk、mw-light-rpc-sdk、mw-logging 与 commons-lang3 / io / collections4，排除了 gaia-common、hutool-all、guava、fastjson2（hutool 由 SAR 自带）；`PandoraProfileGuard`（EnvironmentPostProcessor）去掉 Starter 按 envSign 自动加的 profile（实测 `SPRING_PROFILES_ACTIVE=migrate` 时激活了 `default, migrate`，零售同样受影响）；SAR 自带的 logback 用镜像里的 `/app/config/pandora-logback.xml`（compose 的 JAVA_OPTS）
- 一个进程只能加载一次 Pandora（SAR 的 `shared.classloader.lifetime=process`）：同一 JVM 里第二个开了 Pandora 的 Spring 上下文会失败，两个 live 用例要分开跑
- 测试：`XsEmailClientTest`、`PandoraSarGuardTest`；app `B2bMailConnectionTest`（xs 连接两例）、`ArchitectureRulesTest`（xs 契约只在本模块）；`PandoraProfileGuardTest`；`XsPandoraWiringLiveTest`、`XsMailSpringApplicationLiveTest`（默认跳过，`XS_PANDORA_WIRING=1 PANDORA_SAR_PATH=…`，分开跑：真的加载 SAR、连 Nacos，发一个 xs 必拒的请求，不发信；后者走 SpringApplication，含 EnvironmentPostProcessor）

## 中国站 C2-1（变更 cn-#27）
- `api/OutboundMessage` 末尾加 `templateCode`、`templateParams`（保留 9 参构造器，变量做空值安全拷贝）；`RoutingMessageDispatcher` 改路由时原样带上；`MessagingSpiAdapter` 短信构造 `SmsMessage(to, text, promotional, templateCode, templateParams)`，模板短信服务商（阿里云）按模板号与变量发
- 中国站短信路由 `shop.messaging.routes.sms: aliyun-sms`（`application-cn.yml`），连接 `aliyun-sms-main`

## 邮件退信与投诉回调（变更 iteration-5 #1051）
- `api/MailFeedbackApi.receive(provider, connectionId, headers, body)`：web-hook 的 `MessagingWebhookController`（`POST /webhooks/messaging/{code}/{connectionId}`）调用；`application/MailFeedbackService` 经 SPI 运行时调提供方的 `FeedbackPort`（消息契约 1.1），每条硬退信或投诉在同一事务内发 `ChannelMailFeedbackEvent`（shop-events `events.channel.messaging`，只带 `Hashes.emailHash`），通知模块的 `MailFeedbackListener` 写抑制名单
- 验签失败 → `CHANNEL_MESSAGING_WEBHOOK_SIGNATURE_INVALID`（400）；包不可用或超时 → `CHANNEL_EMAIL_UNAVAILABLE`（503，供应商重投）；不需处理的事件回 200 `IGNORED`
- 指标 `shop_messaging_feedback_total{provider,type}`；告警 `shop-mail-bounce-rate`、`shop-mail-complaint-rate`、`shop-mail-daily-volume-near-cap`
- 连接：`resend-main`（签名密钥 `secret:<环境>/resend/webhook-secret`）、`ses-main`（参数 `topic-arn`）；runbook `docs/runbook/mail-provider.md`
