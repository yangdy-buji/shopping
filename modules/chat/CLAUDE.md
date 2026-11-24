# chat — 在线聊天

> B2B 步 2 建骨架，步 3 补全。规格：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §6（聊天）、§7（AI 接待）。

## 职责
访客与坐席的聊天会话、转人工路由、消息传输、AI 接待与翻译、会话总结。现在只有错误码。

## 包结构
- `com.yuanyuan.chat.api`：对外接口（`@NamedInterface("api")`）。`ChatError`（CHAT_ 前缀，中英文提示在 common-core i18n 资源）
- `domain` / `application` / `infrastructure`：随步 3 加入

## 关键规则
- 不依赖 b2b（询盘、商机由 b2b 依赖 chat 的事件与接口），也不依赖 channel-open：建会话的人机验证由 web-b2b 先调 `b2b.api`。
- 消息原文、译文、联系方式一律 `SecretCipher` 密文落库；日志、事件、指标不出现明文。
- 开关 `chat.enabled`、`chat.ai`、`chat.translate` 默认关；参数 `chat.*` 与 `agent.ai.role-budget.b2b-chat`（迁移 V202612229460）。
- 权限 `chat:agent`（坐席）、`chat:manage`（敏感）；审计前缀 `chat:` 留存 1 年。

## 依赖的模块
目标：agent、notification、user、config 的 api 包；`allowedDependencies` 现为空，随代码加入。

## 归属的表
暂无（步 3 建表时登记 `db/table-owners.yml`）。
