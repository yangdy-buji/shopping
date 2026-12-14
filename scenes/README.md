# scenes — 场景包一览

场景包是横向复用的业务规则：每个包包含一条或几条**识别规则**（什么样的订单或商品算这个场景）和这个场景下各**扩展点**的实现（拆单规则、拣货指示等）。与 `plugins/` 下的接入包同一套打包、门禁与 TCK，同样随后端镜像进 `/app/plugins`；不对接外部服务，**没有连接、凭证与功能开关**。工程约定与新建方法见 [CLAUDE.md](CLAUDE.md)，接入包见 [`plugins/README.md`](../plugins/README.md)。

## 一个场景包什么时候生效

1. **包已加载**：镜像（或本机 `SHOP_PLUGINS_DIR`）里有它，启动日志有 `SPI package scene-<场景> … active`。
2. **业务身份启用了它**：`shop.biz.identities."[<身份>]".scenes` 列出场景编码，沿身份树向下继承；子身份写 `-<场景>` 停用（对它及其子身份生效，更下一级可再写 `<场景>` 重新启用）。改配置需重新部署。
3. **订单或商品命中识别规则**：标签（`tag:`）或属性（`attr:`）由运营、系统或买家在商品 / 购物车 / 订单上设置。

当前配置（`app/src/main/resources/application.yml`）：根身份 `2c` 启用全部三个，`"[2c]".scenes: [oversize, gift, lithium]`。因此美国站 `vsmall.2c` 与中国站 `vsshop.2c`（profile `cn` 没有停用）都生效；B2B 站是另一棵身份树 `2b`，不启用。

## 启动校验（比接入包严格）

- 配置启用了镜像里没有或加载失败的场景包时，**应用启动失败**（`enables scenes without an active scene package`）。所以本机直接跑 jar 时必须先 `scripts/collect-plugins.sh target/plugins` 并设 `SHOP_PLUGINS_DIR`。
- 两个场景包在同一个“取第一个”的扩展点（如 `SplitRule`）上都有实现、又在同一身份上同时启用时，须在 `shop.spi.scene-order.<扩展点简名>: [先, 后]` 声明先后，否则启动失败。目前只有 oversize 实现了 `SplitRule`，不需要声明。
- 运行时在后台「平台 → 扩展与接入」停用某个场景包后立即不再选中，平台默认实现照常执行。

## 包清单

| 目录 | 包 code | 场景编码 | 识别规则 | 做什么 |
|---|---|---|---|---|
| [shop-scene-oversize](shop-scene-oversize/README.md) | `scene-oversize` | `oversize` | `tag:plat.oversize` | 大件单独成组拆单；拣货单打两人搬运指示 |
| [shop-scene-gift](shop-scene-gift/README.md) | `scene-gift` | `gift` | `attr:plat.gift_order=true`、`attr:plat.packing_slip=GIFT` | 拣货单打礼品装箱单（不显示价格）指示 |
| [shop-scene-lithium](shop-scene-lithium/README.md) | `scene-lithium` | `lithium` | `tag:plat.lithium_battery` | 拣货单打锂电池贴标指示 |

拣货指示文本进拣货单 PDF（只支持 ASCII），所以是英文；同一行命中多条指示时按优先级（数字小的在前）排列。

## 参考
- 运维：[`docs/runbook/spi-plugins.md`](../docs/runbook/spi-plugins.md)「场景包」
