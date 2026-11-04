# BNPL 评估：Affirm、Klarna、Afterpay 经 Stripe 接入

> 迭代 6 切片 6C。资料查证日期 2026-11-04。费率与规则来自 Stripe 公开页面，**未与我们的 Stripe 账户核对**（账户尚未开通生产环境），开通前须在 Dashboard 复核。法律结论未经律师确认。

## 结论

**推荐：上线时不开，上线后满足下面的条件再开，先只开 Klarna 一家。**

1. BNPL 费率约为卡的两倍。以 $129 的订单算，每单多付约 $4（见“费率”）。一期没有转化数据，无法判断能否覆盖这笔成本。
2. 接入要改支付主链路（跳转型支付、支付方式枚举、退款时限与售后衔接），估计 1–2 个切片。上线前再动交易支付主链路，风险不值得。
3. 三家都能经 Stripe 接入且不需要各自签约（Stripe 提供“即时临时开通”或按账户审核），上线后随时可以开，推迟没有损失。

开启条件（全部满足）：

| 条件 | 说明 |
| --- | --- |
| 上线满 60 天，有真实数据 | 客单价、结算放弃率、支付失败率 |
| 客单价够高 | 目标类目客单价 ≥ $100 时 BNPL 才有明显吸引力；Affirm 低于 $50 只有 Pay in 30 |
| 算得过账 | 见“盈亏平衡”，转化提升高于平衡点 |
| 律师看过广告文案 | 见“合规” |

**先开 Klarna 的理由**：退款窗口最长（180 天，另两家 120 天），和我们 90 天质量问题窗口 + 节假日延长退货的余量最大；金额覆盖 $1–$10,000；费率最低（5.99%，但败诉有 $15 拒付费）。第二家再看 Affirm（高客单、长分期）。Afterpay 与 Klarna 的 Pay in 4 重叠，退款最长 10 个工作日，优先级最低。

## 三家对比（美国，经 Stripe）

| | Affirm | Klarna | Afterpay |
| --- | --- | --- | --- |
| 费率（Stripe 定价页） | Standard 6% + 30¢；Enhanced 7.99% + 30¢ | 5.99% + 30¢ | 6% + 30¢ |
| 拒付费 | 定价页未列 | 败诉 $15 | 定价页未列 |
| 金额范围 | $35–$30,000（总览页写 $50 起，与方法页不一致，以方法页为准，开通时核实） | $1–$10,000，视方式而定（Pay in 4：$1–$2,000；Financing：$45–$10,000） | Pay in 4：$1–$2,000；分期：$400–$4,000 |
| 还款方式 | Pay in 30（$35–$50）、Pay in 4（$50–$500）、3–36 个月（可能含息） | 一次付清、30 天后付、Pay in 4、最长 36 个月 | Pay in 4、6 或 12 个月（含息） |
| 退款窗口 | 120 天 | 180 天 | 120 天 |
| 部分退款 | 支持 | 支持（可多次） | 支持 |
| 退款到账 | 最长 2 天，异步 | 通常 5–7 个工作日 | 最长 10 个工作日，异步 |
| 退款能否撤销 | 不能 | 文档未写 | 不能 |
| 退款失败 | 资金回到 Stripe 余额，须用其他方式退给买家 | 文档未写明 | 同 Affirm |
| 拒付 | 120 天内可发起，15 天举证，**同一笔可多次** | 拒付中不能退款（详见 Stripe Klarna 拒付文档，未逐条读） | 120 天内可发起，14 天举证，一笔只能一次 |
| 手工扣款 | 支持，**不支持部分扣款** | 支持 | 支持，支持部分扣款 |
| 地域限制 | 美国本土，仅境内交易 | Pay Later 不含 MT、NM、HI；Pay in 4 不含 NM、HI；Financing 不含 IA、WV、MA；领地只有波多黎各 | 仅境内交易 |
| 买家授权时限 | 12 小时 | 未核实 | 3 小时 |
| 禁售类目（节选） | 预售、B2B、家装服务；MCC 5262 Marketplaces **受限** | 见 Klarna 规则，未逐条读 | 预售、酒类、B2B |
| 与买家坏账 | 由 Affirm 承担 | 由 Klarna 承担 | 由 Afterpay 承担 |

不确定项：三家**退款时已收手续费是否退还**，Stripe 定价页没有写，须与 Stripe 确认。财务测算先按不退。

### 费率

促销价：Stripe 定价页写明部分商户可享 2.9% + 30¢ 的临时费率（至少一个月，部分资料写两个月），之后恢复标准费率。**不能据此测算长期成本。**

资料之间有矛盾：搜索结果里的旧页面显示过不同的 Affirm 数字，Stripe 支持页写 Afterpay 为“6%”未提 30¢。上表取 2026-11-04 的定价页。

