# 迭代 3 退出演示记录（2026-11-02）

退出标准（docs/plans/iteration-3.md）：

- A. 下单 → 自动打单 → 出库 → 签收 → 退货自动批准 → 寄回 → 到仓退款，账本、库存、订单状态全部正确；
- B. 冷静期内取消订单立即退款；
- C. 满减加券的订单部分退货后退款金额正确。

用户决定（设计变更 iteration-3 决定 #1、iteration-2 决定 #1）：开发期 EasyPost 用本地模拟服务 easypost-mock、Stripe 用 stripe-mock；拿到测试 key 后按 docs/runbook/easypost-test-mode.md、stripe-test-mode.md 切换。

结论：**三个场景在本地预演环境全部通过（70 / 70 项）；全链路集成测试 `FulfillmentReturnChainIntegrationTest` 通过。dev 上的正式演示尚未执行**，原因见“dev 演示状态”（外部条件：dev 管理员 TOTP 密钥不在本机；本分支的 #140 修复合并部署前，dev 上 C 场景会卡在付款）。

## dev 演示状态

| 条件 | 状态 | 说明 |
| --- | --- | --- |
| dev 部署了含售后 / 客服的 main | ✅ 2026-11-02 04:40 UTC 起（镜像 `shop-app:8d73e5b`） | 之前 #43 合并后 deploy-dev 失败：售后的 `AftersaleFlow` 依赖 `CsCaseInternalApi`，客服切片合并前 main 没有这个 Bean，所有角色（含 migrate）启动失败，dev 停在 `4c54109`（无售后）。#44 合并后恢复 |
| dev 管理员可登录 | ❌ | 演示脚本与 E2E 需要管理员 TOTP 密钥（DEMO_ADMIN_TOTP_SECRET / E2E_ADMIN_TOTP_SECRET 或 frontend/buyer-web/.e2e-auth/admin-totp）。dev 管理员已在迭代 2 演示时绑定 TOTP，本机找不到该密钥（主仓库与各 worktree 都没有 admin-totp，admin-state.json 会话已过期）。不绕过 MFA |
| #140 修复已部署到 dev | ❌（本分支合并后自动部署） | dev 的 EVENT_PUBLICATION.serialized_event 仍是 VARCHAR(4000)：C 场景的订单（两行 + 满减 + 券）付款后 OrderPaid 登记失败、整笔回滚，订单停在待支付 |

上面两项满足后，在 dev 上执行（约 6 分钟）：

```bash
# 管理员密码与 Stripe webhook 密钥从 ~/.config/yuanyuan/dev.secrets 读取；TOTP 用 DEMO_ADMIN_TOTP_SECRET 或 --totp-file
DEMO_ADMIN_TOTP_SECRET=… scripts/demo/iteration-3.py --fast-label | tee /tmp/iteration-3-demo.md
```

把输出的核对表替换到下面“核对表”一节，并把结论改为 dev 结果。

## 本地预演环境（本次实际执行）

- 后端：本分支 + 客服切片（feat/i3-cs，当时尚未合并）构建的 `shop-app.jar`，本机 `--spring.profiles.active=web,worker,local`（worker 的自动打单任务真实运行）
- 依赖：`docker run` 起的独立容器（前缀 `i3reh-`，不属于 compose 项目 shop / shop-staging）：MySQL 8.4、Redis 7.4、stripe-mock v0.206.0、Mailpit v1.31.6、easypost-mock（本仓库镜像，webhook 自签投递到本机后端）
- 演示脚本：`scripts/demo/iteration-3.py --fast-label` 加隐藏参数 `--rehearsal-backend / --rehearsal-mailpit / --rehearsal-easypost / --rehearsal-project i3reh`（只允许 dev 的 shop 或预演的 i3reh，不能指向 staging）
- 执行时间：2026-11-02 04:44–04:50 UTC；执行人：切片 6 Agent

## 过程

