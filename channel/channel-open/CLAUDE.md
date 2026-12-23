# channel-open — 第三方渠道（客服工具等）

> 迭代 3 切片 5 实现通用适配与桩（用户决定 #3）。规格以设计文档为准：`docs/design/01-总纲/`；协议见 `docs/design-changes/iteration-3.md` #133。

## 职责
第三方渠道（客服工具等）。详见设计分页：13-客服；专题 01-系统交互。

## 包结构
- `com.yuanyuan.channel.open.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.channel.open` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.channel.open.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 3 切片 0 契约（实现随切片 5：通用适配 + 桩，用户决定 #3；`docs/design-changes/iteration-3.md` #20、#32）。
- `SupportToolApi`（只被 cs 调用）：`verifySidebarRequest`、`fetchTicket`、`updateTicketFields`、`deleteConversation`；`SidebarRequest` / `TicketSnapshot` 含明文邮箱，toString 掩码
- `SupportWebhookApi`（只被 web-hook 调用）：`receive(provider, headers, body)` 验签 → open_webhook_inbox → 同事务发布 `ChannelTicketEvent`；`receive(provider, connectionId, headers, body)`（M2 新增 default 方法，新路径 `/webhooks/support/{code}/{connectionId}` 用）
- `ChannelOpenError`（CHANNEL_OPEN_*；M2 新增 `CHANNEL_OPEN_UNAVAILABLE` 503：接入包被停用、加载失败、超时或出错）
- 事件（shop-events `events.channel.open`）：`ChannelTicketEvent`（只带邮箱哈希与买家令牌，cs 唯一消费方）

## 实现（迭代 3 切片 5）
- `domain.SupportProvider`（适配器 SPI：验签与标准化、出站调用）、`domain.SharedSecretSigner`（`x-support-timestamp` + `x-support-signature` = hex(HMAC-SHA256(secret, ts + "." + body))，时间窗 ±5 分钟，密钥为空一律拒绝；M2 起平台不再用它验签，保留为协议定义并供测试与联调签名）
- ~~`infrastructure.StubSupportProvider`~~：平台 SPI 计划 M2 起搬进接入包 `plugins/shop-plugin-support-stub`（见下节）
- `application.SupportToolService`（按 provider 路由，未知 CHANNEL_OPEN_PROVIDER_UNKNOWN；每次调用记 support_tool_call_log，字段不含个人信息）、`application.SupportWebhookService`（验签 → open_webhook_inbox 密文、(provider, channel_event_id) 去重 → 同事务发布 ChannelTicketEvent，邮箱只放哈希）
- 选定 Gorgias / Zendesk 后：新增一个 SupportProvider 实现（厂商签名、负载映射、REST 调用），cs 与接口层不变
- 测试：`domain/SharedSecretSignerTest`；`StubSupportProviderTest` 已搬到 app（M2）；集成见 app 的 `CsFlowIntegrationTest`

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。只被 cs 与 web-hook 调用（ArchUnit 守护）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-open）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取

## 全面 review（2026-11-02，分支 refactor/review-reverse）
- `SharedSecretSigner`：超出 Instant 范围的时间戳按验签失败（400，此前 500）；签名比对小写化用 Locale.ROOT；测试 `domain/SharedSecretSignerTest`
- `SupportProvider.callsExternal()`（default true，桩为 false）决定调用日志记 STUBBED / OK，路由层不再硬编码 STUB

## 一期收尾切片 U（变更 iteration-4 #300）
- `HumanVerificationApi`（Cloudflare Turnstile）：`infrastructure/TurnstileVerifier` + `HumanVerificationConfiguration`，配置 shop.channel.turnstile.*（TURNSTILE_ENABLED / SITE_KEY / SECRET_KEY / VERIFY_URL，默认关闭）；只被用户模块风控调用（ArchUnit `channelOnlyFrom(open)` 追加 user）
- 阿里云验证码 2.0（中国站，cn-#98）：`infrastructure/AliyunCaptchaVerifier`，配置 shop.channel.aliyun-captcha.*（ALIYUN_CAPTCHA_*，默认关闭），启用时优先于 Turnstile；测试 `AliyunCaptchaVerifierTest`
- 测试 `infrastructure/TurnstileVerifierTest`（本地桩服务，官方测试 secret 通过 / 失败、不可达按失败）

