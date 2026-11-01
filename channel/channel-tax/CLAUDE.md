# channel-tax — 税务渠道（Stripe Tax）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
税务渠道（Stripe Tax）。详见设计分页：06-交易（计价·计税步骤）；专题 01-系统交互 §1（channel 的 tax 子包）；非功能与安全基线 §4（Stripe Tax 降级）。

## 包结构
- `com.yuanyuan.channel.tax.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.channel.tax` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.channel.tax.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 2 切片 0 契约（实现随切片 2）。设计：06-交易“计价流水线（Java）”TaxProvider；专题“价格与金额一致性”§4.3（TAX、REGULATORY_FEE）；非功能与安全基线 §4；`docs/design-changes/iteration-2.md` #12、#13。
- `TaxProvider`（只被 trade 调用，ArchUnit 守护）：
  - `quote(TaxRequest)`：按拆单分组（子单）各算一次（Stripe Tax 一次计算只有一个发货地）；返回各分组 calculationId、行税、运费税、州规定费用；引擎超时 / 不可用按州基础税率（sys_config）估算并 `estimated = true`，不拒单
  - `commit(calculationId, orderNo)`：支付成功后按子单提交为税务交易，幂等键 calculationId
  - `reverse(orderNo, refundNo, lines)`：按行冲回（运费行 lineRef = SHIPPING:{子单号}），幂等键 refundNo
  - 改地址 `adjust` 随迭代 3
- `TaxError`（CHANNEL_TAX_*）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-tax）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取
