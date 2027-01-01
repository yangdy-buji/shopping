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
  - `infrastructure`：freight_template / freight_template_rule 行与 Mapper、`TransitMapper`（transit_time、carrier_holiday）；迭代 3 各表的 `*Row` / `*Mapper`（public 字段，UpdateWrapper 条件更新）
  - 迭代 3 切片 1（实现，变更 iteration-3 #40–#59）：
    - `domain`：`ShipRules`（发货规则匹配与 FIXED / CHEAPEST 选服务、PO Box 去 UPS）、`ParcelEstimator`（重量 × 16 + 箱规皮重，最小可装箱规）、`TrackProgress`（只向前、EXCEPTION 可恢复、首次 in_transit 视为揽收）、`DelayPolicy`（FTC 新发货日、须明确同意、回复截止）、`LabelFailures`（失败分类与退避）
    - `application`：`FulfillmentStore`（表访问、收件人 AES-GCM 加解密、发货地址、设置与规则）、`FulfillCreator`（fulfill）、`LabelService` + `LabelPurchaser`（三段式打单：抢占 → 事务外询价购买 → 新事务写包裹与事件）、`VoidService`（作废：事务内登记、提交后调渠道、重试）、`ShipmentProgress`（扫码出库、包裹发货、子单 OrderShipped / OrderDelivered 只发一次）、`TrackingService`（ChannelTrackingEvent / CostAdjusted / VoidResult 监听、轮询、丢件、48 小时告警）、`DeliveryControl`（入口与事务：拦截、暂停 / 恢复、改地址、风控解除、补发、OrderClosed；实现拆在 `DeliveryIntercepts` 拦截与直发取消回报、`ReceiverUpdates` 改地址、`DeliveryReships` 补发、`DeliverySettler` 扣减后整理与重打时间，iteration-5 #886）、`ReturnService`（退货面单、自寄跟踪、作废、理赔回填）、`DelayService`（FTC）、`WarehouseOps`（交接单、合并打印 PDF）、`SellerShipService`（商家配送手工发货、CSV 导入、改运单号、无揽收检查）、`DeliveryQueries`（查询与发货设置）、`BuyerFulfillmentService`、`FulfillmentJobs`（worker：auto-label、ship-overdue、delay-consent、tracking-poll、package-lost、labeled-not-shipped、void-retry、pickup-check、label-batch-purge）

## 对外 api
迭代 2 切片 0 契约（实现随切片 1）。设计：11-履约与物流“服务接口（Java）”“交互校验补充：预计送达”、表 freight_template / freight_template_rule；专题 04-价格与金额一致性 §4.3（运费按“卖家 + 配送方式”汇总、按重量分摊到子单）；`docs/design-changes/iteration-2.md` #15。
- `FulfillmentApi`（调用方：交易）：
  - `calculateFreight(List<FreightQuery>)`：纯计算；每个“卖家 + 配送方 + 配送方式”一个 query，按 queryKey 回填（顺序同入参）；query 内各行按模板分组计费后相加；州为空时经 `ShippingZoneQueryApi.stateOfZip` 推导；不在配送范围或没有模板 deliverable = false（undeliverableReason 为英文提示）；weightOz 为空时用 weightLb × 16
  - `estimateDelivery`：按库存返回的仓（截单、备货天数、时区）与“服务级别 × 运费分区”时效（分区经 `ShippingZoneQueryApi.zone`）算日期，多仓各取最晚；中国站按“仓到省份时效”（`provinceTransitDays`，缺省 `fulfillment.cn-transit.*`），在途按自然日，cn-#99
- `SellerFulfillmentApi`（调用方：web-admin；listing 只读）：`saveFreightTemplate`（新建或按 version 修改，规则整体替换；每个服务级别恰一条 ALL 规则；每个卖家 + 配送方第一个模板自动默认，默认模板不能取消默认）、`listFreightTemplates`（含停用）、`disableFreightTemplate`（幂等；默认模板不可停用）；`FreightTemplateDto` 追加 deliveryBy（PLATFORM / SELLER）
- `FulfillmentError`（FUL_）
- 后续：虚拟商品方法与 ServiceAppointmentApi（服务类商品）

迭代 3 切片 0 契约追加（实现随切片 1；default 方法不改迭代 2 签名）。设计：11-履约与物流“关键流程”“发货时效承诺与延迟”“服务接口（Java）”“领域事件（Java）”；`docs/design-changes/iteration-3.md` #10–#17、#35–#36。
- `FulfillmentApi` 追加：`verifyAddress`、`fulfill(FulfillCommand)`（交易在支付成功推进时调用建履约单，变更 #10）、`listDeliveries`、`listPackages`（含签收证明事实）、`checkAddressModifiable`、`updateReceiver`、`interceptDelivery`、`holdDelivery` / `releaseDelivery`、`createReshipDelivery`、`createReturnLabel`、`trackReturn`、`voidReturnLabel`、`recordClaim`
- `BuyerFulfillmentApi`（web-buyer）：`getTracking`、`listDelayNotices`、`respondDelayNotice`
- `SellerFulfillmentApi` 追加（发货中心 / 发货设置）：`listDeliveryOrders`、`batchCreateLabels`、`mergeLabelsPdf`、`voidLabel`、`confirmOutbound`（返回 OutboundResult）、`shipBySeller`、`importTracking`、`updateTrackingNo`、`listSellerCarriers`、`createHandover`、`listHandovers`、`registerNewShipBy`、`listDelayNotices`、`releaseRiskHold`、`saveShippingRules` / `listShippingRules`、`savePackagingPresets` / `listPackagingPresets`、`saveSetting` / `getSetting`
- 枚举：`DeliveryStatus`、`PackageStatus`、`TrackStatus`、`Direction`、`LabelFailReason`、`DelayConsent`、`DelayResponse`（不引用 channel-logistics 类型）
- `FulfillmentError` 追加 19 个码（FUL_DELIVERY_NOT_FOUND、FUL_TRACKING_NO_REUSED、FUL_AFTERSALE_HOLD、FUL_LABEL_FAILED、FUL_DELAY_RESPONSE_CLOSED 等）
- 事件（shop-events `events.fulfillment`）：`DeliveryLabeled`、`ShippingLabelCharged`、`OrderShipped`、`PackageShipped`、`ShipmentPickedUp`、`PackageDelivered`、`OrderDelivered`、`InterceptResult`、`ReturnShipmentScanned`、`ReturnShipmentSigned`、`PackageReturnedToSender`、`ReturnToSenderReceived`、`LogisticsException`、`PackageTrackingRecovered`、`PackageLost`、`PackageRecovered`、`ShipmentCancelRequired`、`ReshipDeliveryShipped`、`ShipmentDelayed`、`DelayNoticeSent`、`DelayNoticeResponded`、`TrackingNotActivated`；共用 `LineQuantity`、`PackageLineBrief`、`InterceptLineOutcome`
- 订阅（设计）：ChannelTrackingEvent / ChannelCostAdjustedEvent / ChannelVoidResultEvent（channel-logistics）、OrderClosed（已付关闭拦截）、AllocationReallocated；建单不再订阅 OrderPaid（交易调 fulfill）

