# channel-messaging — 消息渠道（邮件 SES、短信 Twilio）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
消息渠道（邮件 SES、短信 Twilio）。详见设计分页：12-通知与统计；专题 01-系统交互 §1（channel 的 messaging 子包）；非功能与安全基线 §4（SES 降级）。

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
- 供应商实现：`infrastructure/SmtpEmailProvider`（EMAIL / smtp）：本地与 dev 指向 Mailpit（http://localhost:8025 查看），生产指向 SES 的 SMTP 端点（凭证在 Secrets Manager）；有 HTML 时发 multipart；失败抛 `CHANNEL_EMAIL_UNAVAILABLE`
- 业务调用方只调 `MessageDispatcher`（一期为 notification；report 有依赖声明但未发信），不直接调某个 ChannelProvider；集成测试可注册替身 ChannelProvider（code = capture）并配置 `shop.messaging.routes.email=capture`

### 新增一个供应商（如邮件改 SES API / SendGrid、短信接 Twilio）
1. 在 `infrastructure` 写一个 `ChannelProvider` 实现（`@Component`），`channel()` 返回所属渠道，`code()` 取新标识（小写，写入发送日志 provider）；凭证只在本模块读取（Secrets Manager / 配置），超时 ≤ 5 秒
2. 明确拒绝（地址无效、未开通）抛 `BizException`（本模块 `MessagingError` 加 `CHANNEL_` 前缀错误码），超时等临时故障抛运行时异常
3. 配置 `shop.messaging.routes.<渠道>=<code>` 切换；同渠道保留旧供应商可随时切回。业务代码（notification）不改
4. 单测参照 `RoutingMessageDispatcherTest`；外部服务只用沙箱 / 测试模式；回调（退信、投诉、STOP）经 web-hook 验签后进入本模块，再写 notification 的抑制名单（后续迭代）

### 新增一个渠道（如 App 推送）
1. `MessageChannel` 加枚举值（键名即配置键 `shop.messaging.routes.<小写>`）
2. 外部渠道：按上面新增供应商；notification 的 `ExternalChannelDeliverer.channels()` 加入该渠道
3. 自建渠道（不经外部供应商，如站内信）：不在本模块实现，由 notification 内部投递器处理（见 notification CLAUDE.md）
4. 模板表 channel 用同名取值；发送日志 / 抑制名单的地址哈希规则在 `NotificationSendService.addressHash`

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-messaging）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取

## 迭代 6 切片 6B（变更 iteration-5 #154）
- `OutboundMessage` 追加 headers、promotional（5 参构造器保留）；`SmtpEmailProvider` 写附加邮件头（去换行）、营销邮件用 `shop.messaging.email.marketing-from`（MAIL_MARKETING_FROM，空则同 from）；测试 `infrastructure/SmtpEmailProviderTest`
- 上线前：SES 的 DKIM 须覆盖 List-Unsubscribe 与 List-Unsubscribe-Post（RFC 8058），未在真实 SES 上验证

## 验收修复 A（变更 iteration-5 #302）
- `api/ChannelTemporaryException`：临时故障（消息不含地址、不带原始异常）；SPI 约定：明确拒绝抛 BizException，临时故障抛它，调用方决定是否重投
- `infrastructure/SmtpFailures`：按 SMTP 返回码分类。5xx、地址错、构造错 → `CHANNEL_EMAIL_REJECTED`（终态）；4xx、连接失败、超时、鉴权失败 → 临时；发送成功后关连接失败 → 算已发。上文“失败抛 CHANNEL_EMAIL_UNAVAILABLE”不再成立（它现在只是同步路径写入发送日志的错误码）