### 盈亏平衡

设卡费率 2.9% + 30¢（Stripe 标准价，未与账户核对），BNPL 6% + 30¢，客单价 P，边际贡献率 m（扣除商品成本、运费后、未扣支付费）。

- 每笔 BNPL 多付 = 3.1% × P。$129 约 $4.00，$50 约 $1.55，$500 约 $15.50。
- 假设 BNPL 占比 b，其中只有一部分是净增订单。若 BNPL 订单里净增比例为 x：净增订单的利润要覆盖其余订单多付的手续费。
- 平衡点：`x × (m − 6%) ≥ (1 − x) × 3.1%`，即 `x ≥ 3.1% / (m − 2.9%)`。

| 边际贡献率 m | 需要的净增比例 x |
| --- | --- |
| 15% | 25.6% |
| 25% | 14.0% |
| 40% | 8.4% |

即：边际贡献率 25% 时，BNPL 订单里至少 14% 要是原本不会成交的订单。公式是我们的简化推算，m 是假设值，需用真实毛利替换。

## 合规

| 事项 | 现状（2026-11-04 查证） | 对我们的影响 |
| --- | --- | --- |
| CFPB BNPL 解释规则 | 2024 年 5 月发布，把 BNPL 视为 Reg Z 下的信用卡；2025 年撤回，CFPB 表示不打算重发（来源为 2025 年法律媒体报道，之后是否有新进展未查证） | 主要约束放贷方，联邦层面商家无直接新增义务 |
| 纽约 BNPL 法 | 2025 年 6 月颁布（Banking Law Article 14-B）：放贷方须持牌、评估还款能力、费率上限、披露。NYDFS 实施细则和生效日未查证 | 约束放贷方；关注放贷方在纽约是否受限 |
| Reg Z 广告条款（TILA） | 未逐条核对。“as low as $X/mo” 这类触发条款通常要求附带披露 | **不要自己写分期金额文案**。用 Stripe Payment Method Messaging Element，它由放贷方提供合规文案。Affirm 另有营销合规指南须遵守 |
| FTC 邮购规则 | 取消订单后退款须在 7 个工作日内（信用账户一个账单周期）。Afterpay 到账最长 10 个工作日 | 我们发起退款是及时的，到账时间由放贷方决定。**待律师确认**这是否满足 “prompt refund” |
| 隐私 | 放贷方是独立控制方，买家在其站点授权 | 隐私政策“与谁共享”要加上 BNPL 提供方；不给放贷方多传数据 |
| 税务 | 销售税按全额计，与还款方式无关（我们的理解，未经税务确认） | 无改动 |

所有放贷义务（披露、催收、征信）在放贷方。我们是收全款的商家。

## 对退款与售后的影响

三家都是我们一次收全款、放贷方向买家分期，**我们的账务按全款处理**，这是接入成本可控的原因。需要处理的差异：

1. **退款窗口有硬上限**：Affirm、Afterpay 120 天，Klarna 180 天。我们的售后：无理由 30 天、质量问题 90 天（从签收算），11–12 月下单延长到次年 1 月 31 日。质量问题 90 天 + 发货耗时 + FTC 延迟后，**有可能接近 120 天**，超过则渠道退款失败。须走现有的“退款异常转人工 / 线下退款”（迭代 4 #180–#188），而不是新写一套。
2. **退款异步**：现有链路已按 `refund.updated` / `refund.failed` 处理（卡退款也是异步），无需改。退款页的到账文案要按支付方式区分（如 Afterpay 最长 10 个工作日）。
3. **含息部分不退**：Affirm 退款时“扣除已付利息”，这是放贷方与买家之间的事。售后文案不能写“全额退回你付的所有钱”，要写“退给 Affirm，按其条款处理”。`AfsDetail.refundTo` 已展示原路退回方式，可直接带上。
4. **拒付中不能退款（Klarna）**：现有拒付暂停退款（DISPUTE_HOLD）行为正好一致，无需改。
5. **同一笔多次拒付（Affirm）**：`pay_dispute` 的唯一键是 (provider, channel_dispute_id)，一笔支付可有多条拒付单，表结构支持；但 `DisputeProcessor` 与交易拒付台账的“同父单只计一次”等逻辑没按这个场景测过，开通 Affirm 时要补测。
6. **FTC 延迟取消**：本切片的取消与自动取消走售后系统单 → 原路退款，BNPL 与卡相同。无需改。
7. **部分退款与分摊**：现有部分退款按行金额明细，放贷方侧如何调整还款计划由放贷方处理。无需改。

## 对对账与账本的影响