- 切片 1 对契约的追加（default，只追加）：`SellerFulfillmentApi.downloadLabelBatch`（mergeLabelsPdf 返回打印批次号，#45）
- 外部调用一律不包在数据库事务里；fulfill 只写库（在交易支付成功事务内被调用）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、inventory（getAllocations / ship）、channel-logistics（ChannelLogisticsApi、AddressVerifier；pom 迭代 3 加入）、supply（`PurchaseOrderApi`：直发交接、取消、改址，平台 SPI S6；供应链不依赖履约，结果经 events.supply 回报）。不能调用交易与售后（收件信息由交易 fulfill 传入，售后状态由售后同步告知）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
freight_template（含 delivery_by）、freight_template_rule、transit_time、carrier_holiday（`db/table-owners.yml`；迁移 V202611191802 预置时效、2026–2027 联邦假日与 seller 1 平台配送默认模板）。
迭代 3（迁移 V202612081000）：fulfillment_order、fulfillment_item、delivery_order、delivery_item、package、package_item、tracking_event、carrier、ship_from_address、packaging_preset、shipping_rule、handover_batch、fulfillment_setting、delivery_delay_notice、delivery_intercept、delivery_receiver_change、label_print_batch；种子：承运商字典、OAK1 发货地址、seller 1 箱规 / 发货规则（出库与退货）/ 发货设置。

## 测试
- 单测：`domain/ShippingDomainTest`（规则匹配与选服务、包裹估算、轨迹状态机、FTC 判定、失败分类）、`FulfillmentDomainTest`
- 集成：app 的 `FulfillmentFlowIntegrationTest`（easypost-mock 容器，全链路）

## 运维指标（迭代 4 切片 3）
- `LabelService` 上报 `shop_label_attempts_total{outcome=success|failed|superseded, reason, mode=auto|manual}`，告警“打单失败率 > 10%”（docs/runbook/alerting.md）

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）

## 迭代 4 切片 2（拒付拦截，变更 iteration-4 #45）
- delivery_order 追加 `dispute_hold`（V202612215002）；`application/DisputeHoldListener`：DisputeOpened → 父单下未出库发货单置 dispute_hold；DisputeClosed WON → 解除并恢复自动打单；LOST / ACCEPTED 保持暂停，整笔扣回的未出库子单由交易取消（#130，见下）
- 校验点（与 aftersale_hold / risk_hold 同组）：LabelService 自动打单查询、label、抢占更新；SellerShipService；ShipmentProgress 扫码出库；DeliveryQueries 待打单页签与失败原因；新页签 DISPUTE_HOLD；`LabelFailReason.DISPUTE_HOLD`、`FulfillmentError.FUL_DISPUTE_HOLD`

## 迭代 4 上线前收尾 B（拒付收尾，变更 iteration-4 #130）
- 败诉 / 接受后整笔扣回的未出库子单由交易同步调 `interceptDelivery` 取消（发货单 INTERCEPTED、面单作废）；`DisputeHoldListener` 败诉分支保持（或补上）暂停，告警降为 warn，转人工的子单由交易告警

## 全面 review（2026-11-02，分支 refactor/review-fulfillment）
- 兜底轮询游标：package 追加 `last_polled_at`（V202612218301，idx_poll_cursor）。`TrackingService.poll` 按游标升序取批次、查询成功或失败都只推进 `last_polled_at`；`last_track_at` 只随轨迹事件时间推进（丢件判定“最近 N 天无新轨迹”依赖它，原先被轮询刷新导致永不判丢件）
- 扫表任务逐条隔离：`FulfillmentStore.eachIsolated`（FTC 延迟通知、商家配送超期取消、延迟回复截止、无揽收检查、丢件判定）；`markLost` 按 id 游标翻页扫完候选，每页批量读发货单（`deliveriesByNo`）
- 自动打单：SQL 排除 `fulfillment_setting.auto_label_enabled = 0` 的卖家（防饿死）；`label` 在抢占前算包裹计划（人工覆盖校验失败不留租约），抢占后意外异常按 PROVIDER_ERROR 记失败再抛出；拆为 `labelClaimed` / `purchaseRequest`
- `VoidService.onResult` 条件更新（WHERE 旧 void_status），VOID_REFUND 只发一次
- `TrackingService.step` 拆为 `persistStep` / `onOutbound` / `publishOutboundTransition` / `onReturn`
- 增量 setSql 与承运商筛选子查询改参数化；状态集合与包裹方向改用 api 枚举（`FulfillmentStore.names` / `outbound`）
- 单测（application 包，Mockito + `StoreFixture`）：`LabelServiceTest`、`VoidServiceTest`、`FulfillmentJobRowsTest`
- 状态字面量改用枚举：api 的 `DeliveryStatus` / `PackageStatus` / `TrackStatus` / `Direction` / `DelayConsent`，domain 新增 `FulfillmentOrderStatus`、`PackageVoidStatus`（含 REQUESTED）、`DelayNoticeStatus`、`PickupCheckStatus`、`ClaimStatus`；库里仍存字符串（`.name()` 写入与比较，集合用 `FulfillmentStore.names`）
- 长方法拆分：`FulfillCreator.fulfill`、`DeliveryControl.reship` / `updateReceiver`、`SellerShipService.shipInTx`、`ShipmentProgress.shipPackage`、`ReturnService.createReturnLabel`、`DeliveryQueries.list`（并按页批量读明细与包裹）

## review 跟进 C（2026-11-02，变更 iteration-4 #195）
- 报表索引迁移 V202612219103（delivery_order idx_updated，供 report 钱货互锁巡检候选）

