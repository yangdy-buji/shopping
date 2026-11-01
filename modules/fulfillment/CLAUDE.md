# fulfillment — 履约

> 规格以设计文档为准：`docs/design/01-总纲/11-履约与物流.md`。迭代 2 切片 1 实现运费模板与预计送达（变更 iteration-2 #15、#47、#49）。

## 职责
履约。详见设计分页：11-履约与物流。

## 包结构
- `com.yuanyuan.fulfillment.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.fulfillment` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.fulfillment.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问
  - `domain`：`FreightCalculator`（规则匹配 STATE 优先 ALL、FIXED / BY_WEIGHT / BY_QUANTITY 首续计费，续重向上取整）、`DeliveryCalendar`（截单、备货工作日、在途工作日、承运商假日）
  - `application`：`FulfillmentService`（FulfillmentApi）、`SellerFulfillmentService`（SellerFulfillmentApi）、`FreightTemplates`（模板解析：offer 指定 → 停用或不匹配时用卖家该配送方默认模板）
  - `infrastructure`：freight_template / freight_template_rule 行与 Mapper、`TransitMapper`（transit_time、carrier_holiday）

## 对外 api
迭代 2 切片 0 契约（实现随切片 1）。设计：11-履约与物流“服务接口（Java）”“交互校验补充：预计送达”、表 freight_template / freight_template_rule；专题 04-价格与金额一致性 §4.3（运费按“卖家 + 配送方式”汇总、按重量分摊到子单）；`docs/design-changes/iteration-2.md` #15。
- `FulfillmentApi`（调用方：交易）：
  - `calculateFreight(List<FreightQuery>)`：纯计算；每个“卖家 + 配送方 + 配送方式”一个 query，按 queryKey 回填（顺序同入参）；query 内各行按模板分组计费后相加；州为空时经 `ShippingZoneQueryApi.stateOfZip` 推导；不在配送范围或没有模板 deliverable = false（undeliverableReason 为英文提示）；weightOz 为空时用 weightLb × 16
  - `estimateDelivery`：按库存返回的仓（截单、备货天数、时区）与“服务级别 × 运费分区”时效（分区经 `ShippingZoneQueryApi.zone`）算日期，多仓各取最晚
- `SellerFulfillmentApi`（调用方：web-admin；listing 只读）：`saveFreightTemplate`（新建或按 version 修改，规则整体替换；每个服务级别恰一条 ALL 规则；每个卖家 + 配送方第一个模板自动默认，默认模板不能取消默认）、`listFreightTemplates`（含停用）、`disableFreightTemplate`（幂等；默认模板不可停用）；`FreightTemplateDto` 追加 deliveryBy（PLATFORM / SELLER）
- `FulfillmentError`（FUL_）
- 后续：fulfill / updateReceiver / 售后协作（迭代 3，订阅 OrderPaid 建履约单）、发货中心与商家配送（迭代 3）、ServiceAppointmentApi（服务类商品）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、inventory、channel-logistics。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
freight_template（含 delivery_by）、freight_template_rule、transit_time、carrier_holiday（`db/table-owners.yml`；迁移 V202611191802 预置时效、2026–2027 联邦假日与 seller 1 平台配送默认模板）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
