# inventory — 库存

> 规格以设计文档为准：`docs/design/01-总纲/04-库存与仓储.md`；专题 05-废单与资源补偿（空回滚 / 防悬挂）、10-交易状态机与钱货一致性、14-防恶意占库存与限购（lowStock、lockedByUnpaid）。

## 职责
按 offer + 仓维护可售（available）、预占（locked）、已扣减未出库（committed）、残次（defective）与安全库存，保证不超卖、每次变动有流水；仓库主数据与选仓。服务类 offer 不建库存行。
多仓（迭代 2 切片 1）：选仓走规则链（资格过滤 → 按 sourcing_rule_config 顺序的比较规则 → 平台仓优先 → 编码），无仓整单则拆仓（同卖家最多 maxPackages 个仓）；只有一个候选仓时即迭代 1 单仓行为。默认仓（warehouse.is_default = 1，迁移预置 seller 1 的 OAK1）用于 OfferChanged 建 0 库存行；其他仓在第一次入库确认时建行。设计变更 iteration-2 #40–#46。

## 包结构
- `api`：`StockQueryApi`、`StockApi`、`StockManageApi`、`WarehouseAdminApi`、`ShippingZoneQueryApi`、`InventoryError`（INV_）、`StockShortageException`
- `domain`：`StockLevels`（可分配、有货、低库存、盘点判定）、`StockDelta`（各操作的数量增量）、`AdjustmentType`、`AllocationStatus`、`RuleChainSourcing`（纯计算的选仓规则链：单候选、规则筛选、拆仓、赠品同仓优先、安全库存兜底）、`SourcingRuleCode`、`ServiceAreas`（配送区域判定）、`ZoneEstimator`（分区的距离退化）
- `application`：`StockLedger`（**唯一的数量变更路径**：条件更新 → 按行写 stock_log → 维护 in_stock → 发事件）、`SourcingEngine`（选仓数据准备：仓库级资格过滤、按 (offer, 仓) 升序加锁、分区、截单、销量、规则链配置）、`StockOrderService`（StockApi）、`PreviewCache`（预演 5 分钟缓存）、`StockManageService`、`StockQueryService`、`WarehouseAdminService`（仓库维护、规则链、模拟、选仓日志）、`ShippingZoneService`（ShippingZoneQueryApi）、`OfferStockListener`、`TombstonePurgeJob`、`StockVelocityJob`（worker）
- `infrastructure`：MyBatis-Plus 行对象与 Mapper（条件 SQL 用注解）
- 事件在 shop-events `com.yuanyuan.events.inventory`

## 对外 api
- `StockQueryApi.batchGetStock(offerIds)`：按 offer 汇总各仓；inStock = 任一启用仓 available − safety_stock > 0；无库存行的 offer 不返回
- `StockApi`（与调用方同一事务，REQUIRED）：
  - `sourceAndLock`：幂等键 parentOrderNo（重放从 order_allocation + sourcing_log.result 还原，含 giftShortages）；有未过期 tombstone 抛 INV_ORDER_ABORTED；SERVICE 行 INV_SERVICE_NOT_STOCKED；主商品不足抛 `StockShortageException`（details.lines）；只缺赠品返回 onlyGiftShort；lowStock = 锁后可售低于阈值
  - `previewSourcing`（只读，不记日志）、两者的 `fixedWarehouseId` 非空时只在该发货点分配、不换仓，预演不走缓存（到店自提，cn-#144）、`unlock`（只释放 LOCKED；整父单或从未锁定时写 tombstone 7 天）、`getLockByOrder`（NONE / LOCKED / RELEASED / CONFIRMED）
  - `deduct`（幂等键 orderNo；全部 RELEASED / REALLOCATED 抛 INV_ALLOCATION_STATE）、`ship`（幂等键 deliveryNo + itemId，可分多次出库）、`restore`（分配仍有未出库数量 → 释放 committed；否则退货入仓 available / defective + n，目标仓无行先建；从未出库的分配拒绝 INV_ALLOCATION_STATE）、`deductForReship`（规则链选仓，幂等键 aftersaleNo）、`getAllocations`、`lockedByUnpaid`