| 步骤 | 执行方 | 做法 | 结果 |
| --- | --- | --- | --- |
| 0. 环境检查 | 演示脚本 | 后端是否部署售后（/api/buyer/v1/aftersales 404 即中止）；easypost-mock 健康；只删除 Redis 的 pay:fail:* / pay:block:* 计数键（stripe-mock 指纹固定导致的付款风控累计，迭代 2 #104，变更 #141） | 删除 6 个计数键 |
| 1. 后台准备 | 演示脚本（管理后台接口） | 建 NJ 仓（08817）、类目 / 品牌、水壶 $129.00（3 lb）与滤芯 $25.00（1 lb），卖家包邮退 → 内容审核 → 设价 → 各入库 20 → 自动上架 | 两个商品上架 |
| 2. B 冷静期取消 | 演示脚本（买家接口） | 新买家 OTP 登录 → 水壶 × 1 下单 → 自签 payment_intent.succeeded → 订单页 CANCEL_AFTER_PAY → 取消 | 约 1 秒内：售后系统单拦截（发货单 INTERCEPTED，未买面单）→ stripe-mock 原路退款 141.02 → 子单 CLOSED / FULL；库存释放；收入未确认、退款全部冲合同负债 |
| 3. 调短冷静期 | 演示脚本（PUT /fulfillment/settings） | 发货设置冷静期 30 → 1 分钟（只影响之后建的发货单，变更 #142） | 演示结束后恢复为 30 分钟 |
| 4. A 正向 | worker 任务 + 演示脚本 | 新买家下单付款 → `fulfillment.auto-label` 自动打单（easypost-mock 面单）→ 后台扫码出库 → `/_mock/trackers/{运单号}/advance` 推进揽收、签收（模拟服务自签 webhook） | 自动打单约 90 秒；出库 committed −1、SHIPPED、发货时合同负债 136.99 全部转收入；签收 delivered_at |
| 5. A 逆向 | 买家接口 + 后台接口 | 退货申请（不再需要、预付面单）→ 政策内自动批准 → 退货面单 → 推进揽收（退款额 > $100，不首扫即退）→ 签收（签收地 = 退货仓 08817）→ 后台验收可二次销售 | 到仓后退款 132.74（商品 + 税，运费不退）；stripe-mock 退款成功；回补可售 +1；订单 SHIPPED / PARTIAL；退款冲收入 129.00、冲应交税 3.74 |
| 6. C 满减 + 券 | 后台接口 + 买家接口 | 满 100 减 10 活动与 $5 券（范围只含两个演示商品，演示后 ENDED）→ 新买家领券 → 水壶 × 1 + 滤芯 × 2 下单（满减 10.00、券 5.00）→ 打单、出库、签收 → 退滤芯 1 件 | 滤芯行明细 50.00 − 2.79 − 1.40 + 1.33 = 47.14，退 1 件 = 23.57（向下取整）；首扫即退 23.57；满减 −1.39、券 −0.70 按比例拆回；营销记已退分摊；券仍 USED；补验收回补 +1、不重复退款 |
| 7. 巡检 | 演示脚本（只读） | trade_consistency_diff 中演示订单的记录（任务每日 03:00 洛杉矶运行，变更 #144） | 0 条；链路末尾调用巡检服务断言零差异由全链路测试覆盖 |

## 核对表（脚本输出，本地预演）

