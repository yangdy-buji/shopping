# product — 商品（含评价、发品协议）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
商品（含评价、发品协议）。详见设计分页：03-商品（产品库与商家商品）/*；14-评价。

## 包结构
- `com.yuanyuan.product.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.product` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.product.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- 价格：见下文“价格（子域）”

## 价格（子域）
规格：03-商品/02-价格模型（全文）；专题“价格与金额一致性”“超时与定时任务”；管理后台 21“价格治理”、30“价格管理”。包：`product.api`（接口与 DTO 直接放 api 包，设计写的 `product.price.api` 因 Modulith 命名接口只覆盖一个包而并入）、`product.{domain,application,infrastructure}.price`。

### 对外 api
- `PriceQueryApi`（共享契约）：`getEffectivePrices`（≤ 200，按 `at` 判断窗口；无有效价的 offer 不在结果中）、`getProductPriceSummaries`（在售且非赠品 offer 的起价）、`hasEffectivePrice`（上架前置条件、购物车、结算共用）。对外字符串：source = LIST / SALE，strikeType = WAS_PRICE / MSRP / NONE（映射只在 `PriceSource`、`StrikeType`、`PriceCodes`）
- `PriceSellerApi`：`changePrices`（幂等键 requestId；未触发护栏立即写入，触发返回 NEED_CONFIRM / PENDING_APPROVAL，拦截项 REJECTED）、`confirmChanges`、`previewBatch`、`scheduleSale`（同一套护栏；触发时抛 PRICE_GUARDRAIL_CONFIRM_REQUIRED，改价单已提交可确认）、`cancelSale`、`submitMsrp`、`listChangeLog`、`getOfferPrices`（新增）。命令带 operatorId（设计签名未含）
- `PriceAdminApi`：`approveChange`（不能审批自己的改价）、`listPendingApprovals`、`saveGuardrail`、`listGuardrails`（新增）、`verifyMsrp`、`getStrikeEvidence`
- 事件（shop-events `events.product`）：`PriceChanged`（立即生效的改价、限时价 / 计划调价到点开始、限时价结束或取消、MSRP 核验通过；业务事务内发布；COST 不发）、`PriceApprovalRequested`（改价进入待审批）
- 错误码：`PriceError`（PRICE_ 前缀）

### 规则（实现口径）
- 取价纯函数在 `domain.price`（jacoco 规则：该包行与分支覆盖率 ≥ 90%）：`EffectivePriceResolver`（窗口 [start, end) 半开、只排除 CANCELED、同类型取 start_at 最新）、`PricePlanner`（REGULAR 截断上一条并取消其后已排期的 REGULAR；SALE 必须有起止、不得与未取消的 SALE 重叠、须已有标准价；开始时间已过去按 now）、`Guardrail`（OFFER → CATEGORY → GLOBAL 就近匹配；BELOW_MIN / ABOVE_MAX 拦截；首次设价不判涨跌幅）、`DailyPriceCalculator`（业务日按 America/Los_Angeles，夏令时日 23 / 25 小时；时间加权只在有价时段内）、`ReferencePriceCalculator`
- 前期价：截至业务日的 90 天、只计 on_shelf；非永久促销按 on_sale = 0 日子的 regular_price 计天数，取 ≥ 28 天中最近出现的价格；sale_days_90 > 45 为永久促销，限时价一起计算并 was_eligible = 0
- 划线价：前期价（eligible）优先，其次已核验且在 90 天有效期内的 MSRP；必须高于有效单价
- MSRP 行的 start_at / end_at = 核验时刻 / +90 天；新提交取消旧的待核验提交，核验通过才替代已核验的旧 MSRP
- 价格版本 = price_change_log 中该 offer 的最大 price_version（唯一键 (offer_id, price_version) 兜底并发，冲突 409）；立即生效的写入记日志，未来生效的行由定时任务到点记日志（来源 SCHEDULE）
- 护栏只作用于 REGULAR / SALE，基准为当前标准价、成本为当前 COST 行；全局默认护栏（降幅 30%、二次确认）由迁移预置
- 只能给 PricedOfferLookup 返回的、属于该商家、productId 非空且非 BANNED 的 offer 设价；不属于该商家按不存在处理
- 不做本地缓存：PriceChanged 只在发布实例内投递，多实例下缓存会读到旧价（运营改价须即时生效）；`bypassCache` 不影响结果
- 定时任务（worker，ShedLock）：`product.price-schedule` 每分钟（SCHEDULED → ACTIVE、ACTIVE 到 end_at → EXPIRED，游标翻页、单行事务）；`product.price-daily` 洛杉矶 00:10 生成刚结束业务日的 price_daily 与 offer_reference_price（可重跑覆盖）。逻辑在 `PriceScheduleService`、`PriceSnapshotService`
- 已知缺口：CATEGORY 护栏要等 `PricedOffer` 提供 categoryId 才能匹配；`unitPricePerMeasure` 要等产品净含量；`price_daily.units_sold` 待交易模块合并销量；成本取 COST 行（库存移动加权成本就绪后改读库存）

### 表
offer_price、price_guardrail、price_change_request、price_change_log、price_daily、offer_reference_price（迁移 `V202611101000__product__price.sql`；price_list / volume_tier 为二期）。

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、inventory。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: product）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
