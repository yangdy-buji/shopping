# shop-common — 公共库

> 规格：总纲 §11“表结构与接口的通用约定”；API 与鉴权规范 §3–§5；非功能与安全基线 §5。

## 职责
各模块共用的、依赖 Spring 的基础设施组件。不属于任何 Modulith 模块，不含业务规则。
纯 Java 的值对象与接口（Money、Quantity、错误码、分页、DomainEvent、PiiMasker、SysConfig 等）在 shop-common-core，本模块依赖并传递它。

## 内容
- `common.pii`：`PiiLogValueMasker`（logback JSON 编码器掩码）
- `common.idempotency`：`RedisIdempotencyStore`（Idempotency-Key 入口幂等）
- `common.event`：`ConsumedEventGuard`（监听器按 eventId 幂等，consumed_event 表）
- `common.job`：`JobHeartbeat`（定时任务心跳指标）
- `common.web`：`ErrorBody`、`GlobalExceptionHandler`
- `common.web.auth`：会话主体 `SessionPrincipal`、`Auth`（读会话）、`SessionLogin`（登录时轮换会话 id、写主体索引）、注解 `@RequirePermission` / `@StaffOnly` / `@BuyerOnly` / `@PublicEndpoint`、`AccessInterceptor`（/api/admin 默认拒绝、绝对过期）、`CsrfFilter`（双提交令牌）
- `common.crypto`：`AesGcmSecretCipher`、`SecurityKeys`（`shop.security.data-key` / `hmac-key`，懒加载，只有用到的模块要求配置）
- `CommonConfiguration`：自动装配以上组件

## 归属的表
`consumed_event`（infra，见 `db/table-owners.yml`）。

## 规则
- 新增错误码前缀须先在设计文档登记，再加到 `ErrorCodePrefix`。
- PII 掩码有防回退测试（common-core 的 `PiiMaskerTest`、本模块的 `PiiLogValueMaskerTest`），只能加用例，不能删。
- 不在这里放任何模块的业务代码或 DTO。
