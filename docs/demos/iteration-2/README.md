# 迭代 2 退出演示记录（待协调人在 dev 执行后填写）

退出标准（docs/plans/iteration-2.md）：多商品、多仓拆单订单完成支付；未付订单 15 分钟后自动关单并释放库存；Stripe 测试环境中订单金额、税额与账本合同负债逐笔一致。

用户决定（设计变更 iteration-2 决定 #1）：开发期用 stripe-mock；用户提供 Stripe 测试 key 后切到真实测试环境（docs/runbook/stripe-test-mode.md）。

结论：**（待填写：全部达成 / 部分达成及原因）**

- 环境：dev（买家站 http://localhost:8000 ，管理后台 http://localhost:8001 ，Mailpit http://localhost:8025）
- 部署提交：`（待填写：git 短 sha）`；支付渠道：`stripe-mock v0.206.0` / `Stripe 测试模式`（二选一）；Stripe Tax：`关闭（州基础税率降级）` / `开启`
- 执行时间：`（待填写，UTC 与洛杉矶时间）`；执行人：协调人

## 过程

| 步骤 | 执行方 | 做法 | 结果 |
| --- | --- | --- | --- |
| 0. 环境就绪 | 协调人 | 部署包含切片 5 的 main（stripe-mock 随依赖启动、secrets 文件生成 STRIPE_WEBHOOK_SECRET）；确认 `docker ps` 有 shop-stripe-mock-1 | （待填写） |
| 1. 后台准备 | 演示脚本（管理后台接口） | 建两个不同州的仓（NJ、TX，编码带随机后缀）→ 类目 / 品牌 / 两个商品 → offer → 内容审核 → 设价 129.00 / 19.99 → A 只入 NJ 仓、B 只入 TX 仓 → 自动上架；读取平台配送默认运费模板（不修改） | （待填写） |
| 2. 买家下单 | 演示脚本（买家接口） | OTP 登录（验证码从 Mailpit 读）→ 科罗拉多地址 → 加购 A × 1、B × 2 → 结算（取价、选仓预演、运费、税、州规定费用、分摊）→ 提交 | 结算金额：（待填写）；子单数 2；同步确认（stripe-mock 为 FAILED / CHANNEL_ERROR，属预期，变更 #104） |
| 3. 支付 | 演示脚本模拟 Stripe / 浏览器测试卡 | stripe-mock：用 webhook 签名密钥自签 `payment_intent.succeeded` 投递 `/webhooks/stripe`；真实测试环境：浏览器用 4242 卡付款，`stripe listen` 转发 | webhook 200 PUBLISHED；两张子单待发货；两仓扣减；确认邮件一封 |
| 4. 账本核对 | 演示脚本（`/settlement/ledger`） | 父单收款凭证、每张子单 OrderPaid 凭证 | 见下方核对表 |
| 5. 超时关单 | 演示脚本 + worker 任务 `trade.pay-timeout-close` | 另一单不付款；默认真实等待 15 分钟（+ 1 分钟宽限、任务每分钟）；或 `--fast-timeout` 临时把 sys_config `trade.pay-timeout` 调为 PT2M（下单后立即恢复，变更 #103） | 关单用时：（待填写）；关闭原因 PAY_TIMEOUT；两仓预占释放 |
| 6. 税务补算（stripe-mock 阶段只看登记） | worker 任务 `trade.tax-recalc` | `/api/admin/v1/settlement/tax-recalc?orderNo={父单号}` | stripe-mock：两张子单 PENDING（ENGINE_UNAVAILABLE）；真实测试环境开启 Stripe Tax 后：COMMITTED 与差异 |

## 执行命令

```bash
# dev（默认真实等待约 17 分钟关单）；管理员密码与 webhook 密钥从 ~/.config/yuanyuan/dev.secrets 读取，TOTP 同 E2E（DEMO_ADMIN_TOTP_SECRET / E2E_ADMIN_TOTP_SECRET 或 .e2e-auth/admin-totp）
scripts/demo/iteration-2.py | tee /tmp/iteration-2-demo.md
# 或缩短关单等待
scripts/demo/iteration-2.py --fast-timeout
```

脚本输出 Markdown 核对表（不含任何密钥），把输出粘贴到下面两节。

## 核对表（脚本输出）

| 核对项 | 期望 | 实际 | 结果 |
| --- | --- | --- | --- |
| 多仓拆单：子单数 | 2 | | |
| webhook 验签与收件 | 200 PUBLISHED | | |
| 父单已支付：子单状态 | WAIT_SHIP, WAIT_SHIP | | |
| NJ 仓扣减（committed） | 1 | | |
| TX 仓扣减（committed） | 2 | | |
| 订单确认邮件（按父单一封） | 1 | | |
| 父单收款：借 渠道清算 = 应付 | 父单应付 | | |
| {子单} 借贷平衡 / 合同负债 = 商品与运费净额 / 应交销售税 = 税 + 州规定费用 | 逐张子单 | | |
| 待匹配收款在父单上抵消为 0 | 0 | | |
| 下单后两仓预占增加 | NJ +1，TX +2 | | |
| 子单关闭原因 | PAY_TIMEOUT | | |
| 关单后两仓预占释放 | NJ −1，TX −2 | | |

## 账本逐笔（子单）

| 子单 | 实付 | 商品与运费净额 | 合同负债（贷） | 税 + 州规定费用 | 应交销售税（贷） | 借贷平衡 |
| --- | --- | --- | --- | --- | --- | --- |
| | | | | | | |

## 真实 Stripe 测试环境（用户提供测试 key 后补充）

| 核对项 | 订单侧 | Stripe Dashboard | 一致 |
| --- | --- | --- | --- |
| 父单应付 / PaymentIntent 金额 | | | |
| 子单 1 税额 / Tax Transaction | | | |
| 子单 2 税额 / Tax Transaction | | | |
| 3DS 卡（4000 0027 6000 3184）验证成功 / 失败后重新支付 | | | |

## 演示中发现的问题

- （待填写）
- 切片 5 全链路集成测试与本地预演中已发现并修复：dev / staging 的 stripe-mock 从未启动、STRIPE_WEBHOOK_SECRET 为空导致 webhook 全部验签失败、buyer-web 镜像无法注入 Stripe 可发布密钥（变更 #102）；结算页“支付未配置”时 Pay 按钮仍可点（#105）

## 复现

- 自动化：`app` 的 `TradeChainIntegrationTest`（MySQL + Redis + stripe-mock + Mailpit，不用替身，CI 每次运行）
- 前端：`frontend/buyer-web/e2e/checkout.spec.ts`（需真实后端与 Mailpit，见文件头）
