# shop-scene-gift — 礼品单场景

| 项 | 值 |
|---|---|
| 包 code | `scene-gift` |
| 场景编码 | `gift` |
| 识别规则 | `attr:plat.gift_order=true`（礼物订单）、`attr:plat.packing_slip=GIFT`（某行选了礼品装箱单） |
| 契约 | `shop-spi-scene`（场景包），无连接、无凭证 |

## 作用
在拣货单上提示仓库放不带价格的礼品装箱单（扩展点 `PickInstructionExt`）：
- `GiftOrderInstruction`（优先级 10）：整单是礼物订单时打 `GIFT ORDER: gift packing slip, no prices`。
- `GiftSlipInstruction`（优先级 20）：买家给某一行选了礼品装箱单时该行打 `GIFT SLIP, no prices: <商品标题>`；整单已是礼物订单时不重复打。

## 启用条件
| 条件 | 说明 |
|---|---|
| 身份配置 | 身份或其祖先的 `scenes` 含 `gift`。当前根身份 `2c` 已启用，美国站与中国站都生效；B2B（`2b`）不启用 |
| 停用 | 在某身份写 `scenes: [-gift]`（对它及子身份生效），或后台「扩展与接入」停用包 |
| 数据 | 属性 `plat.gift_order` 由买家在购物车 / 订单上设置；属性 `plat.packing_slip`（STANDARD / GIFT）由买家或运营在货源、购物车行、订单行上设置。两者都是平台预置属性 |
| 功能开关 / profile | 无 |

## 未启用或不可用时
- 配置启用了它但包没加载：应用启动失败。
- 被停用或身份上 `-gift`：拣货单不再有礼品装箱单指示，仓库可能按普通装箱单（带价格）发货。

## 参考
- [`scenes/CLAUDE.md`](../CLAUDE.md)、[`scenes/README.md`](../README.md)
