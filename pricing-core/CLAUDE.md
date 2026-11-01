# shop-pricing-core — 计价核心

> 规格：专题“价格与金额一致性”；总纲 §11“金额分摊与尾差”。迭代 2 实现。

## 职责
计价流水线、Allocator（最大余数法分摊）、RefundCalculator。纯函数，无 Spring 依赖（maven-enforcer 与 ArchUnit 守护）；`Money`、`Quantity` 来自 shop-common-core。

## 规则
- 各模块不自行四舍五入，分摊、可退上限、退款拆分一律调用本库。
- 金额、状态机相关分支覆盖率 ≥ 90%。
- 只能依赖 shop-common-core，不能依赖 shop-common（后者依赖 Spring）。