## review 跟进 D（2026-11-02，变更 iteration-4 #201、#202）
- `FulfillmentError.FUL_SHIP_QUANTITY_INVALID`（422）：商家发货包裹行数量非正或超出未发数量（原误用 FUL_AFTERSALE_HOLD）；CSV 导入归入 FORMAT_INVALID
- 发货中心承运商筛选 `DeliveryQueries.carrierFilter`：先转大写再走白名单；单测 `DeliveryCarrierFilterTest`

## 代码质量 · 枚举化（2026-11-02，变更 iteration-4 #210–#217）
- `FulfillCommand.fulfillmentType` / `deliveryBy`、`FulfillmentView.type`、`FreightTemplateDto.deliveryBy`、`FreightQuery.deliveryBy`、事件 deliveryBy 及 Row（fulfillment_order、delivery_order、freight_template）改为 `FulfillmentType` / `DeliveryBy`；空值默认用 `orPhysical` / `orPlatform`；`QueryWrapper` 条件传 `.name()`
- 运费模板配送方的合法性由类型保证（删除 `DELIVERY_BY` 集合），字符串解析与报错（FUL_FREIGHT_TEMPLATE_INVALID）在 web-admin 控制器

## 提示文案 I18N 第二阶段 · Y 组（2026-11-03，变更 iteration-4 #270–#272）
- 错误文案全部改为 `MessageText.variant(Code, "…")`，文案在 common-core `i18n/messages.properties`（区块“第二阶段 Y 组”）
- `FulfillmentApi.UndeliverableReason`（NO_FREIGHT_TEMPLATE / SERVICE_LEVEL_UNAVAILABLE / REGION_RESTRICTED，`text(arg)` → key `price.warning.UNDELIVERABLE.*`）；`FreightQuote` 追加 `undeliverableCode`、`undeliverableText`（5 参构造器保留），`undeliverableReason` 仍为英文（由资源渲染，逐字不变）；`FreightCalculator.Result` 为原因码 + MessageText。交易展示改用 key 的跟进见 #273
- 测试：`application/FreightTemplateValidationMessageTest`、`application/FulfillmentMessageTextTest`（迁移后英文逐字不变、key 正确）

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #380、#381、#386、#391）
- `ReallocationListener`（订阅 AllocationReallocated，eventId 幂等）：整张未出库且未发数量恰为被改派件数 → 原地改仓（作废已打面单回待打单，seq 取目标仓同类下一个）；部分改派 → 原单扣件数（实付按比例）、目标仓并入未打单的改派拆出单或新建（split_by_reallocation、source_biz_no = 原发货单号）；发货单晚于事件创建跳过；面单已挂交接批次只告警。复用 `DeliveryControl.settleAfterCut` / `relabelAt`（改为包内可见）
- `ClaimDeadlineReminder` + 任务 `fulfillment.claim-deadline`（洛杉矶 08:17）：理赔 7 天内截止未提交的包裹记 ALERT、置 package.claim_reminded_at（V202612222101，只提醒一次）
- `FulfillmentTodoCounts`（common `TodoCountApi`）：LABEL_FAILED、WAIT_OUTBOUND、SELLER_SHIP_PENDING、SELLER_SHIP_OVERDUE、SHIP_DEADLINE_SOON、LOGISTICS_EXCEPTION、RETURNED_TO_SENDER、CLAIM_DEADLINE_SOON
- InterceptTimeoutJob / FulfillmentRetryJob 关闭（一期拦截与建单同步确定，#391；3PL 二期再做）
- 测试：app `FulfillmentFlowIntegrationTest#reallocationMovesUnshippedDeliveriesAndClaimDeadlineIsReminded`

## 一期收尾切片 F（2026-11-03，变更 iteration-4 #394、#395，检查表 F1）
- 退回原因：`domain/ReturnToSenderReasons`（status_detail 精确匹配 → 承运商文字：拒收 > 无人领取 > 地址短语；从新到旧回看最近 20 条轨迹）；`ShipmentProgress.returnReason` 在仓库扫到退回件时判定 ReturnToSenderReceived.returnReason（原先写死 OTHER）。取值已用 EasyPost 测试 key 核实（2026-12-03，补 “address does not exist”）
- easypost-mock `advance` 可带 `status_detail` / `message`
- 测试：`domain/ReturnToSenderReasonsTest`、`application/ShipmentProgressReturnReasonTest`；app `FulfillmentReturnChainIntegrationTest#returnToSenderForAnAddressProblemOffersRedeliveryButRefusalRefunds`（webhook → 售后 RTS_CHOICE / 拒收直接退款）

## 用户决定落地 · 切片 D（2026-11-03，自营 COGS，变更 iteration-4 #400）
- `ShipmentProgress.shipPackage`：`stock.ship` 后同一事务调 `StockApi.shippedCosts(包裹号)`，按订单行合并（多仓数量相加、成本加总、单位成本按数量加权，`mergeCost`）写进 `PackageLineBrief.unitCost / cost`（只追加字段，无成本为空）；结算据此记 COGS

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- 依赖追加 merchant（门店：`MerchantApi.canRedeemAt / getStores / listStores`；package-info 与 pom）
- api：`VirtualConfig`（offer.fulfillment_config 唯一的解析与校验：服务券 / 凭证，`validate` 返回 `Issue(field, variant)`，`display` 给商品页购买前条款）；
  `FulfillmentApi` 追加 `quoteRefund` / `freezeForRefund`（返回冻结结果，幂等键 aftersaleNo + itemId）/ `revoke` / `unfreeze` / `virtualState` / `credentialAvailability`（`RefundAsk`、`RefundQuoteView`、`RefundBlock`、`FreezeCommand`、`RevokeCommand`、`VirtualOrderState`）；`FulfillmentLineDto.fulfillmentConfig`（11 参构造器保留）；
  `BuyerFulfillmentApi` 追加 `myVouchers` / `orderVouchers` / `voucherDetail` / `issueRedeemToken` / `orderCredentials` / `myCredentials` / `viewCredential`；
  `SellerFulfillmentApi` 追加核销台 `lookupVoucher` / `redeem` / `reverseRedemption` / `listRedemptions` 与凭证池 `importCredentials` / `listCredentialPools` / `listCredentialPoolItems` / `voidCredential` / `listVirtualFailures` / `retryVirtualFulfillment`；
  错误码 FUL_CONFIG_INVALID、FUL_VOUCHER_NOT_FOUND、FUL_VOUCHER_NOT_REDEEMABLE、FUL_REDEEM_CODE_INVALID、FUL_REDEMPTION_REVERSE_DENIED、FUL_REDEMPTION_NOT_FOUND、FUL_CREDENTIAL_NOT_FOUND / VERIFY_REQUIRED / VOIDED / POOL_EMPTY / IMPORT_INVALID、FUL_REFUND_NOT_ALLOWED