- `StockManageApi`（目标仓无该 offer 的行而其他仓有时，确认调整单先建 0 库存行）：`listStock`（keyword 只匹配 offerId / productId 数字；offerIds 供接口层按商品搜索后传入）、`submitAdjustment`（DRAFT，幂等键 (sellerId, requestId)）、`confirmAdjustment` / `cancelAdjustment`（带 sellerId）、`listAdjustments`、`setSafetyStock`、`listLogs`
- `WarehouseAdminApi.listWarehouses`
- 迭代 2 切片 1（设计：04-库存与仓储“选仓（订单寻源）”“服务接口”；变更 #14、#16、#40–#46）：
  - `sourceAndLock` / `previewSourcing` / `deductForReship` 走规则链；previewSourcing 结果进程内缓存 5 分钟（键：卖家 + zip3 + 全部行），州由 zip3_region 推导；sourcing_log 记候选、排除原因、规则轨迹、结果、split、fallback_used（重放还原 split / lowStock / giftShortages）
  - `StockApi.reallocate`：幂等键 requestId（REALLOCATE_IN 流水），LOCKED 新仓预占 / DEDUCTED 新仓直接扣减，部分改派记原分配 released_quantity，发 `AllocationReallocated`
  - `WarehouseAdminApi`：`createWarehouse`（幂等键 (sellerId, code)，同编码不同内容 INV_WAREHOUSE_CODE_DUPLICATE；每个运营方第一个仓自动为默认）、`updateWarehouse`（expectedVersion；默认仓不能取消默认）、`changeStatus`（默认仓不可停用）、`replaceServiceAreas`、`replaceServiceCapabilities`、`listServiceCapabilities`、`getRuleChain`、`saveRuleChain`（与设置共用 sourcing_setting.version）、`simulate`（单笔或历史批量）、`sourcingLogs`
  - `ShippingZoneQueryApi`：`zone(originZip, destZip)`（shipping_zone 优先，查不到按州中心点距离退化）、`stateOfZip`；履约调用
  - 契约测试 `ContractCoverageTest`：实现类覆盖全部 default 方法
- 事件：`StockChanged`（offer 级“有货 ⇄ 无货”切换时，含安全库存变化）、`StockLow`（可售从不低于阈值变为低于阈值时；阈值 = 行上 low_stock_threshold，否则 sourcing_setting 默认 10）、`AllocationReallocated`（迭代 2，改派）
- 订阅：`OfferChanged` 的 GOODS 且 productId 非空的 CREATED、或 PRODUCT_BOUND → 默认仓建 0 库存行 + INIT 流水（`ConsumedEventGuard` 消费者 `inventory.initStock`，按 offer_id + warehouse_id 幂等；无默认仓记告警跳过）；DELETED → `stock.offer_deleted = 1`，后台列表与待办不再显示（变更 iteration-5 #1054）

