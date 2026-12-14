# _template — 包模板与加载探针

| 项 | 值 |
|---|---|
| 包 code | `template` |
| 提供方 | 无（`TemplateProvider` 不实现任何契约） |
| 关键包 | 否 |

## 作用
- **新建接入包的模板**：复制本目录为 `plugins/shop-plugin-<能力>-<提供方>`，按 [`plugins/CLAUDE.md`](../CLAUDE.md)「如何新建一个包」改 POM、包名与服务登记。
- **包加载链路的常驻探针**：随镜像进 `/app/plugins`。它没有契约、没有绑定，永远不会被业务调用；web / worker 启动日志里的 `SPI package template … active` 证明镜像里的包能正常加载。

## 启用条件
无条件：只要镜像（或本机 `SHOP_PLUGINS_DIR`）里有它就会加载。不需要任何 profile、配置项、凭证或功能开关，美国站、中国站、B2B 站都一样。

## 未启用或不可用时
不影响业务。若它加载失败，说明包加载链路本身有问题（镜像打包、类加载器、bmf 版本），其他包大概率也加载不了，先看启动日志里的 `failed to load` 原因。

## 参考
- 工程约定：[`plugins/CLAUDE.md`](../CLAUDE.md)「模板包 `_template`」
- 构建与核对：[`docs/runbook/spi-plugins.md`](../../docs/runbook/spi-plugins.md)
