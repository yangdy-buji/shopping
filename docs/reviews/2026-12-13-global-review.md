# 全局代码 review 第二轮（2026-12-13）

基线 `44fb92190`（main）。用户要求从稳定性、性能、安全、易读、易用几方面整体 review 并修复，超大类与方法按职责拆分。

**范围与方法**：上一轮（`2026-12-06-global-review.md`，10 路评审）的高、中优先级与拆分清单已全部修完。这一轮不重复那 10 路，只看三块：
1. 上一轮没有单列的安全面（逐项对照代码，见第五节）；
2. 上一轮明写“未做 / 部分已修”的遗留项；
3. 正在进行的超长方法拆分（PR #448–#458）中发现的疑似缺陷。

每条标「已核」（对照代码确认）或「待核」（只读到线索）。冻结（2026-12-18）前只合低风险的缺陷修复与安全项；拆分与大改按小 PR 走，范围请用户确认。

## 一、冻结前建议修（低风险）

| # | 类别 | 问题 | 位置 | 改法 | 状态 |
|---|---|---|---|---|---|
| R1 | 性能（已核） | 支付结果页每 2 秒轮询一次，每次都翻买家订单列表（最多 20 页 × 50 条）找同一父单的子单；订单多的买家每次轮询扫上千张子单 | `web-buyer/.../trade/OrderController.java` `subOrderNos` | 交易新增 `BuyerOrderApi.subOrderNos` 按父单直接取（归属与 `checkPayable` 同一判定） | 已修（#1001，分支 `fix/review-1213-payment-result`） |
| R2 | 稳定性 / 资金（已核） | `RefundEngine.apply` 在锁退款单之前普通读尝试行，失败分支用这份锁前快照判断“是否已成功”。同一尝试的成功与失败几乎同时到达时，失败事务等锁期间成功已提交，拿锁后条件更新影响 0 行，但快照仍是 PROCESSING，于是不登记 `FAILED_AFTER_SUCCEEDED` 退款异常待办（钱可能没退到买家而后台看不到） | `payment/application/RefundEngine.java` `apply` | 库是 READ COMMITTED（`application.yml` `transaction-isolation`），锁退款单之后重读一次尝试行即可 | PR #448 拆分时发现；该文件在 #448 内，等它合并后修 |
| R3 | 展示（待核） | `CheckoutViews.hintsFor` 注释说同一卖家多个分组时包邮凑单提示只放第一个分组，但 `hintedSellers` 在每个分组的循环里新建，实际每个分组都带 | `trade/application/checkout/CheckoutViews.java` | 把集合提到循环外；补用例 | PR #451 拆分时发现；等 #451 合并后修 |
| R4 | 稳定性 / 中国站（待核） | `SiteInitService` 同一个键同时出现在 `sys-config` 与 `sys-config-initial` 时，第二步用的是第一步写入前的快照（version = 0），可能乐观锁冲突或按旧值判断 | `app/.../site/SiteInitService.java` | 第二步前重读；补用例 | PR #457 拆分时发现；等 #457 合并后修 |
| R5 | 安全 / 依赖 | 开着的依赖升级：bcprov 1.86 → 1.87（#160，修了 RSA X9.31 / ISO 9796-2 验签失败后仍保留消息、PBE 迭代次数无上限等）、nginx 1.31.7 → 1.31.10（#323，后台镜像）；stripe-java 34.0 → 34.2（#219）、AWS SDK BOM（#223） | dependabot PR | #160、#323 风险低，建议冻结前合；#219 在支付主链路，合前跑支付链路集成测试 | 待用户决定 |

## 二、冻结后再做（中）

