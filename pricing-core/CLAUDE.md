# shop-pricing-core — 计价核心

> 规格：专题“价格与金额一致性”；总纲 §11“金额分摊与尾差”。迭代 2 实现。

## 职责
计价流水线、Allocator（最大余数法分摊）、RefundCalculator。纯函数，无 Spring 依赖（maven-enforcer 与 ArchUnit 守护）；`Money`、`Quantity` 来自 shop-common-core。

## 内容（迭代 2 切片 0 契约，实现随切片 2；`docs/design-changes/iteration-2.md` #10、#11、#13）
- 金额与行类型：`AmountComponent`、`ItemType`（设计在 trade.api.model，因本库不能依赖交易而放这里，交易 api 复用）
- 退款：`ComponentBalance`（sourceId 为字符串）、`ComponentAmount`、`RefundCalculator`（maxRefundable / split，签名，迭代 3 实现）
- 分摊：`Allocator.allocate(total, weights)`（最大余数法，签名，切片 2 实现）
- 流水线：`PricingMode`、`StepOrder`（3 / 5 / 10 / 20 / 30 / 35 / 40 / 50 / 55 / 60 / 90）、`PriceStep`、`PriceContext`（接口，切片 2 实现）、`PricingEngine`（接口）、
  输入 `PriceLine`、`ShipToAddress`（toString 掩码）、`SplitGroup`，外部结果视图 `PromotionQuote`（营销 quote 映射）、`TaxResult`（税务按子单，含运费税与 REGULATORY_FEE、estimated），
  输出 `AmountDetail`、`PriceWarning`、`PriceResult`（行 / 子单 / 合计 / 明细 / 各子单税务计算 ID）
- 调用外部模块的步骤（取价、选仓预演、营销 quote、运费、税）在交易模块实现 `PriceStep`；本库只放纯计算步骤（落账、分摊、汇总与恒等式校验）

## 规则
- 各模块不自行四舍五入，分摊、可退上限、退款拆分一律调用本库。
- 金额、状态机相关分支覆盖率 ≥ 90%。
- 只能依赖 shop-common-core，不能依赖 shop-common（后者依赖 Spring）。