- 事件（shop-events）：FulfillmentSucceeded、FulfillmentFailed、VoucherRedeemed、VoucherRedemptionReversed、VoucherExpired、VoucherExpiring、CredentialViewed、CredentialPoolLow
- `domain`：`VoucherState`（次数守恒 used + frozen + refunded + expired ≤ total、核销 / 撤销 / 冻结 / 退款 / 解冻 / 到期、可核销原因）、`VirtualRefundMath`（按份拆分、按次累计口径、凭证按份）；`FulfillmentOrderStatus` 追加 PARTIALLY_REVOKED / REVOKED
- `application`：`VirtualFulfiller`（fulfill 分支：建履约单与行快照，服务券每份一张（券号、8 位备用码 HMAC + 密文、有效期、门店范围、分摊实付），凭证 FOR UPDATE SKIP LOCKED 分配；池不足 FAILED + 退避重试，低库存 CredentialPoolLow 每天一次）、`VoucherService`（买家券包、动态核销码 SignedTokens、核销台查券 / 核销（requestId 幂等）/ 撤销 / 记录）、`CredentialService`（导入（HMAC 指纹去重、批次幂等）/ 概况 / 明细 / 作废，买家查看须 step-up 令牌、首次查看发 CredentialViewed）、`VirtualRefunds`（报价、冻结、撤销、解冻、交付事实、可售量、未发放前取消）、`VirtualLifecycle` + `VirtualJobs`（worker：fulfillment.voucher-expire 洛杉矶 00:20、fulfillment.voucher-expiry-remind 09:10、fulfillment.virtual-retry 每 10 分钟）、`VirtualStore`（表访问、HMAC、加解密、分页）
- `FulfillCreator.fulfill`：非实物交给 `VirtualFulfiller`，收件地址只对实物必填；`FulfillmentService.interceptDelivery` 对虚拟子单走 `VirtualRefunds.intercept`
- 表（V202612223261）：voucher、voucher_redemption、credential_pool、credential_import_batch、credential_delivery、virtual_refund_freeze、credential_pool_alert；fulfillment_order 追加 retry_count / next_retry_at / last_error，fulfillment_item 追加 title / pay_amount / fulfillment_config
- sys_config（V202612223265）：fulfillment.voucher.token-ttl（PT90S）、reverse-window（PT10M）、expiry-remind（P7D）、fulfillment.virtual.max-retries（12）、retry-backoff（PT30M）
- 测试：`domain/VirtualDomainTest`、`api/VirtualConfigTest`；app `VirtualGoodsChainIntegrationTest`

## 迭代 6 切片 6C（FTC 二次延迟界面，变更 iteration-5 #170–#175）
- `domain/DelayResponsePolicy`：可否同意 / 取消与通知结果的唯一判定（展示与执行共用）；`DelayPolicy` 追加二次延迟截止（= 旧期限，迟发不足 6 小时按回复窗口兜底并记 ALERT；视为同意型首次截止不晚于中点，#191）与提前量 `renewedLead`
- sys_config `fulfillment.ftc.renewed-notice-lead`（默认 P3D，代码默认值；不超过上次通知到期限的一半）
- `BuyerFulfillmentApi` 追加 `delayNoticeByToken`、`respondDelayNoticeByToken`；`DelayNoticeView` 追加 canCancel、outcome（`DelayNoticeOutcome`）、responseSource（`DelayResponseSource`）；错误码 FUL_DELAY_LINK_INVALID
- `DelayNoticeSent.respondToken`：`SignedTokens`（用途 ftc-delay-response，主题 发货单号.seq，有效到新发货日后 30 天；旧 seq 的令牌只读）
- 表：delivery_delay_notice 追加 response_source（V202612224101）；发新通知时 delay_consent 重置为 NONE
- 测试：`domain/DelayResponsePolicyTest`；app `FulfillmentReturnChainIntegrationTest#renewedDelayNeedsExpressConsentThroughSignedLinkOtherwiseAutoCancelsAndRefunds`
## 迭代 6 切片 6A（上门服务，变更 iteration-5 #120–#139）
- api：`ServiceAppointmentApi`（交易、售后：listSlots、holdSlot、releaseSlot、releaseByOrder、checkCoverage、listByOrder、hold / release / cancel / redo 工单、confirmProviderPickup、updateServiceAddress）、`ServiceWorkOrderOpsApi`（BuyerServiceApi、TechnicianApi、ServiceProviderAdminApi）、`WorkOrderStatus`；`FulfillmentLineDto.service`；`DeliveryStatus.PENDING_PROVIDER_PICKUP`；错误码 FUL_SLOT_FULL、FUL_SERVICE_NOT_COVERED、FUL_RESCHEDULE_TOO_LATE、FUL_WORK_ORDER_*、FUL_PROOF_REQUIRED、FUL_LICENSE_INVALID、FUL_PROVIDER_*
- `domain/WorkOrderRules`（展示与执行共用）；`application/ServiceSlots`（区域、资质、产能、占用；不开事务、不被代理）、工单状态推进（version 条件更新，不开事务，iteration-5 #871 拆自 `WorkOrders`，依赖单向）：`WorkOrderStore`（读写基础）← `WorkOrderViews`（展示）、`WorkOrderDelivery`（提货、上门结束后的发货单）、`WorkOrderDispatch`（派单、改派）← `WorkOrderScheduling`（预约、改约、改地址）← `WorkOrderCreator`（建单）；`WorkOrderExecution`（开工、完工、爽约、失败、取消、暂停、返工）、接口实现与事务边界按调用方分（iteration-5 #874）：`ServiceAppointmentService`（交易、售后）、`BuyerWorkOrderService`、`TechnicianWorkOrderService`、`ServiceProviderAdminService`（运营后台），共用 `WorkOrderFieldSupport`（详情、上传凭证、上报异常）与 `ServiceProviderSuspension`（停派），定时任务的步骤在 `ServiceJobSteps`、`ServiceDeliveredListener`、`ServiceJobs`（worker：fulfillment.slot-hold-expire、service-dispatch、service-schedule、service-visit-remind、provider-license）
- `FulfillCreator.fulfill`：同一次调用建 PHYSICAL 与 SERVICE_APPOINTMENT 履约单；`DeliveryControl.updateReceiver` 同步更新工单地址
- 表（V202612224401）：service_provider、provider_license、service_technician、service_area、service_capacity_slot、slot_hold、service_work_order、work_order_log、work_order_proof；delivery_order 追加 service_provider_id、work_order_no
- 事件：WorkOrderCreated / Scheduled / Dispatched / Started / Completed / Failed / Cancelled / Reassigned / NoShow / ScheduleOverdue / VisitUpcoming、ProviderLicenseExpiring、ProviderSuspended
- 测试：`domain/WorkOrderRulesTest`；app `ServiceAppointmentChainIntegrationTest`

