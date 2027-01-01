# shop-spi-instant — 同城即时配送能力契约

> 规格：`docs/design/01-总纲/24-门店自提与即时配送.md` §6；变更 `docs/design-changes/cn-site.md` cn-#170；计划 `docs/plans/cn-instant.md`。

## 职责
叫骑手的服务商（快递鸟即时配送……）与平台之间的契约。只有接口、标准模型、能力枚举与原因码，不含实现。与快递契约 `shop-spi-logistics` 分开：快递是打面单、查轨迹，这里是询价、叫骑手、取消和骑手状态。

## 对外
- `InstantProvider`（`@SpiContract(capability = "instant", version = "1.0")`）：必备 `deliveries()`（询价、下单、取消试算、取消、查单），可选 `callbacks()`（状态推送）。
- 坐标一律 GCJ-02（`GeoPoint`），金额人民币 `Money`，重量千克；运力用标准码 `InstantCouriers`。
- 询价逐家返回：能送的在 `quotes`，不能送的在 `unavailable` 带原因（`InstantReasons`）。报价是预估，实际运费以推送或查单的 `fee` 为准。
- 下单结果 `InstantOrderOutcome`：`Created` / `Rejected`；超时、5xx、应答看不懂抛 `UNKNOWN_OUTCOME`，不得当作没下单。`clientOrderNo` 一次性，平台重叫骑手时换新号。
- 状态（`InstantStatus`）可能倒退：骑手取消后从已接单回到待接单，消费方不能假设只会往前走。
- 骑手姓名与电话只在 `InstantOrder.rider`，不进事件与日志。
- 加小费、骑手实时位置（快递鸟 2206–2209）还没进契约，要用时加小版本。
- TCK：`com.yuanyuan.spi.tck.instant.InstantProviderTck`（shop-spi-tck）。

## 依赖
shop-spi-base、shop-common-core。测试：`InstantContractTest`。
