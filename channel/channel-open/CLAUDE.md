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
- `SupportWebhookApi`（只被 web-hook 调用）：`receive(provider, headers, body)` 验签 → open_webhook_inbox → 同事务发布 `ChannelTicketEvent`
- `ChannelOpenError`（CHANNEL_OPEN_*）
- 事件（shop-events `events.channel.open`）：`ChannelTicketEvent`（只带邮箱哈希与买家令牌，cs 唯一消费方）

## 实现（迭代 3 切片 5）
- `domain.SupportProvider`（适配器 SPI：验签与标准化、出站调用）、`domain.SharedSecretSigner`（`x-support-timestamp` + `x-support-signature` = hex(HMAC-SHA256(secret, ts + "." + body))，时间窗 ±5 分钟，密钥为空一律拒绝）
- `infrastructure.StubSupportProvider`（provider = STUB，密钥 `shop.channel.support.stub.secret` / 环境变量 SUPPORT_TOOL_STUB_SECRET；fetchTicket 返回空，写操作不访问外部）
- `application.SupportToolService`（按 provider 路由，未知 CHANNEL_OPEN_PROVIDER_UNKNOWN；每次调用记 support_tool_call_log，字段不含个人信息）、`application.SupportWebhookService`（验签 → open_webhook_inbox 密文、(provider, channel_event_id) 去重 → 同事务发布 ChannelTicketEvent，邮箱只放哈希）
- 选定 Gorgias / Zendesk 后：新增一个 SupportProvider 实现（厂商签名、负载映射、REST 调用），cs 与接口层不变
- 测试：`infrastructure/StubSupportProviderTest`；集成见 app 的 `CsFlowIntegrationTest`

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
- 测试 `infrastructure/TurnstileVerifierTest`（本地桩服务，官方测试 secret 通过 / 失败、不可达按失败）

## 接入外部客服工具时的清单（验收修复 B，变更 iteration-5 #348）
- 新增 `SupportProvider` 实现；买家端“联系客服”改为调用 `POST /api/buyer/v1/cs/contact-token`，带上令牌打开外部工具（接口已有，前端尚未调用，iteration-3 #127）

## 验收修复 B（变更 iteration-5 #330）
- `application/SupportInboxRetentionJob`（worker，channel-open.webhook-inbox-retention）：open_webhook_inbox 满 90 天删除；依赖追加 shedlock-spring