## 波次 2 遗留修复 W2F（变更 iteration-5 #282–#288）
- 依赖追加 user（`PrivacyTaskApi`、`LegalHoldApi`；无环，用户不依赖履约）
- 凭证文件：`application/ServiceProofFiles`（预签名上传、`requireIssued` 只收本工单签发且已上传的键、签名 GET）；`TechnicianApi.presignProof`、`ServiceProviderAdminApi.presignProof`、`ProofView.url`；错误码 FUL_PROOF_FILE_INVALID。键 `service/{工单号}/{uuid}.{ext}`，私有
- 隐私：`application/FulfillmentPrivacyHandler`（处理模块 fulfillment）、`application/ServiceProofPurge`（删除请求与到期共用；序列号保留）；`BuyerServiceApi.exportProofs`；任务 `fulfillment.service-proof-retention`（sys_config `fulfillment.service.proof-retention`，默认 P730D）
- `WorkOrderStore.applyWindow`：换服务方时窗口跟随目标时段；`reduceQuantity` + `ServiceAppointmentApi.reduceWorkOrderQuantity`（主商品退部分件数）
- 测试：`application/ServiceProofFilesTest`、`FulfillmentPrivacyHandlerTest`、`ServiceJobsTest`；app `ServiceAppointmentChainIntegrationTest` Order 10–41

## 验收修复 B（变更 iteration-5 #320–#349）
- `application/AddressRetentionJob`（fulfillment.address-retention，V202612225104；按（updated_at, id）游标分批，sys_config `fulfillment.address-retention.batch-size` 默认 500、`fulfillment.address-retention.max-batches` 默认 20，法律保留的行不堵后面的）；事件 WorkOrderFailed / Cancelled / ScheduleOverdue 带 feePaid（`WorkOrderStore.feePaid`）；VoucherRedemptionReversed 带 buyerId、remainingUses、noRedemptionLeft、itemId

## 功能收尾 C（变更 iteration-5 #358）
- `domain/WorkInstructions`：建发货单时按行与订单级标签、属性生成作业指引，存 delivery_order.work_instructions（V202612225204），打印在拣货单；改派与拆分时跟着走
- 测试 `domain/WorkInstructionsTest`

## 最后一轮全量验证（变更 iteration-5 #430）
- `ListSlotsQuery.heldSlotId`：结算页本人占用的时段在合并时优先展示且可选（不被其他服务方同窗口的时段替换）；测试 app 的 `ServiceAppointmentChainIntegrationTest#heldSlotStaysSelectedWhenItFillsUpAndAnotherProviderHasTheSameWindow`

## 小功能收尾 F2（变更 iteration-5 #501、#502）
- 扩展点：`PickInstructionExt`（平台 SPI 计划 R4 起在 shop-spi-base `com.yuanyuan.spi.ext.fulfillment`；礼品单、大件、锂电池的 4 个实现在场景包 `scenes/shop-scene-gift`、`-oversize`、`-lithium`，平台里没有实现；`WorkInstructions.of(executor, identity, …)`，单测以 test 范围依赖场景包、经 `ExtensionExecutor.of(…, ScenePackages.of(…))` 组装，见 `WorkInstructionsTest`、`WorkInstructionsScenesTest`）；`application/FulfillmentHandler`（`VirtualFulfillmentHandler`；`FulfillCreator` 是默认实物处理器，幂等判定在选择之前）。按标签的变体一期没有

## 一期剩余功能 G（变更 iteration-5 #532、#533）
- `application/FulfillmentJobDeadlines`：fulfillment.ship-overdue、fulfillment.delay-consent 的 `JobDeadlineSupport`；`DelayService.replayNotice` / `replayConsent`（与任务同一 sendNotice / resolve）

## 售后跟进（2026-11-11，变更 iteration-5 #711、#713）
- `TrackingService.onReturn`：退货包裹轨迹前进到 EXCEPTION / RETURN_TO_SENDER 时发 `ReturnShipmentException`（events.fulfillment；只带状态码，不带轨迹描述），售后据此记录与转客服
- `api/LabelFailReason.retryable()` / `parse`：可重试判定移到 api 枚举，`domain/LabelFailures.retryable` 委托它，售后的退货面单补偿重试共用

## UAT 对账修复（2026-11-11，变更 iteration-5 #722）
- api `DeliveryStatus.AWAITING_OUTBOUND` / `awaitingOutboundNames()`：未出库（已占 committed）状态集合，含 PENDING_PROVIDER_PICKUP；`FulfillmentStore.INTERCEPTABLE` 引用它；报表库存对账同口径。测试 `application/DeliveryStatusPartitionTest`（每个状态必须归入未出库或 SETTLED）

## 退回签收（2026-11-12，变更 iteration-5 #747，分支 fix/aftersale-order-display）
- api `SellerFulfillmentApi.receiveReturnToSender(ScanOutboundCommand)` → `ReturnReceiveResult(packageNo, deliveryNo, orderNo, alreadyReceived)`：只收轨迹 RETURN_TO_SENDER 的出库包裹，登记 RTS_RECEIVED 并发 ReturnToSenderReceived（重复扫描不重发）；其他包裹 FUL_STATE_INVALID（notReturnToSender）
- `confirmOutbound` 遇到退回件改为拒绝（FUL_STATE_INVALID，returnToSenderUseReceiving），不再兼做退回签收；web-admin `POST /fulfillment/return-to-sender/receive`；待办 RETURNED_TO_SENDER 不计已登记入库（risk_flag = RTS_RECEIVED）的包裹
- 测试 `application/ReturnToSenderReceivingTest`；app `FulfillmentReturnChainIntegrationTest`（出库扫描拒绝、退回签收与重复）、`FulfillmentFlowIntegrationTest` Order 9

