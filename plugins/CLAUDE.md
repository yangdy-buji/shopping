# plugins — 业务包（接入包、业务包）

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“业务包 → 打包与依赖方向”“第一层：类加载隔离”“生命周期”；计划 `docs/plans/platform-spi-master.md` R2（含总控补充 W5-4）；设计变更 `docs/design-changes/platform-spi.md` #213–#220、R5 门禁与 TCK #230–#238；运维 `docs/runbook/spi-plugins.md`。

## 职责
每个包一个 Maven 模块（`plugins/<模块>/`），产物是一个目录 `target/plugin/<code>-<版本>/` 与同结构的 zip，随后端镜像进 `/app/plugins`，运行时（`spi/shop-spi-runtime` 的 `SpiPackages`）启动时加载。包不进平台 classpath，平台代码不依赖任何包。

## 工程
- `plugins/pom.xml`（`shop-plugins-parent`）：聚合本目录的包模块，也是包模块（以及 `spi/test-plugins` 的测试包）的父 POM。打包配置放在 profile `bmf-plugin-package` 里，**以 `src/main/resources/META-INF/services/com.yuanyuan.bmf.plugin.BusinessPlugin` 存在为激活条件**（父 POM 自己、测试契约这类非包模块不激活）。package 阶段依次：
  1. `bmf-repackage-maven-plugin` 1.2.0 → `target/plugin-stage/<code>/` 与 `target/plugin-dist/<code>-<版本>.zip`（zip 里根目录是 `<code>/`）；
  2. `maven-resources-plugin` → `target/plugin/<code>-<版本>/`（镜像与本机运行用这个）；
  3. `build-helper-maven-plugin` → 把 zip 挂成本模块的 `type=zip` 制品（app 的集成测试以 test 范围依赖并解压）。
- 同一 profile 里的门禁（R5，platform-spi #230–#237）：
  - Enforcer `plugin-dependencies`（validate）：非 test 范围（含传递）的 `com.yuanyuan` 依赖只放行 `shop-spi-*`、`shop-common-core`（`shop-spi-base` 带进来）、`bmf` 与接入包公共库 `shop-plugin-kit`（#843）；`shop-spi-runtime` 一律禁止，`shop-spi-tck` 只能是 test 范围。test 范围不限。违规夹具 `spi/shop-spi-tck/src/test/enforcer-fixtures/`（`PackageDependencyRulesTest` 用嵌套 Maven 证明构建失败）。
  - TCK：自动以 test 范围加入 `shop-spi-tck`；普通单测阶段排除 `*TckTest`，package 之后的 `plugin-tck` 执行（integration-test）只跑 `*TckTest` 并经系统属性读 `target/plugin/<code>-<版本>/` 的真实清单；**没有 `*TckTest` 的包构建失败**；命令行 `-Dtest` 不影响这个执行。报告在 `target/surefire-reports-tck/`。
  - semgrep `.semgrep/spi-package-sandbox.yml`（门禁 semgrep 一道）：包的 `src/main` 里禁止 `System.exit` / `halt`、线程与线程池（含 `CompletableFuture.*Async`、`parallelStream`、`Timer`、`StructuredTaskScope`）、按字面量类名加载 `com.yuanyuan` 下非契约的类、`setAccessible(true)` 等压制访问检查。
- 包 code = bmf `installId` = 属性 `plugin.code`（必填，小写字母、数字、连字符，enforcer 校验）。运行时以 `plugin-manifest.json` 的 `installId` 为包 code，目录名不参与。
- 产物目录：
  ```text
  target/plugin/<code>-<版本>/
    plugin.jar                 包自己的代码
    lib/*.jar                  私有依赖（privateArtifacts），没有时为空目录
    plugin.properties          plugin.type、plugin.spiRequires、plugin.critical、plugin.requiredServices
    plugin-manifest.json       installId（= 包 code）、version、plugin.jar、libs
    plugin-dependencies.json   lib/ 里每个 jar 的坐标
    checksums.sha256
  ```

