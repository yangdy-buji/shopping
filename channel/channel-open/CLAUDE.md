# channel-open — 第三方渠道（客服工具等）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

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

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。只被 cs 与 web-hook 调用（ArchUnit 守护）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-open）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取