- **手续费**：`PostPaymentService` 从 `latest_charge.balance_transaction` 取 fee 写 FEE 流水，按实际值记账，不依赖费率配置，**BNPL 不用改**。
- **日对账**：`fetchSettlement` 按余额交易对账。Affirm 结算 T+2，Klarna、Afterpay 按标准周期；对账按余额交易而非按到账日的话不受影响，开通后要跑一轮验证。
- **报表**：“按支付方式”报表（iteration-5 #112）要识别新方式。枚举增加后报表自动分组，但前端文案要加。
- **风控身份**：现有支付方式身份用卡指纹或 PayPal payer。BNPL 没有卡指纹，要决定身份口径（否则退款滥用、合并身份、拒付风险的统计会漏）。**这是唯一需要设计的点**，建议用 `charge.payment_method_details` 里的 transaction_id / 放贷方账户标识的哈希，开通时核实字段。
- **Radar**：Affirm、Afterpay 不走 Radar，风控只靠我们自己的 `RiskApi` 与放贷方。放贷方承担欺诈损失，影响小。

## 接入工作量（基于当前代码）

| 改动 | 位置 | 说明 |
| --- | --- | --- |
| 允许支付方式类型 | `StripePaymentProvider.createPayment` | 现在写死 `addAllowedPaymentMethodType(CARD)`，改为按路由传 |
| 支付方式枚举 | `payment.api.PaymentMethodType` 与 channel-payment 同名枚举 | 增加 KLARNA 等；映射与 `StripeJson`（现在“其他类型视为令牌不可用”，直接抛错） |
| 渠道路由 | `provider_route`（iteration-5 #101） | 已有按金额路由，配置金额上下限 |
| 跳转型支付 | 前端 `payment-form.tsx` | Payment Element 已在用，需放开方式并确认 `return_url`、返回后结果页处理；3DS 的跳转链路可复用。需验证授权期内（Affirm 12 小时、Afterpay 3 小时）与我们 15 分钟付款时限的冲突：**付款时限短于放贷方授权时限**，超时关单与晚到的成功会走“关单后到账退款”，行为正确但体验差，要加长 BNPL 的时限或提示 |
| 风控身份 | `StripeJson` 身份提取 | 见上 |
| 售后文案 | 买家端退款页 | 按方式区分 |
| 展示 | 商品页与结算页 | Payment Method Messaging Element；**CSP 与“支付页不加载分析脚本”（PCI）清单要复查** |
| 测试 | stripe-mock | 未确认 stripe-mock 是否完整模拟跳转型方式，可能要用 Stripe 测试模式 |

估计：单一方式（Klarna）1 个切片，含风控身份与对账验证。

## 二期多商家的影响

三家都支持 Stripe Connect，但 Affirm 有两点限制：平台账户**不享受 Pay in 30 与 0% 月付**，MCC 5262（Marketplaces）**属受限类别**。所以二期转平台后 Affirm 的条件会变差，上线前要再评估，这也是先选 Klarna 的理由之一。

## 未核实项（开通前逐条确认）

1. 我们账户的实际费率与 2.9% 促销期。
2. 退款时手续费是否退还（三家）。
3. Klarna 拒付流程细节、买家授权时限。Klarna 合规规则未逐条读。
4. Affirm 最低金额：方法页 $35，总览页 $50。
5. 纽约 BNPL 法实施细则、CFPB 2025 年以后的进展。
6. 我们的 MCC 是否在任一家的受限清单（自营零售预计不在，需看 Stripe 账户）。
7. stripe-mock 对跳转型方式的支持。

## 来源（均于 2026-11-04 访问）

- [Stripe：Buy now, pay later 总览](https://docs.stripe.com/payments/buy-now-pay-later)
- [Stripe：Affirm payments](https://docs.stripe.com/payments/affirm)
- [Stripe：Klarna payments](https://docs.stripe.com/payments/klarna)
- [Stripe：Afterpay and Clearpay payments](https://docs.stripe.com/payments/afterpay-clearpay)
- [Stripe：Local payment methods pricing](https://stripe.com/pricing/local-payment-methods)
- [Consumer Finance Monitor：CFPB will not issue revised BNPL rule（2025-06-20）](https://www.consumerfinancemonitor.com/2025/06/20/cfpb-will-not-issue-revised-bnpl-rule/)
- [National Law Review：CFPB to withdraw BNPL interpretive rule](https://natlawreview.com/article/cfpb-withdraw-bnpl-interpretive-rule-amid-broader-agency-rollback)
- [PaymentExpert：New York licences BNPL lenders（2025-06-09）](https://paymentexpert.com/2025/06/09/new-york-licences-bnpl-lenders-amid-federal-regulatory-stall/)
- [FTC：Business Guide to the Mail, Internet, or Telephone Order Merchandise Rule](https://www.ftc.gov/business-guidance/resources/business-guide-ftcs-mail-internet-or-telephone-order-merchandise-rule)
