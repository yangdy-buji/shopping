# shop-pricing-core — 计价核心

> 规格：专题“价格与金额一致性”；总纲 §11“金额分摊与尾差”。迭代 2 实现。

## 职责
计价流水线、Allocator（最大余数法分摊）、RefundCalculator。纯函数，无 Spring 依赖（maven-enforcer 与 ArchUnit 守护）；`Money`、`Quantity` 来自 shop-common-core。

## 内容（迭代 2 切片 0 契约、切片 2 实现；`docs/design-changes/iteration-2.md` #10、#11、#13、#50–#52）
- 金额与行类型：`AmountComponent`、`ItemType`（设计在 trade.api.model，因本库不能依赖交易而放这里，交易 api 复用）
- 退款：`ComponentBalance`（sourceId 为字符串）、`ComponentAmount`、`RefundCalculator`（maxRefundable / split，按设计 §6.1 实现，售后迭代 3 接入；差额先计入 ITEM_PRICE，不足计入 TAX）
- 拒付拆分（迭代 4）：`DisputeSplit.split(金额, 子单实付与税)`——按子单实付最大余数分摊再拆出税额，交易税务冲回与结算冲正共用（`DisputeSplitTest`）
- 分摊：`Allocator.allocate(total, weights)`（最大余数法；权重不能为负、不能全 0 或为空）；`FreightSplitter.byWeight`（运费按重量分摊到分组，全 0 平均）
- 流水线：`PricingMode`、`StepOrder`（3 / 5 / 10 / 20 / 30 / 35 / 40 / 50 / 55 / 60 / 90）、`PriceStep`、`PriceContext`（接口，切片 2 实现）、`PricingEngine`（接口）、
  输入 `PriceLine`、`ShipToAddress`（toString 掩码）、`SplitGroup`，外部结果视图 `PromotionQuote`（营销 quote 映射）、`TaxResult`（税务按子单，含运费税与 REGULATORY_FEE、estimated），
  输出 `AmountDetail`、`PriceWarning`、`PriceResult`（行 / 子单 / 合计 / 明细 / 各子单税务计算 ID）
- 调用外部模块的步骤（取价、选仓预演、营销 quote、运费、税）在交易模块实现 `PriceStep`；本库只放纯计算步骤（落账、分摊、汇总与恒等式校验）
- 实现：`DefaultPriceContext`（builder）、`DefaultPricingEngine`（`withLibrarySteps(交易步骤, 阻断异常映射)`，步骤序号不能重复）、
  `PostingSteps`（落账，序号 = StepOrder + 1：11 ITEM_PRICE、31 ORDER_PROMO、36 赠品 ITEM_PRICE + GIFT_PROMO、41 COUPON、51 FREIGHT、56 SHIPPING_PROMO、61 TAX / REGULATORY_FEE / TAX_ESTIMATED 警告）、
  `SummaryStep`（90：SUBMIT 阻断 → 校验）、`PriceValidator`（分组覆盖、明细引用与符号、行与运费非负、营销分摊之和 = 优惠总额，失败抛 `PricingInvariantException`）、
  `PriceResultAssembler`（金额只来自明细之和，恒等式结构上成立）、`TaxBases`（税步骤的计税基数与计税输入摘要）、`PriceSnapshot`（计价快照与变化原因）

## 与交易步骤的分工（变更 #50）
交易步骤只把外部结果写进上下文：BASE_PRICE `replaceLine` 写单价与版本；SPLIT `setGroups`；ORDER_PROMOTION 用 `FreightSplitter` 分摊运费后 `setGroupFreight`、`setPromotionQuote`；
GIFT 按 giftLines 以 giftLineKey `addLine`（单价 = unitValue）并把赠品行放进触发行所在分组；TAX 用 `TaxBases` 组装 TaxRequest，映射为 `TaxResult` 后 `setTaxResult`。
**交易步骤不要为 ITEM_PRICE、ORDER_PROMO、GIFT_PROMO、COUPON、FREIGHT、SHIPPING_PROMO、TAX、REGULATORY_FEE 调用 addDetail**（会重复落账）；序号 11 / 31 / 36 / 41 / 51 / 56 / 61 / 90 由本库占用。

## 测试
`AllocatorTest`（设计示例、尾差落点、负数与零、千行、随机性质）、`RefundCalculatorTest`（§5.5 黄金用例与差额吸收）、`PricingPipelineTest`（内存步骤跑完整流水线：多仓多子单、免税州、降级与混合税、REGULATORY_FEE、赠品 / 券 / 运费券、DISPLAY 截断、SUBMIT 阻断与快照比对）、`PriceValidatorTest`（校验失败分支与边界）。

## 规则
- 各模块不自行四舍五入，分摊、可退上限、退款拆分一律调用本库。
- 金额、状态机相关分支覆盖率 ≥ 90%。
- 只能依赖 shop-common-core，不能依赖 shop-common（后者依赖 Spring）。

## 提示文案 I18N（变更 iteration-4 #233）
- `PriceWarning` 追加 `messageKey`、`args`（4 参构造器保留，旧 JSON 可读）；`keyed(code, lineKey, blocking, MessageText)` 构造时填英文兜底，接口层按 Locale 解析；`key(code, variant)` = `price.warning.CODE[.variant]`。分组级 TAX_ESTIMATED 用 `price.warning.TAX_ESTIMATED.group`

## 一期收尾 · 切片 P（变更 iteration-4 #360）
- `ComponentBalance` / `ComponentAmount` 追加 `purpose`（券用途，旧构造器保留），`RefundCalculator.split` 透传；测试 `RefundCalculatorTest#splitKeepsCouponPurpose`

## 中国站 C3-4a（变更 cn-#37）
- `TaxResult` 末尾加 `includedByLine`（`IncludedTax(tax, rate)`，价内含税的行税额与税率，不计入应付），`GroupTax` 末尾加 `includedFreight`；均保留旧构造器，缺省为空（旧快照反序列化也为空）