| 场景 | 核对项 | 期望 | 实际 | 结果 |
| --- | --- | --- | --- | --- |
| B | 子单数（同仓不拆单） | 1 | 1 | ✅ |
| B | 付款 webhook（自签 payment_intent.succeeded） | 200 PUBLISHED | 200 PUBLISHED | ✅ |
| B | 付款后订单状态 | WAIT_SHIP | WAIT_SHIP | ✅ |
| B | 付款后库存 committed +1 | 1 | 1 | ✅ |
| B | 订单页：冷静期内可一键取消（CANCEL_AFTER_PAY） | True | True | ✅ |
| B | 取消请求 | 204 | 204 | ✅ |
| B | 子单状态 / 退款状态 | CLOSED / FULL | CLOSED / FULL | ✅ |
| B | 子单已退 = 实付（商品 + 税 + 运费全退） | 141.02 | 141.02 | ✅ |
| B | 售后系统单（BUYER_CANCEL_IN_COOLING） | REFUNDED | REFUNDED | ✅ |
| B | 支付退款单（stripe-mock 原路退款） | SUCCEEDED 141.02 | SUCCEEDED 141.02 | ✅ |
| B | 发货单被拦截（未买面单） | INTERCEPTED | INTERCEPTED | ✅ |
| B | 库存：committed 释放、可售恢复 | committed 0，可售 +0 | committed 0，可售 +0 | ✅ |
| B | 账本：收入未确认、退款冲合同负债，余额 0 | 已确认 0，冲减 136.99，余额 0 | 已确认 0.00，冲减 136.99，余额 0.00 | ✅ |
| B | 退款凭证借贷平衡 | 141.02 | 141.02 | ✅ |
| A | 子单数（同仓不拆单） | 1 | 1 | ✅ |
| A | 付款 webhook（自签 payment_intent.succeeded） | 200 PUBLISHED | 200 PUBLISHED | ✅ |
| A | 付款后订单状态 | WAIT_SHIP | WAIT_SHIP | ✅ |
| A | 自动打单：面单（easypost-mock） | LABELED | LABELED | ✅ |
| A | 扫码出库：包裹全部出库 | True | True | ✅ |
| A | 出库：库存 committed −1（水壶） | -1 | -1 | ✅ |
| A | 出库后订单状态（OrderShipped） | SHIPPED | SHIPPED | ✅ |
| A | 发货时确认收入：已转收入 = 合同负债入账 | 136.99 | 136.99 | ✅ |
| A | 收入凭证借贷平衡 | 136.99 | 136.99 | ✅ |
| A | 轨迹 webhook（模拟服务自签投递到网关） | 200, 200 | 200, 200 | ✅ |
| A | 签收：订单 delivered_at 已记录（OrderDelivered） | 是 | 是 | ✅ |
| A | 退货资格：政策内 | True | True | ✅ |
| A | 退货申请：政策内自动批准 | WAIT_BUYER_RETURN | WAIT_BUYER_RETURN | ✅ |
| A | 预付退货面单（easypost-mock） | 有运单号 | 有运单号 | ✅ |
| A | 退货揽收 webhook | 200 | 200 | ✅ |
| A | 退货揽收后不退款（退款额超过首扫即退上限 $100） | WAIT_SELLER_RECEIVE，无退款单 | WAIT_SELLER_RECEIVE，无退款单 | ✅ |
| A | 退货签收 webhook | 200 | 200 | ✅ |
| A | 退货签收地 = 退货仓邮编 | 08817 | 08817 | ✅ |
| A | 到仓验收（可二次销售）→ 退款中 | REFUNDING | REFUNDING | ✅ |
| A | 退款额 = 行金额明细之和（商品 + 税，运费不退） | 132.74 | 132.74 | ✅ |
| A | 支付退款单（stripe-mock） | SUCCEEDED 132.74 | SUCCEEDED 132.74 | ✅ |
| A | 库存：退货回补可售 +1 | 1 | 1 | ✅ |
| A | 订单：交付后部分退款不关单 | SHIPPED / PARTIAL | SHIPPED / PARTIAL | ✅ |
| A | 账本：已确认收入后的退款冲收入 | 确认前冲减 0，确认后冲减 > 0 | 确认前冲减 0.00，确认后冲减 129.00 | ✅ |
| A | 退款凭证借贷平衡 | 132.74 | 132.74 | ✅ |
| A | 退款凭证：贷 待退款 = 退款额 | 132.74 | 132.74 | ✅ |
| C | 子单数（同仓不拆单） | 1 | 1 | ✅ |
| C | 付款 webhook（自签 payment_intent.succeeded） | 200 PUBLISHED | 200 PUBLISHED | ✅ |
| C | 付款后订单状态 | WAIT_SHIP | WAIT_SHIP | ✅ |
| C | 满减 −10.00、券 −5.00 | 10.00 / 5.00 | 10.00 / 5.00 | ✅ |
| C | 付款后券状态 | USED | USED | ✅ |
| C | 自动打单：面单（easypost-mock） | LABELED | LABELED | ✅ |
| C | 扫码出库：包裹全部出库 | True | True | ✅ |
| C | 出库：库存 committed −1（水壶） | -1 | -1 | ✅ |
| C | 出库：库存 committed −2（滤芯） | -2 | -2 | ✅ |
| C | 出库后订单状态（OrderShipped） | SHIPPED | SHIPPED | ✅ |
| C | 发货时确认收入：已转收入 = 合同负债入账 | 173.99 | 173.99 | ✅ |
| C | 收入凭证借贷平衡 | 173.99 | 173.99 | ✅ |
| C | 轨迹 webhook（模拟服务自签投递到网关） | 200, 200 | 200, 200 | ✅ |
| C | 签收：订单 delivered_at 已记录（OrderDelivered） | 是 | 是 | ✅ |
| C | 退货资格：政策内 | True | True | ✅ |
| C | 退货申请：政策内自动批准 | WAIT_BUYER_RETURN | WAIT_BUYER_RETURN | ✅ |
| C | 预付退货面单（easypost-mock） | 有运单号 | 有运单号 | ✅ |
| C | 退货揽收 webhook | 200 | 200 | ✅ |
| C | 退款额 = 行金额明细 × 1/2 向下取整（首扫即退） | 23.57 | 23.57 | ✅ |
| C | 支付退款单（stripe-mock） | SUCCEEDED 23.57 | SUCCEEDED 23.57 | ✅ |
| C | 退款账本合计 = 退款额 | 23.57 | 23.57 | ✅ |
| C | 优惠按比例拆回：ORDER_PROMO（尾差 ≤ 0.01） | -1.39 | -1.39 | ✅ |
| C | 优惠按比例拆回：COUPON（尾差 ≤ 0.01） | -0.70 | -0.70 | ✅ |
| C | 营销已退分摊：满减 / 券 | 1.39 / 0.70 | 1.39 / 0.70 | ✅ |
| C | 部分退货不退回券 | USED | USED | ✅ |
| C | 订单退款状态 / 已退 | PARTIAL / 23.57 | PARTIAL / 23.57 | ✅ |
| C | 退款凭证借贷平衡 | 23.57 | 23.57 | ✅ |
| C | 退货签收 webhook | 200 | 200 | ✅ |
| C | 到仓补验收：回补可售 +1、不重复退款 | +1，退款单 1 张 | +1，退款单 1 张 | ✅ |
| 巡检 | 钱货互锁禁止组合：演示订单无差异记录（任务每日 03:00 洛杉矶运行） | 0 | 0 | ✅ |