## 平台 SPI 计划 A5：业务身份（2026-11-17，变更 platform-spi #30–#36）
- `fulfillment_order.biz_code`、`delivery_order.biz_code`（V202612229030，默认空串，索引 idx_biz_created；存量回填：履约单按 seller_id + fulfillment_type 用与交易 V202612229010 相同的 CASE，发货单取所属履约单）
- 写入：`FulfillCommand.bizCode`（交易传子单 `trade_order.biz_code`；原 16 参构造器已在 A7 删除）→ `FulfillCreator`（实物履约单与发货单，含送装 PROVIDER_DELIVERY）、`VirtualFulfiller`（券、凭证）、`WorkOrderCreator.createFor`（SERVICE_APPOINTMENT 履约单）；`ReallocationListener.newSplit`、`DeliveryControl.newReshipDelivery` 沿用原发货单。只存储与传递，不参与任何判定；履约不调用交易接口（交易依赖履约，platform-spi #15）
- 事件末尾 `bizCode`（缺失归一为空串，保留旧签名构造器）：FulfillmentSucceeded、FulfillmentFailed、OrderShipped、OrderDelivered、PackageShipped、PackageDelivered、DeliveryLabeled、ReshipDeliveryShipped、ShippingLabelCharged；只有包裹在手的（退货面单、作废退费、运费调整）用 `FulfillmentStore.bizCodeOf(orderNo)` 取该子单履约单上的身份。工单、券、凭证、轨迹异常等其他 35 个事件由 A8 补齐（见下）
- 测试：app `FulfillmentAftersaleBizCodeIntegrationTest`、`FulfillmentAftersaleBizCodeMigrationIntegrationTest`

## 平台 SPI 计划 A7（变更 platform-spi #60、#62、#63）
- `FulfillCommand` 只保留规范构造器；九个履约事件同
- `LabelService`：打单期间 MDC `biz_code`（发货单身份）；指标 `shop_label_attempts{outcome, reason, mode, biz}`
- 打单成功 INFO `label purchased: delivery=… order=…`（worker 自动打单的订单记录，带 MDC biz_code，platform-spi #67）

## 平台 SPI S6：供应商直发接入（2026-11-19，设计变更 platform-spi #370–#384）
- 直发发货单 `ship_mode = 'SUPPLIER'`（`SupplierShipMode` 按仓类型 SUPPLIER 判定；`DropshipFulfillmentHandler` 挂 `biz:dropship.self.vsmall.2c`、委托 `FulfillCreator.handle`）：不打面单（`LabelService.label` 拒绝、待打单页签不列）、无拣货指示，`auto_label_at` = 支付 + 冷静期作为交接时间。新列 `supplier_po_no`、`handoff_at`、`handoff_attempts`、`supplier_issue`（V202612229328）。
- 交接 `SupplierHandoffService`（public，`runDue()`；worker `fulfillment.supplier-handoff`，开关 `supply.handoff`）；供应链调用一律经 `DropshipSupply`（指标 `shop.fulfillment.dropship{step, outcome, biz}`）。
- 直发待办与签收兜底（平台 SPI 计划 S8，platform-spi #397、#398）：`api/DropshipIssueApi`（实现 `DropshipIssueService`）列出 `supplier_issue` 不为空的直发发货单、重新交接（只对 HANDOFF_FAILED 且无采购单）、标记已处理（错误码 `FUL_DROPSHIP_ISSUE_STATE`），调用方 web-admin「供应链 → 异常工单 → 发货单待办」；worker `fulfillment.dropship-delivery-check`（每小时第 47 分，开关 `supply.handoff`）：直发包裹过了承诺送达上限 + `fulfillment.dropship.delivery-confirm-days`（默认 3）天仍无签收，采购单已签收则按供应商报告写签收轨迹，否则置待办 `DELIVERY_UNCONFIRMED`。测试 app `DropshipFulfillmentIntegrationTest` Order 7、8
- `DeliveryControl.intercept`：已交接的直发单先 `requestCancel`，PENDING 时返回 `pending = true`、不扣数量；`resolveSupplierCancel` 收到回报后扣减并发 InterceptResult。已交接后不支持部分取消（行失败 OUTBOUND）。
- `DeliveryControl.updateReceiver`：已交接的直发单在加锁前、独立事务里调 `updateShipTo`（版本 = 采购单当前版本 + 1），提交后不能改返回 `SUPPLIER_SUBMITTED`；`modifiable` 对不可改的返回 false。补发：原虚拟仓补发的补发单也是 SUPPLIER。
- `SupplierEventListener` 订阅 events.supply：CancelResolved、ShipmentCreated（`SellerShipService.recordExternalShipment` / `replaceExternalTracking`）、ShipmentDelivered（出库 30 天无签收才兜底）、PurchaseOrderFailed / Delayed（`DelayService.registerSupplierDelay` + `supplier_issue`）。业务错误只记待办、不重投。
- 测试：app `DropshipFulfillmentIntegrationTest`。

## 平台 SPI 计划 A8（变更 platform-spi #68、#69）
- platform-spi #66 清单的 35 个事件末尾加 `bizCode`（实现 `BizCoded`，紧凑构造器 null → 空串，只有规范构造器）：WorkOrder*（11）、ProviderLicenseExpiring、ProviderSuspended、Voucher*（4）、CredentialViewed、CredentialPoolLow、PackageLost / Recovered / ReturnedToSender / TrackingRecovered、LogisticsException、TrackingNotActivated、ShipmentPickedUp、ReturnShipmentScanned / Signed / Exception、ReturnToSenderReceived、InterceptResult、ShipmentDelayed、ShipmentCancelRequired、DelayNoticeSent、DelayNoticeResponded
- 取值：手里有发货单的用 `FulfillmentStore.bizCodeOfDelivery(d)`（发货单 biz_code，空时按子单回查）；工单、券、凭证、拦截、退货件用 `bizCodeOf(orderNo)`（子单履约单上的身份；service_work_order 没有 biz_code 列，不加列）；工单建单时直接用 SERVICE_APPOINTMENT 履约单的 `fo.bizCode`
- 与订单无关的 Provider*、CredentialPoolLow 传 `FulfillmentStore.NO_BIZ_CODE`（空串，具名常量，守护不许字面量）
- 买家自寄且没有预付退货面单时退货包裹 order_no 记的是售后单号，ReturnShipment* 取不到身份为空串（#69）
- `DelayNoticeSent` 原 11 参构造器已删除（respondToken 与 bizCode 都显式传）