| # | 类别 | 问题 | 位置 | 建议 |
|---|---|---|---|---|
| M1 | 稳定性 / 资金 | 长期处理中的退款没有时限告警：兜底任务每 10 分钟查一次，渠道一直回 PENDING 就一直查，没有待办或告警（上一轮 #831 未做的一项） | `PaymentCompensation.queryStaleRefunds`、`RefundMapper.findStaleAttempts` | 处理中超过阈值（`sys_config`，如 7 天）登记退款异常待办并计指标 |
| M2 | 稳定性 / 中国站 | 支付宝每次点支付都取消旧尝试另签；买家若在旧链接付了款且通知丢失，只能靠日对账发现（上一轮未做） | `CheckoutPaymentService` 支付宝分支 | 中国站上线前打开 `payment.reconcile.alipay`（缺省关）；或取消旧尝试时向支付宝关单。**已实现**（iteration-5 #1003）：关单本来就有（`AlipayPayments.cancel` 先查后 `alipay.trade.close`），缺口是旧地址还没打开时支付宝上没单可关；改为中国站 site-init 首次运行打开支付宝、微信支付日对账（`flags-on-initial`） |
| M3 | 稳定性 | AI 批处理 `submitBatch` 先调服务商再落库，落库失败会留下没人管的服务商批次（上一轮 #837 未做的一项） | `agent/application/AiBatches.java` | 先落 PENDING 行再提交；文件在 #458 内，等它合并 |
| M4 | 正确性 / 中国站 | 后台代客改地址没带区县与区划码（上一轮 #836 留下的） | `web-admin/.../trade/OrderAdminController.java` | 文件在 #440 内，等它合并 |
| M5 | 易用 / 性能 | 管理后台路由全部静态引入，打成一个约 3 MB 的包，首屏要下完整个后台 | `frontend/admin-web/src/router.tsx`（104 个 import） | 改为按需加载（react-router `lazy`）；上一轮加了出错页但没做按需加载 |
| M6 | 安全（低，待核） | 发布预热对变体的落地页 / 短链发 HEAD 请求、跟随重定向，没有走 `SafeImageFetcher` 的内网地址拦截。链接应来自后台运营配置（未逐一核对来源），风险低 | `growth/application/PrewarmService.java` | 不跟随重定向，并复用内网地址判定 |

## 三、超大类与超长方法拆分

上一轮拆分清单（#871–#911）已完成。清单外约 70 个超过 80 行的方法，另一个会话已在拆（PR #448–#458，设计变更 #921–#991，纯重构、按模块各一个 PR，门禁进行中）。这一轮不另起一套拆分，以免冲突；这 11 个 PR 合并后重新统计剩余的超长方法与 660 行以上的类，再按模块出小 PR。冻结前是否合这 11 个 PR 请用户决定（纯重构、单测通过，但覆盖交易、支付、售后等主链路）。

## 四、规范来源不一致

Roo shopping 空间的全局规范 v3 写的是 JDK 21、分支名 `feat/T<任务号>-短名`、每张业务表带 `workspace_id` 并启用行级安全（DB-002），与本仓库（JDK 25、Conventional Commits 分支、单租户 MySQL）不符。本次按仓库 `CLAUDE.md` 执行；建议在 Roo 为 shopping 登记应用覆盖，或把这三条标为不适用。

## 五、已核、未发现问题的安全面

- 管理接口缺省拒绝：`AccessInterceptor` 对 `/api/admin/**` 没有权限声明的接口直接 403，路径按规范化后判断。
- SQL 注入：主代码没有 MyBatis `${}` 拼接。
- SSRF：发品抓图、素材转存都经 `SafeImageFetcher`（自定义 DNS 解析、只解析一次并固定连接地址、逐跳复查重定向、拦截内网 / 链路本地 / 100.64/10 / NAT64 等）。
- 买家越权：带单号的买家接口（订单、售后、站内信、券详情、物流）都把当前买家传给领域层校验归属。
- 回调验签：微信支付（签名 + 时间戳容差）、支付宝（RSA2 + app_id / seller_id）、Stripe、PayPal、快递鸟、EasyPost 都在接入包内验签。
- 验证码：发送有冷却与风控，校验先原子占用一次尝试再比对，挡住并发猜码。
- 前端：`dangerouslySetInnerHTML` 只用于服务端净化过的详情 HTML、JSON-LD（转义 `<`）与本地生成的二维码 SVG；登录回跳与站内链接都校验以单个 `/` 开头。
- 响应头：`X-Frame-Options: DENY`、CSP `frame-ancestors 'none'`、HTTPS 下 HSTS；Cookie 缺省 Secure。
- 定时任务：除后台手动任务轮询外都带 ShedLock。
