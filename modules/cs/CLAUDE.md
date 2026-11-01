# cs — 客服

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
客服。详见设计分页：13-客服（咨询、投诉与纠纷）。

## 包结构
- `com.yuanyuan.cs.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.cs` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.cs.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 3 切片 0 契约（实现随切片 5）。设计：13-客服 §2–§5；用户决定 #3（通用适配）；`docs/design-changes/iteration-3.md` #19、#20、#30、#32。
- `BuyerCaseApi`（web-buyer）：`createComplaint`、`createInquiry`、`listMyCases`、`caseDetail`、`addReply`、`withdraw`、`rate`、`switchCompensationToManual`、`myCompensations`
- `OpsCaseApi`（web-admin）：工单 `queue` / `detail` / `assign` / `transfer` / `addNote` / `changeStatus` / `resolve` / `reopen`；投诉与举报 `ruleComplaint` / `reviewNotice` / `takedown` / `recordCounterNotice` / `restoreOrUphold`；赔付 `createCompensation` / `approveCompensation`（approverMaxLevel）/ `registerPayout` / `getCompensation` / `listCompensations`；配置 `saveQueue` / `saveSlaPolicy` / `saveApprovalRules`
- `CsSidebarApi`（web-admin）：`lookupForTool`（经 channel-open 验签）、`lookupByCase`——只返回工单上下文；订单 / 物流 / 售后摘要由 web-admin 聚合并脱敏
- `CompensationApi`（售后，二期裁决用）：`createFromArbitration`；`CsCaseInternalApi`（售后）：`openSystemCase`
- `CsIntegrationApi`：`onTicketEvent`（cs 监听 ChannelTicketEvent 后调用，返回工单号）
- 共享 record：`CaseSummaryView`、`CaseDetailView`、`CaseEventView`、`ComplaintView`、`NoticeView`、`CompensationView`、`CreateCompensationCommand`、`CounterNoticeInput`（toString 掩码）
- 枚举：`CaseType`、`CaseChannel`、`RequesterType`、`Priority`、`CaseStatus`、`ComplaintTarget`、`Ruling`、`DispositionType`、`NoticeStage`、`CompensationSource`、`CompensationType`、`CompensationBearer`、`PayoutMethod`、`CompensationStatus`
- `CsError`（CS_）
- 事件（shop-events `events.cs`）：`CaseCreated`、`CaseResolved`、`ComplaintRuled`（`Disposition`）、`CompensationApproved`、`CompensationPaid`
- 订阅（设计）：ChannelTicketEvent（channel-open）、AftersaleStatusChanged（二期 DISPUTE_LINK）、ShipmentDelayed（服务承诺赔付，一期关闭）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、trade、fulfillment、user、product、promotion、channel-open（外部客服工具，设计变更 C2）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: cs）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
