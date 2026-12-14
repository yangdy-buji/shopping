# shop-scene-lithium — 锂电池场景

| 项 | 值 |
|---|---|
| 包 code | `scene-lithium` |
| 场景编码 | `lithium` |
| 识别规则 | `tag:plat.lithium_battery`（商品行带“含锂电池”标签） |
| 契约 | `shop-spi-scene`（场景包），无连接、无凭证 |

## 作用
拣货指示（`LithiumBatteryInstruction`，扩展点 `PickInstructionExt`，优先级 40）：含锂电池的商品行在拣货单上打 `LITHIUM BATTERY label required: <商品标题>`，提醒仓库贴锂电池标。

只管拣货单提示；面单上的危险品申报由物流接入包按商品信息处理（美国站见 `plugins/shop-plugin-logistics-easypost`）。

## 启用条件
| 条件 | 说明 |
|---|---|
| 身份配置 | 身份或其祖先的 `scenes` 含 `lithium`。当前根身份 `2c` 已启用，美国站与中国站都生效；B2B（`2b`）不启用 |
| 停用 | 在某身份写 `scenes: [-lithium]`（对它及子身份生效），或后台「扩展与接入」停用包 |
| 数据 | 标签 `plat.lithium_battery`（平台预置，布尔）打在商品、货源（offer）或订单行上，由运营或系统设置 |
| 功能开关 / profile | 无 |

## 未启用或不可用时
- 配置启用了它但包没加载：应用启动失败。
- 被停用或身份上 `-lithium`：拣货单不再有锂电池贴标指示。

## 参考
- [`scenes/CLAUDE.md`](../CLAUDE.md)、[`scenes/README.md`](../README.md)
