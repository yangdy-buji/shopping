# settlement — 资金与结算

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
资金与结算。详见设计分页：09-资金与结算。

## 包结构
- `com.yuanyuan.settlement.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.settlement` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.settlement.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 2 切片 0 契约（实现随切片 3：账本最小版，决定 #3 只记付款时的合同负债）。设计：09-资金与结算 §5 复式记账、§6 ledger_journal / ledger_posting、§7、§9-5。
- 记账由事件驱动，无同步写接口：
  - `PayFlowRecorded`（现金侧）：COLLECT 借 PLATFORM_CLEARING:{provider} / 贷 BUYER_RECEIPT_SUSPENSE；FEE 借 CHANNEL_FEE / 贷 PLATFORM_CLEARING；REFUND 借 REFUND_SUSPENSE / 贷 PLATFORM_CLEARING
  - `OrderPaid`（业务侧，按子单，自营）：借 BUYER_RECEIPT_SUSPENSE（实付）/ 贷 SALES_TAX_PAYABLE（税与州规定费用）、DEFERRED_REVENUE（商品与运费扣除全部优惠后的净额）；金额来自事件的 details，不反查交易
  - 凭证以来源 eventId 幂等（uk_source_event），只追加不修改；关单后到账的收款与退款只经过待匹配科目
- `LedgerQueryApi`（调用方：web-admin；只读。report 导出需要的调用方向待确认，变更 #31）：`journalsByBiz`、`balances(asOf, accountPrefix)`、`dailySummary(businessDay)`
- `SettlementError`（SETTLE_）
- 本迭代无对外事件；发货转收入（OrderShipped）、退款拆分、拒付、面单费、CompensationPaid 随迭代 3；结算单、转账、佣金为二期

## 实现（迭代 2 切片 3）
- `domain.PostingRules`（纯函数记账规则）、`Journal`（去 0 分录 + 借贷平衡校验）、`Posting`（负数金额反向记）
- `application.LedgerService`：订阅 PayFlowRecorded / OrderPaid 写 ledger_journal（uk_source_event 幂等）与 ledger_posting；实现 LedgerQueryApi（业务日按 America/Los_Angeles）
- 凭证口径：收款 PAY / 父单号，OrderPaid PAY / 子单号，退款 REFUND / 退款单号；赔付券不冲减合同负债（变更 #69）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、payment。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: settlement）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