## 接入外部客服工具时的清单（验收修复 B，变更 iteration-5 #348）
- 新增 `SupportProvider` 实现；买家端“联系客服”改为调用 `POST /api/buyer/v1/cs/contact-token`，带上令牌打开外部工具（接口已有，前端尚未调用，iteration-3 #127）

## 验收修复 B（变更 iteration-5 #330）
- `application/SupportInboxRetentionJob`（worker，channel-open.webhook-inbox-retention）：open_webhook_inbox 满 90 天删除；依赖追加 shedlock-spring

## 平台 SPI 计划 M2：客服工具迁成接入包（platform-spi #880–#889）
- 验签、负载标准化与出站调用由接入包完成：契约 `spi/shop-spi-support`（`SupportToolProvider`），通用桩 `plugins/shop-plugin-support-stub`（包 `support-stub`、提供方 `stub`）。本模块是平台侧编排层：`SupportToolService`（按大写 provider 路由，未知 CHANNEL_OPEN_PROVIDER_UNKNOWN；support_tool_call_log，出站失败记 FAILED）、`SupportWebhookService`（收件箱与 ChannelTicketEvent）、`SupportInboxRetentionJob` 不变。
- `application.SupportSpiAdapter`（实现 `domain.SupportProvider`）：经 `SpiInvoker.provider(SupportToolProvider, 站点身份).byCode("stub")` 调包；对外 `code()` 仍是大写 `STUB`（M2-1）；错误翻译：INVALID_REQUEST 带 `SupportReasons` → CHANNEL_OPEN_SIGNATURE_INVALID（MALFORMED_PAYLOAD / FIELD_TOO_LONG 用文案变体 `malformedPayload` / `malformedPayloadFieldTooLong`），连接不存在或不属于该工具 → 验签失败，其余 → CHANNEL_OPEN_UNAVAILABLE；写操作的幂等键由它生成。`application.SupportToolConfiguration`：一个工具一个 bean。
- 配置：`shop.biz.identities."[vsmall.2c]".capabilities.support`（providers `[stub]`、连接 `support-stub`），连接 `support-stub` 的凭证 `secret` 读 `shop.channel.support.stub.secret`（同一属性，环境变量 SUPPORT_TOOL_STUB_SECRET），参数 `tolerance-seconds`。
- 不保留旧实现、没有切换开关（总控决定 W5-1）；Turnstile（`HumanVerificationApi`）不迁（M2-2）。
- 新增外部工具：加一个接入包（实现 `SupportToolProvider`，真访问外部时声明 `EXTERNAL_CALLS`）、在 `SupportToolConfiguration` 加一个 bean、在 `shop.biz` 加绑定与连接；cs、web-hook 不变。
- 测试：app 的 `channel.open.infrastructure.StubSupportProviderTest`（由本模块搬去，断言不变，经运行时与接入包）、`spi.support.SupportToolIntegrationTest`；ArchUnit「客服工具的桩实现不在平台」。

## B2B 站点构建触发（b2b-#6）
- `SiteDeployApi`（只被 b2b 调用，ArchUnit `channelOnlyFrom(open)` 追加 b2b，用户已批准）：`infrastructure/PagesDeployHookClient` + `SiteDeployConfiguration`，配置 `shop.channel.site-deploy.hooks.voyageseek`（SITE_DEPLOY_HOOK_VOYAGESEEK），站点只认 `voyageseek`，连接 2 秒、总 5 秒、不重试不跟随重定向。
- 钩子地址等同密钥：自己建 JDK HttpClient（RestClient 会把地址写进观测指标与异常），日志与返回值只有类别；alloy 采集端另外掩码 `deploy_hooks/`。测试 `PagesDeployHookClientTest.hookUrlNeverLogged`。
