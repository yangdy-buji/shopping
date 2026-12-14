# shop-scene-oversize — 大件场景

| 项 | 值 |
|---|---|
| 包 code | `scene-oversize` |
| 场景编码 | `oversize` |
| 识别规则 | `tag:plat.oversize`（商品行带“大件”标签） |
| 契约 | `shop-spi-scene`（场景包），无连接、无凭证 |

## 作用
- **拆单**（`OversizeSplitRule`，扩展点 `SplitRule`）：大件商品行按维度 `plat.oversize` 单独成组，与普通商品分开履约。
- **拣货指示**（`OversizeInstruction`，扩展点 `PickInstructionExt`，优先级 30）：拣货单该行打 `OVERSIZE, two-person handling: <商品标题>`。

## 启用条件
| 条件 | 说明 |
|---|---|
| 身份配置 | 身份或其祖先的 `scenes` 含 `oversize`。当前根身份 `2c` 已启用，美国站与中国站都生效；B2B（`2b`）不启用 |
| 停用 | 在某身份写 `scenes: [-oversize]`（对它及子身份生效），或后台「扩展与接入」停用包 |
| 数据 | 标签 `plat.oversize`（平台预置，布尔）打在商品、货源（offer）或订单行上，由运营或系统设置 |
| 功能开关 / profile | 无 |

## 未启用或不可用时
- 配置启用了它但包没加载：应用启动失败。
- 被停用或身份上 `-oversize`：大件不再单独拆组、拣货单没有两人搬运指示，走平台默认拆单。

## 参考
- [`scenes/CLAUDE.md`](../CLAUDE.md)、[`scenes/README.md`](../README.md)