## 平台 SPI 计划 A9（变更 platform-spi #72）
- `package.biz_code`（V202612229383，默认空串）：建包裹时写入，之后不变。出库包裹取发货单身份，预付退货面单取原子单履约单，买家自寄取 `TrackReturnCommand.bizCode`（售后带入售后单上的原子单身份；没带时沿用同一售后单的面单）。`order_no` 语义不变（自寄无面单仍记售后单号，iteration-5 #53）
- 只有包裹在手的事件（ReturnShipmentScanned / Signed / Exception、运费调整与作废退费的 ShippingLabelCharged）用 `FulfillmentStore.bizCodeOfPackage(p)`：包裹上为空（回填不到的存量）时按 order_no 回查履约单
- 存量：迁移按发货单 / 履约单回填；买家自寄无面单的存量退货包裹推算不出，保持空串

## 平台 SPI S11：直发包裹退回供应商（2026-11-24，变更 platform-spi #921）
- `ShipmentProgress.registerReturnToSupplier`：直发发货单的包裹轨迹进入 RETURN_TO_SENDER 时（`TrackingService`）自动登记 RTS_RECEIVED 并发 `ReturnToSenderReceived`（与退回签收同一条件更新，幂等）；自营包裹仍等仓库退回签收

## 中国站 C0-5（变更 cn-#24）
- `PostalAddressDto` 末尾加 `district`、`regionCode`（9 参构造器保留）；`delivery_order` 加 `receiver_province`、`receiver_district`、`receiver_region_code`（V202612229602，`receiver_city` 复用）
- 收件列统一经 `FulfillmentStore.ReceiverColumns.of(...).applyTo(...)`（建单、改地址、补发）：中国地址 `receiver_state` 空串、省名进 `receiver_province`；收件密文只在中国地址时多 district / regionCode 两个键；保留期任务清区县与区划码；列表目的地 `DeliveryQueries.destination`（中国“省 市 区”）
- 测试 `application/ReceiverColumnsTest`

## 中国站 C3-3b（变更 cn-#34）
- 物流提供方：`FulfillmentStore.provider()`（渠道 `siteProvider()`，美国站 easypost、中国站 kdniao）用于打单、订阅、交接单；`providerOf(包裹记录的 provider)` 用于作废、取面单、轨迹兜底、直发签收。不要再写死 easypost
- `LabelPurchaser`：`channel.quotes(provider)` 为 false 时只用发货规则做限制、不询价直接购买（`Outcome.provider` 记提供方，报价为空）；能力查询失败按 PROVIDER_ERROR
- `ship_from_address` 加 `country`、`district`、`region_code`（V202612229680），国家为空按站点国家；合并打印只收 PDF 面单

## 中国站 C3-3c（按省运费与快递公司字典，变更 cn-#35）
- `FreightCalculator`：区域类型 PROVINCE（省级区划代码前两位）按收货 6 位区划代码前两位匹配，先于 STATE / ALL；`FreightQuery.shipToRegionCode` 末尾追加（旧构造器保留）。`SellerFulfillmentService` 保存与校验 PROVINCE（两位数字）。
- 承运商字典 `carrier.country`（V202612229690）：`SellerShipService.carriers` / `validateCarrier` 只认 country 为空或等于站点国家；`BuyerFulfillmentApi.listCarriers`（不含 OTHER）供 web-buyer `GET /api/buyer/v1/carriers`。

## 全局 review 中优先级（变更 iteration-5 #849、#850、#852、#853）
- `ServiceAppointmentService.cancelWorkOrders`（按主行取消）逐个重读工单再取消：取消主工单会连带取消合并上门的回收工单，不能再用循环开始时读出的旧行（version 冲突抛 FUL_WORK_ORDER_STATE）；测试 app `ServiceAppointmentChainIntegrationTest` Order 14
- 资质扫描 `scanLicenses`（任务 fulfillment.provider-license）不开事务：按 id 游标每批 `LICENSE_BATCH` 条，每条资质经 `TransactionTemplate` 单独事务（`markExpiring` / `markExpired`，条件更新 `moveLicense`），过期引起的停派在该条事务内；单条失败跳过
- 读后写一律条件更新：`DeliveryControl.releaseRiskHold`（risk_hold = 1 + version，0 行重读仍暂停则 FUL_STATE_INVALID）、返工重开服务履约单只从 FULFILLED、服务方配送签收只改 OUTBOUND 且未签收的包裹（0 行不发 PackageDelivered）
- 扫描轨迹未终结的包裹（兜底轮询、丢件判定、代发签收兜底）一律 `in("track_status", FulfillmentStore.OPEN_TRACK)`，不写 `notIn` 终态：签收后 status 仍是 OUTBOUND，`notIn` 会扫完全部历史已签收包裹；测试 `OpenTrackStatusTest`

面单文件与拣货单（cn-#93，迁移 V202612229912）：`LabelFiles` 在打单成功后取回面单并加密存 `package_label_file`（只对面单地址不是网址的 PDF，即中国站快递鸟；1157 只在下单后 24 小时内有效），打印经它读，任务 `fulfillment.label-file-fetch` 补取；`PickSheets` 用 `common` 的中文字体画拣货单。打单失败时渠道给的说明存 `delivery_order.label_fail_detail`（接入包已去掉个人信息）。

## 平台配送手工录运单号（变更 iteration-5 #1053）
- `SellerShipService`：手工发货放行平台配送里走快递、无未出库面单的 PENDING_LABEL / PARTIALLY_SHIPPED；与自动打单并发时靠发货单版本，后到的面单自动作废。手工包裹 `provider` 为空，不进待交接与交接单
- 测试：app `FulfillmentFlowIntegrationTest#platformDeliveryAcceptsManualTrackingUnlessItHasALabel`；操作见 `docs/runbook/3pl-manual-shipping.md`

## 会员标与测试标（变更 iteration-5 #1056，专题“模型扩展与打标”末节）
- 测试单建发货单即 `risk_hold = 1`（`FulfillCreator`），付款后补标的由 `application/TestOrderHoldListener` 补上；放行走改地址复核的同一入口

## 当前物流提供方给的预计送达（变更 cn-#126，迁移 V202612229930 只加运行参数）
- `application/CarrierDeliveryTimes`：只问当前提供方（`siteProvider()`），它没有 DELIVERY_TIME 能力就按时效表，不去问别的提供方；只用于中国站、收货地到市、`EstimateWarehouse.carrierEstimate`（平台自营仓 + 平台配送，由交易判定）。结果与失败都缓存在 Redis，任何异常返回空、由 `FulfillmentService.estimateDelivery` 回退。`estimateDelivery` 不开事务（可能有外部请求）
- `DeliveryEstimate.carrierCode`：全部仓都来自承运商时才有值
- 测试 `application/CarrierDeliveryTimesTest`

