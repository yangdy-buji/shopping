# fulfillment — 履约

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
履约。详见设计分页：11-履约与物流。

## 包结构
- `com.yuanyuan.fulfillment.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.fulfillment` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.fulfillment.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 2 切片 0 契约（实现随切片 1）。设计：11-履约与物流“服务接口（Java）”“交互校验补充：预计送达”、表 freight_template / freight_template_rule；专题 04-价格与金额一致性 §4.3（运费按“卖家 + 配送方式”汇总、按重量分摊到子单）；`docs/design-changes/iteration-2.md` #15。
- `FulfillmentApi`（调用方：交易）：
  - `calculateFreight(List<FreightQuery>)`：纯计算；每个“卖家 + 配送方 + 配送方式”一个 query，按 queryKey 回填；不在配送范围 deliverable = false
  - `estimateDelivery`：按库存返回的仓（截单、备货天数、时区）算预计送达
- `SellerFulfillmentApi`（调用方：web-admin；listing 只读）：`saveFreightTemplate`、`listFreightTemplates`、`disableFreightTemplate`
- `FulfillmentError`（FUL_）
- 后续：fulfill / updateReceiver / 售后协作（迭代 3，订阅 OrderPaid 建履约单）、发货中心与商家配送（迭代 3）、ServiceAppointmentApi（服务类商品）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、inventory、channel-logistics。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: fulfillment）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
