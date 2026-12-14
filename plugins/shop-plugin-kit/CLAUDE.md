# shop-plugin-kit — 接入包公共库

> 变更 iteration-5 #843（全局 review 决定 4，方案见 `docs/reviews/2026-12-06-global-review.md` 第六节）；规范“商业能力 SPI 与业务身份规范”的“打包与依赖方向”；用法见 `plugins/CLAUDE.md`。

## 职责
接入包之间逐字重复的小工具，包名 `com.yuanyuan.pluginkit`：
- `PluginSettings`：连接参数读取——`nonBlank`、`present`、`required(ctx, key, 渠道名)`（缺失抛 `SpiException.authFailed("<渠道名> setting missing: <key>")`）、`longValue`（非整数抛 NumberFormatException）、`duration`（纯数字按毫秒，否则 ISO-8601）、`baseUrl`（去掉首尾空白与末尾所有斜杠）。
- `RsaSha256`：PKCS#8 私钥 / X.509 公钥解析（带 PEM 头尾或单行 Base64，也接受带 `RSA` 字样的头；失败消息由调用方给出），SHA256withRSA 签名、验签（验签失败一律 false）。
- `PluginText.limitCodePoints`：按码点截断，null 安全。
- `PluginDigests.hmac(算法, key, data)`：HMAC 原始摘要（编码与签名串拼法留在各包；算法不可用抛 `IllegalStateException("<算法> unavailable")`）；`constantTimeEquals`：常量时间比较（UTF-8 字节），null 为 false。

## 规则
- 不是包、不是契约：没有 `BusinessPlugin` 服务登记，不进镜像的 `/app/plugins`；接入包把它当私有依赖打进各自 `lib/`。
- 只依赖 `shop-spi-base`（provided）与 JDK；不起线程、没有静态可变状态（运行在各包的类加载器里）；类不出现在契约签名里。
- 改行为前看清使用方（`grep -r pluginkit plugins/*/src/main`）：各包的异常消息、对外行为要保持不变。

## 依赖
provided：shop-spi-base。测试：shop-spi-tck（`TckCallContexts`）。

## 测试
`PluginKitTest`。使用方的行为由各接入包自己的单测与 TCK（从真实产物加载）覆盖。
