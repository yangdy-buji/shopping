# payment — 支付

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
支付。详见设计分页：08-支付。

## 包结构
- `com.yuanyuan.payment.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.payment` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.payment.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 2 切片 0 契约（实现随切片 3）。设计：08-支付“服务接口（Java）”“领域事件（Java）”“关键流程”；专题 01-系统交互 §4.2、§4.3、§5；`docs/design-changes/iteration-2.md` #18、#21。
- `PaymentApi`（调用方：交易 CheckoutApplicationService、web-buyer 结果页；二期售后）：
  - `startPayment`：验签 `PayableToken`（common.paytoken），金额只取令牌；payDeadline 读时判定；同一父单一张支付单
  - `preparePaymentMethod`：失败计数 / 人机验证 → inspect 确认令牌，返回支付方式身份哈希，不扣款
  - `confirmPayment`：验签 `RiskTicket`，BLOCK 置 FAILED(RISK_BLOCKED)，ALLOW 用 ConfirmationToken 确认（3DS 返回 CLIENT_SECRET）
  - `queryByParentOrder`、`tryClose`（CLOSABLE / PAYING，交易关单前调用）、`refund` / `queryRefund`（幂等键 (bizType, bizNo)）
- 枚举：`PaymentMethodType`、`TxnStatus`、`FailReason`、`PayOrderStatus`、`CloseOutcome`、`RefundBizType`、`RefundMethod`、`RefundStatus`（与 channel-payment 同名枚举各自定义：交易与 web-buyer 不能接触渠道类型）
- `PaymentError`（PAY_）
- 事件（shop-events `events.payment`）：`PaySucceeded`、`PayFailed`、`PayFlowRecorded`、`RefundSucceeded`、`RefundFailed`；拒付类（DisputeOpened / DisputeClosed / EarlyFraudWarningReceived）随迭代 3
- 订阅：`ChannelPaymentEvent`（推进尝试与支付单）；交易 `OrderClosed`（兜底关闭）、`PaidAfterClosed`（按该笔交易全额退款）
- 后续：offSessionCharge、FundTransferApi、SavedMethodApi、PaymentAdminApi

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、channel-payment。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: payment）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
