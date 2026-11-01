# channel-messaging — 消息渠道（邮件 SES、短信 Twilio）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
消息渠道（邮件 SES、短信 Twilio）。详见设计分页：12-通知与统计；专题 01-系统交互 §1（channel 的 messaging 子包）；非功能与安全基线 §4（SES 降级）。

## 包结构
- `com.yuanyuan.channel.messaging.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.channel.messaging` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.channel.messaging.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `EmailSender`：SMTP 发信。本地与 dev 指向 Mailpit（http://localhost:8025 查看），生产指向 SES 的 SMTP 端点（凭证在 Secrets Manager）；失败抛 `CHANNEL_EMAIL_UNAVAILABLE`
- 只被 notification、report 与 web-hook 调用（ArchUnit）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-messaging）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取