## 退款金额（本地预演）

| 场景 | 子单 | 实付 | 期望退款 | 实际退款 |
| --- | --- | --- | --- | --- |
| B | S211711520323666329729 | 141.02 | 141.02 | 141.02 |
| A | S211711521458644992237 | 141.02 | 132.74 | 132.74 |
| C | S211711560229532876906 | 179.04 | 23.57 | 23.57 |

结论：全部通过（共 70 项）

## 演示中发现的问题

| # | 问题 | 处理 |
| --- | --- | --- |
| 1 | **多行 + 满减 + 券的订单付款后卡在待支付**：OrderPaid 序列化超过 EVENT_PUBLICATION.serialized_event 的 VARCHAR(4000)，PaySucceeded 推进事务 Data truncation 回滚，发布登记重投同样失败（钱已收、订单不推进）。全链路测试 C 场景首次运行复现 | 已修复：V202612086001 放宽为 MEDIUMTEXT（fix 提交，变更 #140）。合并部署后请检查 dev / staging 日志有无 `Data too long for column 'serialized_event'`，有则对应订单需要补投（修复后发布登记重投即可推进） |
| 2 | **#43 合并后 main 无法启动**：售后依赖 `CsCaseInternalApi`，客服切片合并前没有实现 Bean，deploy-dev 的 migrate 角色启动失败（main CI 也失败）；测试里 `PendingI3Stubs*` 替身被所有 @SpringBootTest 扫描，`MigrateProfileTest` 看不出生产缺 Bean | #44 合并后已恢复。建议：MigrateProfileTest 排除 `PendingI3Stubs*`（或并行期只在使用它的测试类上 @Import），让“生产缺 Bean”在 CI 暴露 |
| 3 | dev 管理员 TOTP 密钥不在本机，演示脚本与 E2E 无法登录 dev 管理后台 | 外部条件：需要用户提供 DEMO_ADMIN_TOTP_SECRET（或重置管理员 MFA 后由脚本重新绑定并保存到 .e2e-auth/admin-totp） |
| 4 | 冷静期取消计入退款滥用的退款率：同一买家先取消一单再退货，退货不再首扫即退；再多一笔退款且累计 ≥ $200 即列入滥用名单、退货转人工 | 演示与测试改为每个场景一个新买家；口径请用户确认（变更 #143） |
| 5 | 首扫即退的售后单签收后不进入“待验收”节点（sub_node 不变），后台验收入口仍在 | 与设计“首扫即退，到仓补验收”一致，未改；全链路测试按此断言 |

## 复现

- 自动化：`app` 的 `FulfillmentReturnChainIntegrationTest`（MySQL + Redis + stripe-mock + Mailpit + easypost-mock，不用替身，CI 每次运行；链路末尾调用巡检服务断言零差异）
- 前端：`frontend/buyer-web/e2e/aftersale.spec.ts`（冷静期一键取消、签收后退货申请；需真实后端、Mailpit、stripe-mock webhook 密钥与 easypost-mock，见文件头）。本地预演环境 desktop + mobile 4 / 4 通过
- dev：`scripts/demo/iteration-3.py --fast-label`（见“dev 演示状态”）
