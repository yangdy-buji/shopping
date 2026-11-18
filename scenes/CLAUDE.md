# scenes — 场景包

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“总览 · 三种包 · 场景包”“配置”；计划 `docs/plans/platform-spi-master.md` R4；设计变更 `docs/design-changes/platform-spi.md` #260–#268；运维 `docs/runbook/spi-plugins.md`。

## 职责
横向复用的场景规则，每个场景一个包：识别规则（什么样的订单或商品算这个场景）+ 这个场景下各扩展点的实现。由业务身份配置启用，沿身份树继承。

## 已有的场景包
| 模块 | 包 code | 场景 | 识别 | 实现 |
|---|---|---|---|---|
| `shop-scene-oversize` | `scene-oversize` | `oversize` | `tag:plat.oversize` | `OversizeSplitRule`（SplitRule，大件单独成组）、`OversizeInstruction`（PickInstructionExt，priority 30） |
| `shop-scene-gift` | `scene-gift` | `gift` | `attr:plat.gift_order=true`、`attr:plat.packing_slip=GIFT` | `GiftOrderInstruction`（10）、`GiftSlipInstruction`（20） |
| `shop-scene-lithium` | `scene-lithium` | `lithium` | `tag:plat.lithium_battery` | `LithiumBatteryInstruction`（40） |

app 的 `application.yml` 在根身份启用三者：`shop.biz.identities."[2c]".scenes: [oversize, gift, lithium]`。某身份停用写 `"[<身份>]".scenes: [-gift]`（对它及其子身份生效，更下一级可再写 `gift` 重新启用）。

## 工程
- `scenes/pom.xml`（`shop-scenes-parent`）的父 POM 是 `plugins/pom.xml`：打包（`target/plugin/<code>-<版本>/` 与 type=zip 制品）、Enforcer 依赖方向、TCK 执行与接入包完全相同（见 `plugins/CLAUDE.md`）。本 POM 给所有场景包统一加 provided 依赖：shop-spi-base、shop-spi-scene、bmf、spring-context。
- 镜像：`scripts/collect-plugins.sh` 收 `plugins/*` 与 `scenes/*`，门禁 images 一道的 `check-image-plugins.sh` 核对 `/app/plugins` 里都有。
- app 集成测试以 test 范围、type=zip 依赖三个场景包，解压到 `target/payment-plugins`（集成测试缺省包目录）与 `target/test-plugins`。

## 如何新建一个场景包
1. 复制一个现有模块为 `scenes/shop-scene-<场景>`，加进 `scenes/pom.xml` 的 `<modules>`；POM 改 `artifactId`、`description`、`plugin.code`（`scene-<场景>`），`pluginType` 保持 `scene`。
2. 代码放 `com.yuanyuan.scene.<场景>`：一个 `ScenePlugin` 子类（无参构造器里 `super(<包 code>, <场景编码>, List.of(<识别表达式>…), <实现类>…)`），登记在 `src/main/resources/META-INF/services/com.yuanyuan.bmf.plugin.BusinessPlugin`；实现类 `extends SceneExtension implements <扩展点>`，`@Extension(point, match, priority)`（priority 在 [0, 32768)）。
3. 实现的扩展点接口必须在 `com.yuanyuan.spi` 下（如 `com.yuanyuan.spi.ext.fulfillment.PickInstructionExt`）；平台模块里的扩展点要给场景包实现，先搬到 shop-spi-base 的 `com.yuanyuan.spi.ext.<领域>`。
4. 测试：`<名>PackageTckTest extends com.yuanyuan.spi.tck.scene.ScenePackageTck`（通用检查 + 场景检查，含引用的 `plat.*` code 已预置）。
5. 配置：在要启用的身份上加场景编码；若与已有场景包在同一个「取第一个」扩展点上都有实现，在 `shop.spi.scene-order.<扩展点简名>` 写先后，否则启动失败。
6. 平台模块里不能再留同样的实现（会与场景实现一起执行）。

## 规则
- 同 `plugins/CLAUDE.md`：不自建线程、不 `System.exit`、不反射访问平台类（semgrep `spi-package-sandbox` 覆盖 `scenes/**/src/main/**`）；只用契约、Money、Quantity、`common.model`、bmf 与第三方库。
- 拣货指示文本进拣货单 PDF（只支持 ASCII），是英文，不走资源文件，不含个人信息。
