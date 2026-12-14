# shop-plugin-kit — 接入包公共库

**这不是一个包**：没有 `BusinessPlugin` 服务登记、不打包成插件目录、不进镜像的 `/app/plugins`，也没有提供方、连接或开关。

## 作用
放各接入包之间逐字重复、与渠道无关的小工具（包名 `com.yuanyuan.pluginkit`）：
- `PluginSettings`：读连接参数（非空、必填、整数、时长、根地址）；
- `RsaSha256`：RSA 密钥解析与 SHA256withRSA 签名 / 验签；
- `PluginText.limitCodePoints`：按码点截断；
- `PluginDigests`：HMAC 摘要与常量时间比较。

## 启用条件
不单独启用。需要它的接入包把它写成普通依赖并列进 `privateArtifacts`，它会作为私有依赖打进**该包自己的** `lib/`，由该包的类加载器加载。目前除 messaging-smtp、supply-manual 外的接入包都用它（以 `grep -rl pluginkit plugins/*/src/main` 为准）。

写成 `provided` 或漏列 `privateArtifacts` 时 TCK 报错（运行时会 `NoClassDefFoundError`）。

## 注意
- 只依赖 `shop-spi-base`（provided）与 JDK；不起线程、没有静态可变状态。
- 改它会影响所有使用方，门禁按全局改动走整套；改行为前先 `grep -r pluginkit plugins/*/src/main` 看清使用方。

## 参考
- [`CLAUDE.md`](CLAUDE.md)、[`plugins/CLAUDE.md`](../CLAUDE.md)「接入包公共库」
