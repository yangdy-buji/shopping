# 发布基线测试（全角色、全流程 E2E）

起草：2026-12-03。场景目录见 [scenarios.md](scenarios.md)，每轮结果见 [runs/](runs/)。

## 1. 目的

- 外部渠道已接上测试环境：Stripe 沙盒、PayPal 沙箱、EasyPost 测试模式（dev，2026-12-02～03）。在这个前提下，把零售站主流电商场景按角色、按流程统一列成一份目录，逐个验证。
- 目录同时作为**发布基线**：大的变更在上线（部署 staging / 生产）前，必须通过基线中的门禁层（T0）。
- 本目录**整合**已有材料，不另起炉灶：
  - full-e2e 的 8 条核心闭环与测试清单 1.1–12.6（[full-e2e-4a83d6b.md](../full-e2e-4a83d6b.md)）；
  - staging 全量走查 P / B / O / W / F / C …（[full-walk-2026-11-27.md](../full-walk-2026-11-27.md)）；
  - 运营 / 客服 / 财务 / 买家冒烟 UAT 剧本（[README](../README.md)）。

  每个场景的“来源”列写旧编号，便于对照历史结果。

## 2. 范围

| 在范围内 | 不在本目录（各有专门套件） |
| --- | --- |
| 美国零售站：买家、游客、自营运营、仓库、客服、客服主管、财务 ×2、合规、运维、管理员；开放平台（发品协议） | B2B 贸易站（`scripts/b2b/b2b_flows.py`、`chat_walk.mjs`，22 页）；中国站（微信支付、支付宝、快递鸟、发票：没有这些渠道的测试账号，快递鸟真实验证排在 C5-1）；供应链 CJ、选品、引流、AI 工作台（full-walk S / X / G / AI 章，Tier-1 之外按需走） |

## 3. 分层与通道

**层（Tier）**

- **T0 门禁层**：P0 场景为主，加少量回归风险高、跑得快的 P1；全部自动或半自动，共 47 个，dev 上一轮约 25–40 分钟（2026-12-04 第 1 轮 25 分钟；主要耗在等 EasyPost 测试轨迹签收、退货件签收与 3DS 放弃关单）（自动打单用 `--fast-label`）。大的变更上线前必须全部通过。
- **T1 完整层**：其余场景，包括人工走查与模拟通道。上线前（首发、每个大版本）跑一次；平时按改动范围抽跑。

**通道（Lane）**：决定场景对哪种外部服务验证。

| 通道 | 外部服务 | 能验证 | 环境 |
| --- | --- | --- | --- |
| 沙箱 | Stripe 沙盒（测试卡、ConfirmationToken 测试接口、Stripe Tax）、PayPal 沙箱（沙箱买家批准）、EasyPost 测试模式（真实地址校验、USPS 测试面单、轨迹自动推进到签收、测试运单号 EZ1000000001–EZ7000000007） | 主流程，以及渠道本身能造出的失败：卡被拒、余额不足、3DS、拒付（`pm_card_createDispute`）、退款异步失败（`pm_card_refundFail`）、地址校验失败、面单作废 | dev |
| 模拟 | stripe-mock、paypal-mock、easypost-mock 及其故障注入接口 | 沙箱造不出的：PayPal 退款 PENDING / FAILED、webhook 重放、渠道整体不可用、税务渠道故障降级、出库包裹退回发件人 / 丢件（测试面单的轨迹总是走到签收） | 见下 |

- 渠道配置是全局的：同一 provider 在一个环境里只有一套连接参数（`dev.secrets` 的 Stripe / PayPal / EasyPost 块）。所以 dev 不能同时跑两条通道。
- **模拟通道的环境**：dev 已改用沙箱，模拟通道的老脚本（`scripts/demo/e2e/*`、`iteration-*`）在 dev 上会失败，这是预期结果，不是回归。模拟通道只在 T1 跑，有两种做法：
  1. 约定窗口内把 dev 按三个 runbook（stripe-test-mode §4、paypal-test-mode §6、easypost-test-mode §4）切回模拟服务；跑完切回沙箱，并通知同机其他会话；
  2. 等 staging 改为沙箱之后，把模拟通道移到一个独立的 compose 项目。
  2026-12-06 按做法 1 跑过一轮（全部通过），步骤与注意事项见 `runs/2026-12-06-mock-lane.md`。
- 后续事项：staging 现在仍是模拟服务。上线前的最终基线应在 staging 用沙箱跑一遍（见第 7 节）。

**方式**

- 自动：脚本完成全部步骤和断言。
- 测试商品主图：基线与演示脚本缺省用买家站自带的 `/brand/home.webp`，买家站不会出现破图；设 `DEMO_PRODUCT_IMAGE`（Playwright 用例为 `E2E_PRODUCT_IMAGE`）可换成已上传的图片地址。
- 半自动：脚本完成全部步骤，只有一步依赖外部页面，例如 PayPal 沙箱买家批准。PayPal 沙箱结账登录不保留（关闭浏览器即失效，12-04 实测），所以每轮都要人在场：带 `BL_HEADED=1` 跑，脚本弹出浏览器后由协调人登录沙箱买家（最多等 15 分钟），登录后脚本自动点 Pay；或由协调人在自己的终端里设 `PAYPAL_SANDBOX_BUYER_PASSWORD` 再跑（只经环境变量，不落文件）。
- 人工：浏览器走查，结果填在本轮记录里。

## 4. 执行

```bash
python3 -u scripts/baseline/run.py --tier 0 --fast-label --totp-file ~/.config/yuanyuan/dev-admin-totp
```