## 关键规则
- 防超卖：涉及的行先 `SELECT … FOR UPDATE`（按 offer_id、warehouse_id 升序），再条件更新 `WHERE version = ? AND 各数量变更后 >= 0`，影响 0 行即冲突；同一 offer 多行汇总一次更新，流水按行记（唯一键 biz_type + biz_no + item_id + warehouse_id）
- 幂等先查（分配、流水、墓碑、调整单 requestId），唯一键只做最后防线；不在本模块事务方法内吞唯一键冲突（会把调用方事务标记为只回滚）
- biz_no：LOCK / UNLOCK 为父单号，DEDUCT 为订单号，SHIP 为 ShipCommand.deliveryNo（履约实际传包裹号，一个包裹一次出库），RESTORE / RESHIP_DEDUCT 为售后单号，调整类为调整单号，INIT 为 offerId
- stock_log.unit_cost：INBOUND 记采购单价；SHIP、RESHIP_DEDUCT 与残次处置记 offer_cost 移动加权均价
- 调整单：INBOUND（须单价，更新 offer_cost 移动加权）与 DAMAGE（可售转残次）流水记 ADJUST；STOCKTAKE 可售 = 实盘 − 预占 − 已扣减未出库；处置类只减残次；数量只允许整数

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`）：config（只读）。不调用商品（sellerSku、标题由 web-admin 补充）。监听 OfferChanged 只依赖 shop-events。

## 归属的表
warehouse、warehouse_service_area、warehouse_carrier、warehouse_service_capability、warehouse_return_rule、shipping_zone、stock、stock_log、stock_adjustment、stock_adjustment_item、offer_cost、order_allocation、stock_lock_tombstone、sourcing_rule_config、sourcing_setting、sourcing_log、stock_velocity、zip3_region（`db/table-owners.yml`）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
- 不监听交易、售后事件改数量；数量只经本模块 api 变更

## 迭代 4 上线前收尾 B（拒付收尾，变更 iteration-4 #130）
- `StockApi.releaseUnshipped(bizNo, orderNo)`（default，`StockOrderService` 实现）：子单全部 DEDUCTED 分配的剩余 committed 释放回 available（流水 RESTORE、原因 DISPUTE_LOST，幂等键 (RESTORE, bizNo, itemId, warehouseId)），分配转 RELEASED（有出库的转 SHIPPED）；调用方：交易（拒付败诉取消子单，不经售后）

## 全面 review（2026-11-02，分支 refactor/review-fulfillment）
- `StockOrderService`（StockApi 实现，事务边界仍在这里）拆出协作类（均不加事务注解，随调用方事务）：`Allocations`（分配行新建 / 按父单读取 / 状态迁移 / 视图、加锁读库存行、`StockKey` / `byStockRow` 统一按 (offer, 仓) 升序分组、`applyPlan` 选仓计划落库）、`SourcingLogWriter`（选仓日志与重放还原）、`StockReallocator`（改派）、`StockReturns`（restore / releaseUnshipped / deductForReship）
- `releaseUnshipped` 修复：按 (offer, 仓) 升序加锁；同一 (item, 仓) 的原单与补发分配汇总成一条 RESTORE 流水（原先第二条被幂等检查跳过、committed 不释放）
- domain 枚举 `LineItemType`（GOODS / GIFT / SERVICE）、`WarehouseStatus`（ACTIVE / SUSPENDED / CLOSED）；库与契约仍为字符串
- Mapper 多行 SQL 改文本块
- `SourcingSimulator`：选仓模拟与选仓日志查询（从 `WarehouseAdminService` 拆出，委托保留只读事务）；`SourcingEngine.run`、`RuleChainSourcing.run`（`allocateGifts`）、`StockReallocator.reallocate`、`StockReturns.deductForReship` 拆为私有方法

## 交易缺陷修复（2026-11-03，变更 iteration-4 #280）
- `PreviewCache` 键保留请求行顺序（不再排序）：`PreviewSourcingResult.allocations` 与请求行按位置对应，交易按位置把预演仓对应回计价行（含赠品行）；测试 `application/PreviewCacheTest`

## 选仓预演缓存失效（2026-11-03，变更 iteration-4 #295）
- `StockApi.evictPreview(sellerId, offerIds)`（default 空实现，`StockOrderService` 覆盖）→ `PreviewCache.evict`：清掉该卖家含任一 offer（行或赠品主商品）的条目；交易在换仓回滚后调用。只清本实例（进程内缓存，多实例最多陈旧 5 分钟）。测试 `application/PreviewCacheTest`

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #386）
- `InventoryTodoCounts`（common `TodoCountApi`）：STOCK_LOW（启用仓可分配量 ≤ 预警阈值）。库存每日对账在 report 只读例外（#383），本模块不改

## 一期收尾 · 切片 T（2026-11-03，变更 iteration-4 #333、#338）
- 选仓预演缓存跨实例失效：`evictPreview` 本实例先清，再经 common `LocalCacheInvalidation` 广播（频道 shop:cache-evict:inventory.preview，负载“卖家:offer,…”）；`PreviewCache` 构造时订阅。测试 `PreviewCacheTest#broadcastEvictsOtherInstances`
- `StockQueryApi.averageCosts(offerIds)`（default 空实现，`StockQueryService` 读 offer_cost 移动加权均价）：商品价格护栏读成本