## 如何新建一个包
1. 复制 `plugins/_template` 为 `plugins/<模块>`（接入包命名 `shop-plugin-<能力>-<提供方>`，如 `shop-plugin-payment-stripe`），在 `plugins/pom.xml` 的 `<modules>` 里加上。
2. POM：改 `artifactId`、`description`、属性 `plugin.code`（如 `payment-stripe`）；`bmf-repackage-maven-plugin` 的 `configuration` 写：
   - `pluginType`：`connector`（接入包）/ `biz`（业务包）/ `scene`（场景包放 `scenes/`，见 `scenes/CLAUDE.md`）；
   - `spiRequires`：实现的每个契约一行 `shop-spi-<能力>:[主.次,下一个主版本)`，如 `shop-spi-payment:[1.0,2.0)`；
   - `critical`：唯一的支付提供方这类包写 `true`（加载失败时应用起不来）；
   - `privateArtifacts`：要进 `lib/` 的第三方库（如 `com.stripe:stripe-java`），**不列就不进 lib/**，运行时 `NoClassDefFoundError`。
3. 依赖：契约（`shop-spi-*`）、`bmf`、Spring、SLF4J 一律 `provided`；第三方库与接入包公共库 `shop-plugin-kit` 写普通依赖并列进 `privateArtifacts`。不得依赖 `shop-common`、`modules/*`、其他包（R5 用 Enforcer 拦）。
4. 代码：包名用 `com.yuanyuan.plugin.<code 去掉连字符>`（场景包 `com.yuanyuan.scene.<名>`；**不能**放在 `com.yuanyuan.spi`、`com.yuanyuan.common.model` 下——那是共享白名单，类会从平台加载）。所有类在同一个包根下（TCK 校验）；平台的 ArchUnit 规则禁止平台类引用 `com.yuanyuan.plugin|scene|testplugin` 下的类。包代码只能用契约（`com.yuanyuan.spi`，运行时与 TCK 除外）、`Money`、`Quantity`、`com.yuanyuan.common.model`、bmf、第三方库与 `lib/` 里带着的公共库 `com.yuanyuan.pluginkit`（TCK 的 ArchUnit 检查；`shop-common-core` 里的其他类如 `BizException` 也不行——它们不在共享白名单里）。
   - 提供方实现契约入口接口，登记在 `META-INF/services/com.yuanyuan.spi.CapabilityProvider`（ServiceLoader，需要无参构造）；
   - 一个 `BusinessPlugin` 子类登记在 `META-INF/services/com.yuanyuan.bmf.plugin.BusinessPlugin`（插件管理的加载单位；只提供能力时用空的子类，构造器里 `setName(<code>)`）；包里有业务扩展时在构造器里 `withBusinessExtension(身份, 优先级, 实现类…)`。
5. 测试：一个以 `TckTest` 结尾的类继承 `com.yuanyuan.spi.tck.PackageTck`（模板的 `TemplatePackageTckTest`）。实现了契约且该契约有可选能力时，覆盖 `contractSpecs()` 交出契约 TCK 的 `ContractSpec`（能力 → 端口），否则描述里不能声明能力。实现了契约就必须在 `spiRequires` 写它的范围（TCK 校验，契约版本与描述的 `contractVersion` 都要在范围内）。
6. 构建与核对：`./mvnw -B -pl plugins/<模块> -am verify`（TCK 在 package 之后跑，只跑到 test 阶段看不到），看 `target/plugin/<code>-<版本>/` 与 `plugin.properties`。本机试跑见 `docs/runbook/spi-plugins.md`。
7. 凭证：连接配置写 `credential-ref: secret:<路径>`，部署时在 secrets 文件里加 `SHOP_SECRET_<路径大写>`（runbook）；不要把密钥写进包或仓库。

## 接入包公共库 `shop-plugin-kit`（#843）
不是包（没有 `BusinessPlugin` 服务登记，打包 profile 不激活，`collect-plugins.sh` 不收），也不是契约：包名 `com.yuanyuan.pluginkit`，放接入包之间逐字重复的小工具——`PluginSettings`（连接参数 nonBlank / present / required / longValue / duration / baseUrl）、`RsaSha256`（PEM 或单行 Base64 密钥、SHA256withRSA）、`PluginText.limitCodePoints`、`PluginDigests`（hmac / constantTimeEquals）。
- 用法：包里写普通依赖 `com.yuanyuan:shop-plugin-kit` 并列进 `privateArtifacts`，随包私有打进 `lib/`（自己优先加载，不在共享白名单、不在平台 classpath）；写成 `provided` 或漏列时 TCK 报错。
- 只放与渠道无关、行为稳定的小工具：只依赖 `shop-spi-base`（provided）与 JDK，不起线程、没有静态可变状态，不出现在契约签名里。各家协议、签名串、金额换算、HTTP 客户端构建留在各包。
- 已迁移（#843 首批、#920 第二批）：全部接入包的连接参数读取（`ctx.setting(k).filter(非空白)` 一律写 `PluginSettings.nonBlank`）、根地址、超时、整数参数，以及 HMAC 与常量时间比较；新代码直接用公共库。不迁的：kdniao、nuonuo 的整数参数“非法值回落缺省”、smtp 的设置读取（语义不同）。改它走全量门禁（`change_scope.py` 当全局）。

## 已有的包
- 场景包在 `scenes/`（父 POM 链到本 POM，同一套打包、门禁与 TCK）：`scene-oversize`、`scene-gift`、`scene-lithium`（R4），见 `scenes/CLAUDE.md`。
- `_template`（code `template`）：见下节。
- `shop-plugin-payment-stripe`（`payment-stripe`，关键）、`shop-plugin-payment-paypal`（`payment-paypal`，关键）：支付接入包（M5，platform-spi #844、#845），app 的集成测试从 `target/payment-plugins` 加载（`application-test.yml`）。
- `shop-plugin-tax-stripe`（`tax-stripe`，非关键，提供方 `stripe-tax`）：Stripe Tax 接入包（M4，platform-spi #820–#829），同样从 `target/payment-plugins` 加载；包被停用或加载失败时平台按备用税率估算。
- `shop-plugin-messaging-smtp`（`messaging-smtp`，非关键，提供方 `smtp`）：SMTP 消息接入包（M1，platform-spi #860–#869），JavaMail 是包的私有依赖，同样从 `target/payment-plugins` 加载；包被停用或加载失败时邮件按临时故障进通知的重投。
- `shop-plugin-messaging-resend`（`messaging-resend`，非关键，提供方 `resend`）、`shop-plugin-messaging-ses`（`messaging-ses`，非关键，提供方 `ses`）：只实现消息契约 1.1 的回调端口（`EMAIL_FEEDBACK`，退信与投诉），不发信；TCK `MailFeedbackTck`（iteration-5 #1051）。SES 的 TCK 用运行时生成的自签证书和本机 HTTP 服务模拟 SNS，仓库里不放私钥。
- `shop-plugin-payment-wechatpay`（`payment-wechatpay`，非关键，提供方 `wechatpay`）：微信支付 APIv3 直连商户（中国站 C3-1b，cn-#30），JSAPI / Native、退款、回调验签解密、交易账单对账；JCA 签名、JDK HttpClient + 私有 Jackson；从 `target/payment-plugins` 加载；只在 profile `cn` 登记，见 `shop-plugin-payment-wechatpay/CLAUDE.md`。
- `shop-plugin-logistics-kdniao`（`logistics-kdniao`，非关键，提供方 `kdniao`）：快递鸟（中国站 C3-3a，cn-#33），电子面单（顺丰 PDF）、取消、轨迹订阅与即时查询、推送（一次多单、JSON 应答，物流契约 1.1）；JDK HttpClient + 私有 Jackson；只在 profile `cn` 登记，见 `shop-plugin-logistics-kdniao/CLAUDE.md`。
- `shop-plugin-logistics-sf`（`logistics-sf`，非关键，提供方 `sf`）：顺丰开放平台（cn-#126），预计送达与实际运费（物流契约 1.4）；JDK HttpClient + 私有 Jackson；只在 profile `cn` 登记，见 `shop-plugin-logistics-sf/CLAUDE.md`。
- `shop-plugin-instant-kdniao`（`instant-kdniao`，非关键，提供方 `kdniao-instant`）：快递鸟同城即时配送（cn-#170），询价、叫骑手、取消、查单、状态推送（即时配送契约 1.0）；JDK HttpClient + 私有 Jackson；只在 profile `cn` 登记，见 `shop-plugin-instant-kdniao/CLAUDE.md`。
- `shop-plugin-payment-alipay`（`payment-alipay`，非关键，提供方 `alipay`）：支付宝开放平台经典网关（中国站 C3-2，cn-#32），电脑 / 手机网站支付跳转、查单关单、退款、异步通知（回 success）、交易账单 zip 对账；JCA RSA2、JDK HttpClient + 私有 Jackson；只在 profile `cn` 登记，见 `shop-plugin-payment-alipay/CLAUDE.md`。
- `shop-plugin-invoice-nuonuo`（`invoice-nuonuo`，非关键，提供方 `nuonuo`）：诺诺电子发票（中国站 C3-4b，cn-#38），开蓝票（数电普票 / 专票）、按订单号查询；签名 HmacSHA1 自写、JDK HttpClient + 私有 Jackson；不声明红冲与推送；只在 profile `cn` 绑定，见 `shop-plugin-invoice-nuonuo/CLAUDE.md`。
- `shop-plugin-messaging-aliyun-sms`（`messaging-aliyun-sms`，非关键，提供方 `aliyun-sms`）：阿里云短信（中国站 C2-1，cn-#27），只有短信端口，POP 签名 v1 自写、JDK HttpClient + 私有 Jackson；同样从 `target/payment-plugins` 加载；只绑在中国站 `vsshop.2c`，见 `shop-plugin-messaging-aliyun-sms/CLAUDE.md`。
- `shop-plugin-logistics-easypost`（`logistics-easypost`，非关键，提供方 `easypost`）：EasyPost 接入包（M3，platform-spi #870–#879、#890），同样从 `target/payment-plugins` 加载；包被停用或加载失败时打单报渠道不可用（履约进重试与待办），地址校验跳过。
- `shop-plugin-support-stub`（`support-stub`，非关键，提供方 `stub`）：客服工具通用桩（M2，platform-spi #880–#889），同样从 `target/payment-plugins` 加载；包被停用或加载失败时 webhook 回 503、出站调用失败。
- `shop-plugin-analytics-posthog`（`analytics-posthog`，非关键，提供方 `posthog`）：PostHog 接入包（K2，platform-spi #431），JDK HttpClient + 私有 Jackson，不引 PostHog SDK；同样从 `target/payment-plugins` 加载；包被停用、加载失败或 PostHog 不可用时漏斗事件留在 analytics 发件箱退避重试，下单与支付不受影响。见 `shop-plugin-analytics-posthog/CLAUDE.md`。
- `shop-plugin-ai-claude`（`ai-claude`，非关键，提供方 `claude`）：Claude API 接入包（N1，platform-spi #502），官方 Java SDK 与 28 个传递依赖是包的私有依赖，同样从 `target/payment-plugins` 加载；平台只经 agent 模块的 `AiModelGateway` 调用，见本目录 `shop-plugin-ai-claude/CLAUDE.md`。
- `shop-plugin-trend-youtube`（`trend-youtube`，非关键，提供方 `youtube`）：YouTube 热度来源（X1，platform-spi #604–#606），只做验证与时间序列，JDK HttpClient + 私有 Jackson；同样从 `target/payment-plugins` 加载，包被停用或 YouTube 不可用时当天只少这一个来源。见 `shop-plugin-trend-youtube/CLAUDE.md`。
- `shop-plugin-publish-ayrshare`（`publish-ayrshare`，非关键，提供方 `ayrshare`）：Ayrshare 社媒发布（G3 主用，platform-spi #740 起），先查后发（history 按 notes 找变体）、Premium 档在 Ayrshare 后台连接账号；见 `shop-plugin-publish-ayrshare/CLAUDE.md`。
- `shop-plugin-publish-zernio`（`publish-zernio`，非关键，提供方 `zernio`）：Zernio 社媒发布（G3 备用），Idempotency-Key 头、连接链接授权；见 `shop-plugin-publish-zernio/CLAUDE.md`。两个发布包同样从 `target/payment-plugins` 加载（`GrowthPublishIntegrationTest`），JDK HttpClient + 私有 Jackson。
- `shop-plugin-supply-manual`（`supply-manual`，非关键，提供方 `manual`）：人工供应商（S4，platform-spi #350–#361），无状态、无私有依赖，运营录入经采购单续传状态带回；同样从 `target/payment-plugins` 加载，见本目录 `shop-plugin-supply-manual/CLAUDE.md`。
- `shop-plugin-supply-cj`（`supply-cj`，非关键，提供方 `cj`）：CJdropshipping 接入包（S5，platform-spi #362–#369），JDK HttpClient + 私有 Jackson；同样从 `target/payment-plugins` 加载，dev / staging 对接 `deploy/docker/cj-mock`，见 `shop-plugin-supply-cj/CLAUDE.md`。

## 模板包 `_template`（code `template`）
最小接入包：`TemplatePlugin`（空的 `BusinessPlugin` 子类）、`TemplateProvider`（只实现 `CapabilityProvider`，不实现任何契约）、两份服务登记、`TemplatePackageTckTest`（继承 `PackageTck`；不实现契约的包 TCK 不要求 `spiRequires`、不允许声明能力，platform-spi #235）。**随镜像进 `/app/plugins`**，作为包加载链路的常驻探针：没有契约、没有绑定，不会被调用；web / worker 启动日志 `SPI package template … active` 与 `SpiInvoker.packages()` 里的 ACTIVE 证明镜像里的包能加载（#216）。

## 规则
- 包代码不自建线程与线程池、不调用 `System.exit`、不反射访问 `com.yuanyuan` 下非 `spi` 的类、不压制访问检查（R5 的 semgrep 拦，误报行尾 `// nosemgrep: <规则 id>` 并写明原因）；跨边界只传契约类型与 JDK 类型。
- 用户可见文案不在包里写：包返回契约里的错误分类，平台按资源 key 出提示。
- 只跑到 test 阶段的 reactor 构建拿不到 zip（package 阶段才挂上）：app 的测试用 `verify`。