- `--only BL-P01 --only BL-R01`：只跑指定场景，自动补前置（准备商品、买家与编排步骤）。`--list`：列出场景与方式。`--no-record`：调试用，不写入库记录。`--tier 1`：T1 里原为人工、已脚本化的 8 个场景（A04、A05、D06、P05、O05、L14、F06、C07，`bl_scenarios_t1.py`，每个场景自己造买家与订单，只依赖 BL-G01）；T1 其余自动场景仍用旧脚本抽跑，人工只剩 A07（上线后再测） 与半自动的 F05（R09 已脚本化，见 `bl_scenarios_t1b.py`；页面死链检查 `links.mjs`）。
- 结果写到两处：
  - `~/.cache/shop-baseline/<日期>-<sha>/`：`result.json`（含全部核对项）与 `record.md`；逐场景的过程输出看运行日志（建议重定向到同目录）；
  - [runs/](runs/) 下的同名 `.md` 记录，入库。人工场景与“待账号”场景的结论由协调人补在记录末尾。
- 前置条件：
  1. dev 已部署待测提交：执行器跑前、跑后各读一次 `shop-web-1` 的镜像标签（= 提交号），两次不一致则本轮作废；
  2. 没有其他会话在部署（`/tmp/shop-spi-gate.lock`）；
  3. Stripe 转发 `com.yuanyuan.stripe-listen` 在跑；
  4. hooks-dev 隧道（`shop-dev-hooks-tunnel`）在跑，用来接 PayPal / EasyPost 的 webhook。
- 买家：每轮新注册 6 个买家（`bl.<用途>.<后缀>@example.test`，验证码从 Mailpit 取），另有少量验证码请求（登录、限频场景）。同一 IP 发验证码每小时最多 20 次：两轮之间隔开一小时，或接受执行器遇 429 按 `retryAfterSeconds` 等待（最长约 15 分钟）。退款滥用按账号与合并身份（地址、设备）统计，所以每个买家用不同的真实旧金山地址加随机 `Ste` 号。
- 测试卫生：一轮结束（含中止）时统一收尾：运营取消本轮仍未发货的测试订单、下架本轮测试商品、恢复改过的开关与参数（发货冷静期、未付款超时等）。只用 `@example.test` 邮箱。

## 5. 门禁规则（何时必须跑、怎样算通过）

**必须跑 T0 的变更（“大的变更”）**，满足任一条即算（用户 2026-12-04 确认）：

1. 改动涉及交易主链路模块：`trade`、`payment`、`fulfillment`、`aftersale`、`inventory`、`promotion`、`settlement`、`user`（买家身份），`shop-pricing-core`，`web-buyer`、`web-hook`，或支付 / 物流 / 税务接入包（`shop-plugin-payment-*`、`shop-plugin-logistics-*`、`shop-plugin-tax-*`）；
2. 改动含数据库迁移，或 SPI 契约（`shop-spi-*`）、事件契约（`shop-events`）、`shop-common*`；
3. 买家站结算、支付、订单、售后页面（`frontend/buyer-web` 下 checkout / pay / orders / account/returns）；
4. 依赖大版本升级（JDK、Spring Boot、Next.js）或部署方式变化；
5. 每周四 staging 发布：上周以来累计改动满足上面任一条。

判定可以用 `scripts/baseline/needs_baseline.py <基线>..<提交>`，它复用 `scripts/ci/change_scope.py` 的路径分类。只改文档、只改 B2B / 中国站专属模块、只改管理后台展示的，不强制跑。

**通过标准**

- T0 中自动与半自动场景全部通过；
- T0 中的人工场景（少量，见目录“方式”列）有签字；
- 失败的 T1 场景已分级：P0 / P1 必须修复后复测，P2 / P3 可以带着上线，但要登记在本轮记录里；
- 本轮记录入库（`docs/uat/baseline/runs/`），提交号与部署的提交一致或是其祖先。

发布前检查表引用本节（[release.md](../../runbook/release.md) 第 3 节）。

## 6. 记录与缺陷

- 结果只记四种：通过、不通过、跳过（写原因）、待账号（缺测试账号或登录态，如 PayPal 沙箱买家）。T0 有待账号时本轮不算通过基线。
- 缺陷分级沿用 UAT：
  - P0：钱货账不一致、数据泄露、主链路不可用；
  - P1：功能错误且没有替代操作；
  - P2：一般问题；
  - P3：体验问题。
- 缺陷编号用 `BL-<轮次>-<序号>`，修复走正常 PR，设计变更照常回写。

## 7. 后续（不在本轮）

- staging 改为沙箱：EasyPost、PayPal 的 webhook 登记在 hooks-staging，Stripe 用沙盒的第二个 webhook 端点。之后上线前的基线在 staging 跑，dev 继续用于日常回归。
- 买了生产服务器之后，按 oncall.md 的“运营每周真实卡小额单”做生产冒烟，不属于本基线。
- **覆盖缺口：自寄退货的轨迹推进。** EasyPost 测试运单号（EZ1000000001–EZ7000000007）在一个环境里只能登记到一张售后单（同一运单号不能重复登记，系统正确行为），所以 BL-R02 每轮用唯一运单号、仓库直接验收；“填测试运单号 → tracker webhook 推进到签收 → 自动待验收”在 dev 上只验过一次（2026-12-03，`verify_easypost_more.py`），之后无法重跑。补法：模拟通道（easypost-mock 可重复推送）或新环境首次验证时跑一次。
- **对账只能对已结束的业务日。** BL-F03 对上一个洛杉矶业务日；那天渠道没有流水时记“跳过”。本轮当天订单的对账由次日的 BL-F07（T1）覆盖。