## 用户决定落地 · 切片 D（2026-11-03，自营 COGS，变更 iteration-4 #400、#401）
- `StockApi.shippedCosts(deliveryNo)`（default，`StockOrderService` 覆盖，只读）：按 SHIP 流水返回 (订单行, offer, 仓, 数量, 流水 unit_cost, 成本 Money)；履约出库同一事务读取带进 PackageShipped。成本取流水上记下的出库时均价，不重算
- `restore` 退货入仓（已出库）分支：RESTORE / RESTORE_DEFECTIVE 流水 unit_cost = 该订单行历次 SHIP 流水数量加权成本（`StockLogMapper.shippedUnitCost`，索引 idx_item_type，V202612222501），并发 `ReturnRestocked`（shop-events `events.inventory`，bizNo = 售后单号，含 resellable 与原出库成本）；未发货仅退款不发。结算据此冲回 COGS
- 待办 STOCK_COST_MISSING（`InventoryTodoCounts`）：有在库数量但没有 offer_cost 的 offer 数（这些 offer 出库按 0 记 COGS）
- 退货回可售不重算 offer_cost 均价（#401；已由切片 D2 #406 取代，见下节）

## 用户决定落地 · 切片 D2（2026-11-03，库存账务补齐，变更 iteration-4 #403–#406）
- 永续盘存：`application/StockValuation`（不开事务）维护 offer_cost（`receive` 在数量变更前按单价重算移动加权，首次定价返回已在库的无成本数量）并发 `StockValueChanged`（shop-events `events.inventory`；行 = offer、仓、reason、在库数量变化、单价、带符号金额）；纯函数 `domain/MovingAverageCost`
- `confirmAdjustment`：INBOUND / OPENING 按单价（PURCHASE / OPENING，首次定价另有 COST_ADOPTION）；ADJUST / STOCKTAKE 按可售增量 × 均价（COUNT）；DAMAGE 按 − 数量 × 均价（残次零账面）；残次处置不计价；ADJUST / STOCKTAKE / DAMAGE 流水 unit_cost 改记均价；事件在确认成功后发（随确认幂等）
- 期初库存：`AdjustmentType.OPENING`（数量可为 0，须单价）只能经 `StockManageApi.recordOpeningBalance`（建单并当场确认，每仓一次，requestId `OPENING:{仓 id}`，重复 `INV_ADJUSTMENT_STATE.openingAlreadyRecorded`）；`listOpeningBalances`；普通 submitAdjustment 拒绝 OPENING（`INV_QUANTITY_INVALID.openingViaDedicatedEntry`）
- 可售退货：`StockReturns.restore` 在数量变更前按原出库成本参与均价重算（取代 #401④）；原出库无成本时按当前均价补记 COST_ADOPTION（source = RETURN）；残次退货不计价
- 测试 `domain/MovingAverageCostTest`、`domain/InventoryDomainTest`（OPENING）；app `InventoryFlowIntegrationTest` Order 8

## 波次 1 遗留修复 W1F（变更 iteration-5 #183）
- 期初库存接口权限由 inventory:adjust 改为独立敏感权限 inventory:opening-balance（授给财务，web-admin 判定），模块内逻辑不变

## 迭代 6 切片 6A（变更 iteration-5 #123）
- `StockApi.PreviewLine.requiredServiceType`（3 参构造器保留）：选仓预演与 sourceAndLock 带同一服务方到仓提货条件，`PreviewCache` 的键含服务类型

## 供应链 S1 供应商虚拟仓（2026-11-17，设计变更 platform-spi #300–#305）
- 仓类型 `domain/WarehouseType`（SELF_OPERATED / THIRD_PARTY / SELLER_SITE / SUPPLIER，库与契约仍为字符串）。SUPPLIER 建仓受开关 `inventory.supplier-warehouse`（默认关）控制，运营方须 PLATFORM、不能默认、类型不能改为或改出 SUPPLIER；缺省优先级 500 由 web-admin 取 `WarehouseAdminApi.SUPPLIER_DEFAULT_PRIORITY`
- `StockManageApi.syncSupplierAvailable`（`application/SupplierStockSync`，公式 `domain/SupplierAvailability`）：只给 SUPPLIER 仓；幂等键 requestId（SUPPLIER_SYNC 流水）；观测时间早于 `stock.ext_synced_at` 忽略；数量变化经 `StockLedger` 记 SUPPLIER_SYNC 流水；安全水位默认 sys_config `inventory.supplier.safety-default` / `safety-ratio`。调用方是供应链（S3，同步调用；本模块仍不订阅供应链事件）
- 虚拟仓不记库存价值：`StockMapper.onHand` 排除；SHIP / RESHIP_DEDUCT 的 unit_cost 取 `InventoryMiscMapper.issueCost`（虚拟仓为空）；`StockValuation.publish` 去掉虚拟仓行；STOCK_COST_MISSING 不统计
- 调整单（全部类型）与期初拒绝虚拟仓 `INV_SUPPLIER_WAREHOUSE_MANUAL`；`restore` 退货入仓（已出库）到虚拟仓拒绝 `INV_SUPPLIER_WAREHOUSE_RESTORE`，未发货仅退款照常
- `StockApi.WarehouseBrief.type`（保留 7 参构造器）：交易落单据此解析业务身份（SUPPLIER → dropship.self.vsmall.2c）
- 测试 `domain/SupplierAvailabilityTest`；app `SupplierWarehouseIntegrationTest`

