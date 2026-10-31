# shop-common — 公共库

> 规格：总纲 §11“表结构与接口的通用约定”；API 与鉴权规范 §3–§5；非功能与安全基线 §5。

## 职责
各模块共用的值对象与基础设施组件。不属于任何 Modulith 模块，不含业务规则。

## 内容
- `com.yuanyuan.common`：`Money`、`Quantity`、`PageQuery` / `PageResult`、`CursorQuery` / `CursorPage`、`DomainEvent`、`BizException`、`ErrorCode` / `ErrorCategory` / `ErrorCodePrefix` / `CommonError`
- `common.pii`：`PiiMasker`、`@Pii` + `PiiRedactor`、`PiiLogValueMasker`（logback JSON 编码器掩码）
- `common.idempotency`：`IdempotencyStore`（Redis，Idempotency-Key 入口幂等）
- `common.event`：`ConsumedEventGuard`（监听器按 eventId 幂等，consumed_event 表）
- `common.config`：`SysConfig`、`FeatureFlags` 接口（实现在 platform-config）
- `common.job`：`JobHeartbeat`（定时任务心跳指标）
- `common.web`：`ErrorBody`、`GlobalExceptionHandler`

## 归属的表
`consumed_event`（infra，见 `db/table-owners.yml`）。

## 规则
- 新增错误码前缀须先在设计文档登记，再加到 `ErrorCodePrefix`。
- PII 掩码有防回退测试（`PiiMaskerTest`、`PiiLogValueMaskerTest`），只能加用例，不能删。
- 不在这里放任何模块的业务代码或 DTO。