## 切换当前物流提供方（变更 cn-#126，迁移 V202612229932）
- `FulfillmentStore.provider()` 只用于新打的单与新订阅；已有包裹：作废、取面单用 `providerOf(p.provider)`，轨迹用 `trackingProviderOf(p)`（打单的看 provider，手工录单与买家自寄看 `tracking_provider`，都为空按部署缺省，不按当前值）
- `package.provider` 为空仍表示“没有经平台打单”，不要为了记提供方去填它
- `LabelPurchaser` 选提供方用 `channel.purchaseProvider(幂等键)`；买家自寄订阅轨迹失败不再抛给买家
- `SellerFulfillmentApi.listLogisticsProviders` / `requireSelectableProvider` 同一判定；写配置在 web-admin 同一事务里连审计一起做

## 实际运费入账（变更 cn-#126，迁移 V202612229933、9934）
- `ShippingCosts`：运费成本调整只经 `adjust`（承运商补收与实际运费共用，发 ShippingLabelCharged ADJUSTMENT）；`collect` 由任务 `fulfillment.actual-shipping-cost` 调，同名开关缺省关
- 只查包裹自己记录的 provider 且 `channel.reportsShippingCost` 为真；差额按“打单运费 + 已有调整”算，`actual_cost_at` 条件更新与事件同一事务，每个包裹只记一次。同一提供方不要既发 ChannelCostAdjustedEvent 又声明 SHIPPING_COST，否则补收会重复算
- 测试 `ShippingCostsTest`；app `CnSiteIntegrationTest` 顺丰段

## 门店自提（变更 cn-#144）
- `api/InstantApi`（`application/InstantStores`，cn-#170）：能即时配送的门店、直线距离与配送费；总开关 `fulfillment.instant` 缺省关，没配服务商凭证时也为空。营业时间、发货点、坐标与自提共用，不要求开通自提
- 叫骑手（cn-#170，设计 24 页 §6.3）：`api/InstantDeskApi`（`application/InstantDesk`，门店操作）只登记要做什么，与服务商的往来全在 `application/InstantRiders`（任务 `fulfillment.instant-riders` 与推送 `ChannelInstantDeliveryEvent`，都走 `apply`）；表 `instant_order`（每张 `ship_mode = INSTANT` 的发货单一行）、`instant_dispatch`（叫一次一行，单号用过不再用）。加锁顺序：发货单 → instant_order → instant_dispatch
- 叫骑手结果为 UNKNOWN 时绝不换号重叫，只能等推送或店员 `confirmNoRider`；请求服务商一律在事务外，发之前先置 SENDING。买家取消时 `InstantDispatchStore.deferCancel` 让拦截待定，撤回有结果后复用 `DeliveryIntercepts.resolveShelfCheck`。出库只走 `InstantRiders.ship`
- `api/BuyerInstantApi`（`application/BuyerInstants`）：订单页进度，只由发货单状态、骑手状态和待处理原因推出，买家看不到具体原因
- 收货坐标在 `receiver_snapshot` 密文里（`PostalAddressDto.longitude/latitude`）；骑手姓名电话不落库、不进日志
- `api/PickupApi`（`application/PickupStores`）：可自提门店、发货点与预计备好时间；总开关 `fulfillment.pickup` 缺省关、只在中国站。库存够不够由交易按发货点预演
- `application/StorePlaces`（cn-#151）：门店坐标与照片地址，结算页与订单页共用；标签 `PickupLabel.selfService` 决定印不印“用微信扫一扫”
- `api/PickupDeskApi`（`application/PickupDesk`，表 `pickup_order`，迁移 V202612229943）：备好、无法备货、查码、交货、补记、延长、补打标签、到期确认。每张 `ship_mode = PICKUP` 的发货单一行，状态只看 `delivery_order.status`（PENDING_PICKUP_PREP → READY_FOR_PICKUP → DELIVERED）
- 所有写操作先 `deliveryForUpdate` 再判状态，与买家取消的 `DeliveryIntercepts` 同一把锁。`handOver`、`recordHandedOver`、`selfCollect` 与 `closeUncollected` 是仅有的出库入口（共用 `deliver`：无运单包裹 → `shipPackage` → `deliverUntracked`），不要另写
- 退款不在履约做：只记 `refund_requested_at` 并发 PickupRefundRequired；有此标记就不能备好或交货。售后暂停解除、争议胜诉时 `restartHold` 清标记并重新给完整保留期
- 新状态在 `DeliveryStatus.AWAITING_OUTBOUND`（可拦截），不在 `FulfillmentStore.UNSHIPPED`（不计发货超期、不打面单）
- 标签令牌只存 SHA-256、取货码存密文加 HMAC；门店一律按编号读，停用或关掉总开关不影响已下的单。自提单不能改派（web-admin `reallocate` 拒绝）
- `api/BuyerPickupApi`（`application/BuyerPickups`，cn-#144 P4，调用方 web-buyer）：订单页自提信息、取货码、扫包裹标签查看与确认取走；自助取走经 `PickupDesk.selfCollect`，与店员交货同一套检查，多三条自助条件（门店开着自助、营业中、金额不超上限）；标签令牌只认包裹，非本人一律 `FUL_PICKUP_NOT_YOURS`、不带订单信息。备好后取消是否等店员由 `PickupShelfChecks.needed` 判定（门店级，与金额无关），页面用 `cancelNeedsStoreCheck`。
- 截单与逾期（cn-#148、#149）：`PickupApi.orders` 是交易、售后共用的唯一判定（`cancelLock`：CUTOFF / OVERDUE；`uncollected`），规则在 `PickupStores.cancelLock`，测试 `PickupCancelLockTest`。`PickupDesk.closeUncollected` 与交货走同一个 `deliver`，`handed_method = UNCOLLECTED`：`handed_over_at` 有值不代表买家拿到了货，判断已取货要排除它。
- 中国站发货期限（cn-#166）：`ChinaShipDeadline`（付款后 N 小时封顶，`fulfillment.cn.ship-within-hours` 缺省 48；自提、送装除外），`DeliveryCalendar.estimateCalendarTransit` 备货与在途都按自然日；`DelayService` 在中国站截止前 24 小时（`ship_reminded`）与超期（`overdue_flag`）各发一次 `ShipDeadlineAlert`，没登记今天之后的新发货日不发延迟通知、不顺延
