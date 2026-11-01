# inventory — 库存

> 规格以设计文档为准：`docs/design/01-总纲/04-库存与仓储.md`；专题 05-废单与资源补偿（空回滚 / 防悬挂）、10-交易状态机与钱货一致性、14-防恶意占库存与限购（lowStock、lockedByUnpaid）。

## 职责
按 offer + 仓维护可售（available）、预占（locked）、已扣减未出库（committed）、残次（defective）与安全库存，保证不超卖、每次变动有流水；仓库主数据与选仓。服务类 offer 不建库存行。
一期单仓（迭代 1）：选仓只走“只有一个候选仓”——商家的 PLATFORM 默认仓（warehouse.is_default = 1，迁移预置 seller 1 的 OAK1）；选仓规则链、服务区域、服务能力、承运商、运费分区等表已按设计建好，逻辑随迭代 2 多仓拆单启用。

## 包结构
- `api`：`StockQueryApi`、`StockApi`、`StockManageApi`、`WarehouseAdminApi`、`InventoryError`（INV_）、`StockShortageException`
- `domain`：`StockLevels`（可分配、有货、低库存、盘点判定）、`StockDelta`（各操作的数量增量）、`AdjustmentType`、`AllocationStatus`、`SingleWarehouseSourcing`（单仓选仓：先 GOODS 后 GIFT）
- `application`：`StockLedger`（**唯一的数量变更路径**：条件更新 → 按行写 stock_log → 维护 in_stock → 发事件）、`StockOrderService`（StockApi）、`StockManageService`、`StockQueryService`、`WarehouseAdminService`、`OfferStockListener`、`TombstonePurgeJob`（worker）
- `infrastructure`：MyBatis-Plus 行对象与 Mapper（条件 SQL 用注解）
- 事件在 shop-events `com.yuanyuan.events.inventory`

## 对外 api
- `StockQueryApi.batchGetStock(offerIds)`：按 offer 汇总各仓；inStock = 任一启用仓 available − safety_stock > 0；无库存行的 offer 不返回
- `StockApi`（与调用方同一事务，REQUIRED）：
  - `sourceAndLock`：幂等键 parentOrderNo（重放从 order_allocation + sourcing_log.result 还原，含 giftShortages）；有未过期 tombstone 抛 INV_ORDER_ABORTED；SERVICE 行 INV_SERVICE_NOT_STOCKED；主商品不足抛 `StockShortageException`（details.lines）；只缺赠品返回 onlyGiftShort；lowStock = 锁后可售低于阈值
  - `previewSourcing`（只读，不记日志）、`unlock`（只释放 LOCKED；整父单或从未锁定时写 tombstone 7 天）、`getLockByOrder`（NONE / LOCKED / RELEASED / CONFIRMED）
  - `deduct`（幂等键 orderNo；全部 RELEASED 抛 INV_ALLOCATION_STATE）、`ship`（幂等键 deliveryNo + itemId，可分多次出库）、`restore`（分配仍有未出库数量 → 释放 committed；否则退货入仓 available / defective + n，目标仓无行先建；从未出库的分配拒绝 INV_ALLOCATION_STATE）、`deductForReship`（默认仓，幂等键 aftersaleNo）、`getAllocations`、`lockedByUnpaid`
- `StockManageApi`：`listStock`（keyword 只匹配 offerId / productId 数字；offerIds 供接口层按商品搜索后传入）、`submitAdjustment`（DRAFT，幂等键 (sellerId, requestId)）、`confirmAdjustment` / `cancelAdjustment`（带 sellerId）、`listAdjustments`、`setSafetyStock`、`listLogs`
- `WarehouseAdminApi.listWarehouses`
- 迭代 2 切片 0 契约（default 方法抛 UnsupportedOperationException，切片 1 覆盖；设计：04-库存与仓储“选仓（订单寻源）”“服务接口”；`docs/design-changes/iteration-2.md` #14、#16）：
  - `StockApi.reallocate(ReallocateCommand)`：运营改派，幂等键 requestId，发 `AllocationReallocated`
  - `WarehouseAdminApi`：`createWarehouse`（幂等键 (sellerId, code)）、`updateWarehouse`（expectedVersion）、`changeStatus`、`replaceServiceAreas`、`replaceServiceCapabilities`、`getRuleChain`（`RuleChainView` 含 maxPackages / allowSafetyStockFallback / version）、`saveRuleChain`、`simulate`、`sourcingLogs`；规则参数与日志明细用 `Map<String, Object>`（设计 JsonNode）
  - 错误码新增 INV_WAREHOUSE_DEFAULT_REQUIRED、INV_WAREHOUSE_CODE_DUPLICATE、INV_RULE_CHAIN_INVALID
  - 多仓：sourceAndLock / previewSourcing 走规则链（资格过滤 → 整单优先 → 就近分区 → 截单 → 覆盖天数 → 优先级 → 编号），无仓整单则拆仓（同卖家最多 maxPackages 个仓）；previewSourcing 入参只有 shipToZip，配送区域按州判断时由 zip 推导州（变更 #14）
- 事件：`StockChanged`（offer 级“有货 ⇄ 无货”切换时，含安全库存变化）、`StockLow`（可售从不低于阈值变为低于阈值时；阈值 = 行上 low_stock_threshold，否则 sourcing_setting 默认 10）、`AllocationReallocated`（迭代 2，改派）
- 订阅：`OfferChanged` 的 GOODS 且 productId 非空的 CREATED、或 PRODUCT_BOUND → 默认仓建 0 库存行 + INIT 流水（`ConsumedEventGuard` 消费者 `inventory.initStock`，按 offer_id + warehouse_id 幂等；无默认仓记告警跳过）

## 关键规则
- 防超卖：涉及的行先 `SELECT … FOR UPDATE`（按 offer_id、warehouse_id 升序），再条件更新 `WHERE version = ? AND 各数量变更后 >= 0`，影响 0 行即冲突；同一 offer 多行汇总一次更新，流水按行记（唯一键 biz_type + biz_no + item_id + warehouse_id）
- 幂等先查（分配、流水、墓碑、调整单 requestId），唯一键只做最后防线；不在本模块事务方法内吞唯一键冲突（会把调用方事务标记为只回滚）
- biz_no：LOCK / UNLOCK 为父单号，DEDUCT 为订单号，SHIP 为发货单号，RESTORE / RESHIP_DEDUCT 为售后单号，调整类为调整单号，INIT 为 offerId
- stock_log.unit_cost：INBOUND 记采购单价；SHIP、RESHIP_DEDUCT 与残次处置记 offer_cost 移动加权均价
- 调整单：INBOUND（须单价，更新 offer_cost 移动加权）与 DAMAGE（可售转残次）流水记 ADJUST；STOCKTAKE 可售 = 实盘 − 预占 − 已扣减未出库；处置类只减残次；数量只允许整数

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`）：config（只读）。不调用商品（sellerSku、标题由 web-admin 补充）。监听 OfferChanged 只依赖 shop-events。

## 归属的表
warehouse、warehouse_service_area、warehouse_carrier、warehouse_service_capability、warehouse_return_rule、shipping_zone、stock、stock_log、stock_adjustment、stock_adjustment_item、offer_cost、order_allocation、stock_lock_tombstone、sourcing_rule_config、sourcing_setting、sourcing_log、stock_velocity（`db/table-owners.yml`）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
- 不监听交易、售后事件改数量；数量只经本模块 api 变更