## 平台 SPI 计划 A9（变更 platform-spi #71、#73）
- `StockApi.RestoreCommand`、`ReallocateCommand` 末尾加 `bizCode`（子单 / 原子单业务身份，由调用方带入：售后 RefundFlow 传售后单上的 biz_code，web-admin 改派按订单号经交易 `OrderBizCodeQueryApi` 取）；只有规范构造器，null → 空串。库存只依赖 config，不调交易
- ReturnRestocked、AllocationReallocated 取命令里的 bizCode；StockChanged、StockLow、StockValueChanged 与订单无关，传 `BizCoded.NONE`

## 平台 SPI S11：直发退货计价（2026-11-24，变更 platform-spi #922、#923）
- `application/DropshipCostListener` 订阅 `SupplierCostIncurred`（库存第二个订阅的事件），按 (delivery_no, item_id) 写 `dropship_item_cost`（V202612229440，货款单价；occurred_at 较新者覆盖），不依赖供应链模块
- `StockReturns.restore` 退货入仓：先取 `shippedUnitCost`（自有库存出库成本），没有再取 `InventoryMiscMapper.dropshipUnitCost`；`ReturnRestocked.costSource` 标明来源。虚拟仓自身仍不记库存价值、SHIP 流水与 PackageShipped 仍无成本
- 测试 `application/DropshipCostListenerTest`；app `DropshipFulfillmentIntegrationTest` Order 12

## 中国站 C3-3c（按省份选仓，变更 cn-#35）
- 规则 `NEAREST_PROVINCE`：表 `warehouse_province_transit`（V202612229700）按收货区划代码前两位查各仓时效，取最小（参数 dayTolerance 0–10）；没有数据时 `RuleChainSourcing.apply` 返回 null，不收窄、不记轨迹。
- `SourcingRuleCode.DEFAULT_ORDER` 固定为美国站五条，`defaultOrder()` 在中国站返回 `CN_DEFAULT_ORDER`；`SourcingSiteApi.alignToCountry`（`WarehouseAdminService` 实现）供 site-init 把规则加入自营规则链。
- `ShipToDto`、`PreviewSourcingQuery`、`SourcingEngine.Input` 末尾追加区划代码（旧构造器保留）；`PreviewCache.key` 有区划代码时加省份。

## 后台验收 2026-12-18 D2（库存预警口径统一，用户同意）
- `application/LowStockAlert`：工作台待办 STOCK_LOW 与库存列表“只看低库存”共用一套 SQL 条件——可分配量（可售 − 安全库存）≤ 阈值（行上 low_stock_threshold，否则默认），只算启用仓，排除从未入过库的行（四个数量为 0 且除 INIT 外没有流水）；待办按 offer 去重计数，列表按行。列表行的 `lowStock` 用 `StockLevels.needsRestock`（同口径）。选仓 lowStock 与 StockLow 事件仍按 `isLow`（可售低于阈值），不变
- 测试 `domain/InventoryDomainTest`（needsRestock）；app `InventoryFlowIntegrationTest` Order 4 末尾（从未入库的 0 库存行不算）

## 第三方商家的发货仓（变更 iteration-5 #1066）
- `WarehouseMapper.findDefault` 平台仓优先：第三方商家也会建仓，不能让它的仓成为自营的缺省仓
