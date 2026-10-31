# shop-pricing-core — 计价核心

> 规格：专题“价格与金额一致性”；总纲 §11“金额分摊与尾差”。迭代 2 实现。

## 职责
计价流水线、Allocator（最大余数法分摊）、RefundCalculator。纯函数，无 Spring 依赖（ArchUnit 守护）。

## 规则
- 各模块不自行四舍五入，分摊、可退上限、退款拆分一律调用本库。
- 金额、状态机相关分支覆盖率 ≥ 90%。
- 待确认：Money 所在的 shop-common 依赖 Spring，见 `docs/design-changes/iteration-0.md` B 节。
