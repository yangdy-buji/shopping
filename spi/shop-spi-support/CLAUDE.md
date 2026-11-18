# shop-spi-support — 客服工具能力契约

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“能力提供方的统一外形”“Webhook”；客服页（`13-客服.md`）“外部客服工具接入”；通用桩协议 `docs/design-changes/iteration-3.md` #133；计划 `docs/plans/platform-spi-wave5.md` M2；设计变更 `docs/design-changes/platform-spi.md` #880–#899。

## 职责
外部客服工具（通用桩，选定后的 Gorgias / Zendesk）与平台之间的契约。只有接口、标准模型、能力枚举、原因码与超时常量，不含实现。包（`plugins/shop-plugin-support-*`）以 provided 依赖它，平台（channel-open）以 compile 依赖它；运行时按共享白名单 `com.yuanyuan.spi` 从平台加载这些类。

## 对外
- `SupportToolProvider extends CapabilityProvider`（`@SpiContract(capability = "support", version = "1.0")`）：必备 `webhooks()`（`parseWebhook(ctx, WebhookRequest)`、`verifySidebar(ctx, WebhookRequest)`）；可选 `tickets()`（`fetchTicket(ctx, ticketId) → Optional<TicketSnapshot>`、`updateTicketFields(ctx, ticketId, fields, 幂等键)`、`deleteConversation(ctx, ticketId, 幂等键)`）。
- 都不经熔断（迁移前也没有）；超时 `SupportTimeouts`（入站 5 秒、出站 15 秒，兜底用）。
- 模型：`WebhookRequest`（原始字节，toString 只打长度）、`ParsedTicketWebhook`（不认识的事件 `eventType = null`）、`SidebarRequest`、`TicketSnapshot`（明文邮箱、姓名，toString 掩码）。不带 provider：平台按调用的提供方补。
- 错误：`INVALID_REQUEST` + `SupportReasons`：`SIGNATURE_INVALID`（签名不符、缺头、时间戳不合法或超窗、密钥未配置）、`MALFORMED_PAYLOAD`、`FIELD_TOO_LONG`（事件 id 128、会话 id 64、消息 id 40）。
- `SupportCapability { TICKET_READ, TICKET_WRITE, CONVERSATION_DELETE, WEBHOOK, SIDEBAR, EXTERNAL_CALLS }`：前三项对应工单端口，WEBHOOK / SIDEBAR 对应 webhook 端口，`EXTERNAL_CALLS` 不对应端口（工单端口真的访问外部；桩不声明，平台调用记录记 STUBBED）。对应关系在 TCK `com.yuanyuan.spi.tck.support.SupportToolProviderTck`。

## 依赖
只依赖 shop-spi-base（Enforcer `spi-contract-pure`）。

## 测试
`SupportModelTest`（toString 掩码、请求体拷贝、必填项）。契约行为由 shop-spi-tck 的 `SupportToolProviderTck` 校验。

## 规则
- 小版本只加不改；改签名升主版本并同步包的 `spiRequires`。
- 模型的 toString 不输出邮箱、姓名与请求体。
