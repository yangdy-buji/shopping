# 设计变更：中国站（vsshop.cn）

设计：23 页；实施进度：`docs/plans/cn-site.md`。编号在本文件内连续，引用写 cn-#N。用户 2026-12-02 批准（§7 十项都按建议）；设计在 `docs/design/01-总纲/23-中国站（vsshop.cn）.md`，已回写相关分页；用户同日决定上线前大步改动，C0 起立即开工（不等 12-18 冻结）。

| # | 变更 | 内容 | 方案 | 状态 |
|---|---|---|---|---|
| 1 | 去美国假设：金额多币种 | `Money` 接受任意 ISO 币种（按精度舍入，混币种运算抛异常）；站点参数 `shop.site.currency`；`Money.usd(` / 无币种 `Money.zero()` 按模块迁移并用 semgrep 收紧；写库显式带币种，表上 `DEFAULT 'USD'` 不改 | 23 页 §5.1 | `Money`、`SiteContext`、semgrep 与 common / trade / payment 迁移已实现（C0-2，细化见 #21）；其余模块 C0-3 |
| 2 | 去美国假设：业务日时区 | `shop.site.business-zone`；`BusinessDay` 读站点参数；禁止新写 `America/Los_Angeles`；profile `cn` 启动时检查残留的美西时区配置 | 23 页 §5.2 | 已批准，待实现 |
| 3 | 站点身份唯一来源与整体校验 | `shop.biz.site-identity` 显式设置；`SITE_AND_MODE`、`forExtensions` 回落、渠道缺省值与 `self.vsmall.2c` / `dropship.self.vsmall.2c` 字面量由它拼出；启动时校验本站点子树每个可下单身份的支付、物流、税绑定（细化见 #19） | 23 页 §5.3 | 已实现（C0-1） |
| 4 | 按 Host 拒绝非本部署域名 | `shop.site.hosts`；web-buyer 入口不在列表的 Host 返回 421 `COMMON_SITE_HOST_UNKNOWN`，不回落缺省站点；列表为空不校验（美国站不设），中国站列表含 `API_INTERNAL_URL` 等内部来源 | 23 页 §5.3 | 已批准，待实现 |
| 5 | 根绑定下移、profile `cn` 与种子数据 | 根 `2c` 的全部能力绑定（tax、messaging、logistics、ai、analytics、trend、publish）下移到 `vsmall.2c`，根只留场景包与平台默认包；`application-cn.yml` 在 `vsshop.2c` 上显式绑定支付、税、物流、短信，ai / analytics / trend / publish 不绑；中国站身份与 CNY 路由用普通迁移种入且缺省停用，中国站初始化脚本启用、并停用美国站身份、`2b` 子树与 B2B 开关、USD 路由；`site.icp-no`、`site.psb-no`、`site.service.*` | 23 页 §5.4 | 根绑定下移已实现（C0-1，美国站各身份合并结果由基线测试 `SiteBindingsSnapshotTest` 守护）；profile `cn`、种子与初始化脚本待实现 |
| 6 | 中国地址与单位 | spi-base `Address` 加 `district`、`regionCode`（小版本）；`user_address`、`delivery_order`、`ReceiverSnapshot` 加省市区与区划码列（只加不改）；`geo_region` 行政区划表与联动接口；选仓 `NEAREST_PROVINCE`；库里保持英制、中国站边界换算 | 23 页 §5.5 | 已批准，待实现 |
| 7 | 支付契约 1.1 | `MethodType` 加 WECHAT_PAY、ALIPAY；`FrontAction.Type` 加 WECHAT_JSAPI、QR_CODE、APP_PARAMS；收款请求加 `payerOpenId`、`clientType`；卡类最低额按币种配置；`ChannelRouter` 无规则的币种不回落 | 23 页 §5.6 | 已批准，待实现 |
| 8 | 微信支付 / 支付宝接入包 | `payment-wechatpay`（APIv3 JSAPI / 小程序 / Native / H5、回调验签解密、退款、对账单）、小程序发货信息上传、`payment-alipay`（手机 / 电脑网站支付、异步通知、退款、对账单） | 23 页 §5.6 | 已批准，待实现 |
| 9 | 物流契约 1.1 与快递鸟 | 契约随地址与币种扩展；`logistics-kdniao`（电子面单、轨迹推送、快递公司字典）与模拟服务；运费模板加按省区域；买家快递字典接口（G7） | 23 页 §5.7 | 已批准，待实现 |
| 10 | 价内含税 | 平台默认税引擎 `cn-inclusive`：应付不加税，按类目税收分类编码与税率（不设缺省，待确认纳税人类型）拆出价内税额写订单行 | 23 页 §5.8 | 已批准，待实现 |
| 11 | 电子发票 | 新契约 `shop-spi-invoice` 1.0、接入包 `invoice-nuonuo`（经 channel-tax 接入）、新业务模块 `invoice`（须批准，见 #18）；确认收货后开票、退款后红冲；事件 `InvoiceIssued`、`InvoiceReversed` | 23 页 §5.8 | 已批准，待实现 |
| 12 | 手机号验证码登录 | `otp_challenge.channel` 加 SMS；短信接入包 `messaging-aliyun-sms`；登录方式按站点参数 `auth.login-methods` | 23 页 §5.9 | 已批准，待实现 |
| 13 | 微信登录 | `user_identity.provider` 加 WECHAT（unionid），新表 `user_wechat_openid`；换码在 web-buyer（同 Google / Apple 登录），不新增渠道模块；首次登录绑定手机号并按手机号合并 | 23 页 §5.9 | 已批准，待实现 |
| 14 | 小程序 / App 请求头会话 | 同一套 Spring Session，会话 ID 可从 `X-Session-Token` 读；请求头方式跳过双提交 CSRF 但必须带 `X-Client-Type`；`X-App-Version` 低于下限返回 426（C3） | 23 页 §5.9 | 已批准，待实现 |
| 15 | 前端按部署固定语言 | `SUPPORTED_LOCALES` 构建期注入；`zh-CN.json` 母语审校；站点设置接口加币种、语言、时区、备案号、客服、登录方式；支付页 CSP 放行列表来自站点配置 | 23 页 §5.10 | 已批准，待实现 |
| 16 | 商品导出导入 | 后台导出商品 JSON、另一站导入为草稿（不带价格库存） | 23 页 §5.11 | 已批准，待实现 |
| 17 | 中国站部署 | 阿里云（先 compose 形态）、ACR、凭据管家注入 `secret:`；Passport 不可达时员工用 LOCAL；中国站 profile 集成测试组进全量门禁 | 23 页 §5.12 | 已批准，待实现 |
| 18 | 架构约束变更：新增业务模块 `invoice` | 一期架构约束与总纲调用矩阵新增 `invoice`（invoice → trade、invoice → channel-tax）；channel-tax 兼管电子发票；`ArchitectureRules` 与 Modulith 校验相应更新 | 23 页 §5.8、§7 第 7 项 | 已批准（用户 2026-12-02），待实现 |
| 19 | 实现细化：整体校验只校验配置、不含 2b；站点身份为进程级 | 启动校验（`app/site/SiteIdentityCheck`，Flyway 之后、Web 接请求之前，web / worker 都执行；一次性命令角色 `migrate`、`staff-import`、`site-init` 不执行）只看配置：`shop.biz.site-identity` 已设置；站点身份已登记且启用；站点子树内每个启用的商家与形态身份在 payment、logistics、tax 上提供方列表非空，且每个提供方的连接能解析（身份上的 `settings.<code>.connection`，否则默认连接或隐式沙箱连接）。**不检查包已加载、就绪**：接入包不是启动必需（非关键包初始化失败不阻止启动，platform-spi R1），就绪由健康检查反映。**不校验 `2b` 子树**：一个部署只服务一个站点，B2B 身份由 b2b 模块负责。站点身份是进程级只写一次的值（`common.site.SiteIdentity`，环境后处理器在启动早期写入），因为身份编码在领域代码的静态方法里拼；未经 Spring 的单元测试取美国站。中国站身份由迁移种下且缺省停用，改由命令角色 `site-init`（迁移之后、服务角色之前运行）启用，不再在应用启动后走后台接口，否则启动校验会挡住首次启动（23 页 §5.4）。以后中国站 profile 的集成测试（§5.12）要放在单独的 surefire 进程里：同一 JVM 的站点身份只能写一次 | 23 页 §5.3 | 已实现（C0-1），请用户复核 |
| 20 | 中国站域名改为 vsshop.cn | `vsmall.cn` 已被他人注册，用户 2026-12-02 告知已注册 `vsshop.cn`；中国站域名、23 页标题与文件名随之改；站点身份编码由 `vsmallcn.2c` 改为 `vsshop.2c`（站点段取站名，与 `vsmall.2c`、`voyageseek.2b` 一致；尚无代码与数据依赖旧编码） | 23 页全文 | 已改（文档与 C0-1 测试） |
| 21 | 实现细化：站点币种为进程级、C0-2 范围 | `common.site.SiteContext`（common-core）是进程级只写一次的值（与 `SiteIdentity` 同一机制，环境后处理器 `SiteEnvironmentPostProcessor` 按 `shop.site.currency` 写入，缺省 USD，`application.yml` 显式写 `USD`）：领域代码在静态上下文里拼金额，注入成本大（§8 留给实现者）。`Money` 只接受两位小数的币种（`Money.supported`），零位 / 三位小数先拒绝；原 `MoneyTest` 断言 EUR 被拒，按本条改为 JPY、BHD 被拒、EUR / CNY 可用。C0-2 迁移 common-core、common、trade、payment：新建金额 `Money.of(x, SiteContext.currency())`，写库 currency 列与空值回落用 `SiteContext.currencyCode()`；`.semgrep/money-explicit-currency.yml` 在这四处禁止 `Money.usd(` 与无参 `Money.zero()`。**留到 C3-1**（支付契约 1.1，cn-#7）：`CardMinimum`（卡类最低 $0.50 只对 USD）与 `ChannelRouter.DEFAULTS` 内置的 USD 路由——无规则的币种不回落是 C3-1 的内容 | 23 页 §5.1 | 已实现（C0-2），请用户复核 |
