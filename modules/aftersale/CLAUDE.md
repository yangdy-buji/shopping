# aftersale — 售后

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
售后。详见设计分页：07-售后（逆向交易）。

## 包结构
- `com.yuanyuan.aftersale.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.aftersale` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.aftersale.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 3 切片 0 契约（实现随切片 3）。设计：07-售后“服务接口（Java）”“领域事件（Java）”“退款金额计算”；专题 04 价格与金额一致性 §5（四层上限、拆分）、10 交易状态机与钱货一致性；`docs/design-changes/iteration-3.md` #18、#19、#24–#26、#32。
- `AftersaleBuyerApi`（web-buyer）：`checkEligibility`（可申请类型、原因、按件上限、退货方式与面单费、须退赠品、联动服务）、`apply`（政策内自动批准；未发货仅退款直接 INTERCEPTING；建单前 pauseAutoComplete）、`reportNotReceived`（INR）、`cancel`、`modify`、`submitReturnShipment`（买家自寄）、`getReturnLabel`、`escalate`（转客服，返回工单号）、`list`、`detail`
- `AftersaleSellerApi`（web-admin 异常队列，sellerId = 1）：`list`（`AftersaleQueue` 页签）、`detail`、`previewRefund`（四层上限与拆分试算）、`approve`、`reject`、`negotiate`、`inspect`（验收分级、按行调低、赠品是否退回）、`initiateRefund`
- `AftersaleAdminApi`（web-admin 客服 / 运营）：`createOnBehalf`（force = 强制退款）、`retryRefund`、`updateTimeoutConfig` / `listTimeoutConfigs`、`replayTimeout`；平台介入（arbitrate）二期
- `AftersaleQueryApi`（web-admin 聚合客服侧栏与订单详情）：`listByOrder`、`find`
- 共享 record：`ItemApply`、`ItemAmount`、`GiftChoice`、`RefundSplit`（sourceId 字符串）、`AftersaleView`、`AftersaleSummaryView`、`AftersaleDetailView`、`AftersaleItemView`、`AftersaleGiftView`、`ReturnShipmentView`、`LogView`、`AftersaleListQuery`、`ReturnLabelView`
- 枚举：`AftersaleType`、`AftersaleStatus`、`Initiator`、`SystemTrigger`、`Responsibility`、`ActorType`、`ReturnMethod`、`InspectResult`、`GiftHandling`、`GiftResult`、`AftersaleRefundStatus`、`AftersaleQueue`、`AftersaleAction`；`ItemType` / `AmountComponent` 复用 shop-pricing-core
- `AftersaleError`（AFTERSALE_）
- 可退金额：按件上限与拆分只用 shop-pricing-core `RefundCalculator`，余额取交易 `TradeInternalApi.getRefundable`；退款滥用名单归用户模块（`RiskApi.refundRisk`、`RiskAdminApi`）
- 事件（shop-events `events.aftersale`）：`AftersaleCreated`、`AftersaleStatusChanged`、`AftersaleRefunded`（行拆分 `RefundedItem` / `RefundSplitBrief`、退运费拆分、扣减项、shippedBeforeRefund）、`AftersaleClosed`、`AftersaleReshipped`；共用 `GiftOutcome`、`ReshipLineBrief`
- 订阅（设计）：RefundSucceeded / RefundFailed（支付）；InterceptResult、ReturnShipmentScanned、ReturnShipmentSigned、PackageReturnedToSender、ReturnToSenderReceived、PackageLost、PackageRecovered、ShipmentCancelRequired、ShipmentDelayed、ShipmentPickedUp、TrackingNotActivated、ReshipDeliveryShipped、OrderShipped（履约）；OrderCancelRequested、OrderRecallRefundRequired（交易）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、trade（TradeInternalApi）、fulfillment（拦截、暂停、退货面单、补发）、promotion（checkGiftReturn）、inventory（restore / deductForReship）、payment（refund）、cs（openSystemCase）、user（RiskApi.refundRisk，迭代 3 追加，变更 iteration-3 #18 待用户确认）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: aftersale）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
