# notification — 通知

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
通知。详见设计分页：12-通知与统计。

## 包结构
- `com.yuanyuan.notification.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.notification` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.notification.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `NotificationSendApi.sendNow`：同步发送（验证码、账户安全提醒）；按 requestId + 模板 + 渠道 + 收件人幂等；抑制名单（scope = ALL）拦截；发送日志只存地址哈希与消息号，不存正文
- 模板在 notification_template（迁移预置 AUTH_OTP、AUTH_NEW_DEVICE、AUTH_SOCIAL_BOUND）
- 事件驱动通知（event_template_mapping、偏好与退订、站内信）随订单通知在迭代 2 起加入

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、merchant、channel-messaging。不调用 user：收件人信息经本模块 api 中的 `RecipientResolver` 接口获取，由用户模块实现（依赖倒置，设计变更 C1）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: notification）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
