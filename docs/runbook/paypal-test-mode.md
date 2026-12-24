# 切换到 PayPal 沙箱

> **平台 SPI 计划 M5 之后**：渠道由接入包调用；MC（2026-11-21）起旧实现与切换开关 `spi.cutover.payment` 已删除，只有接入包一条路径。接入包的连接（`stripe-vsmall`、`paypal-vsmall`，`application.yml` 的 `shop.biz.connections`）的凭证与 base-url 直接取自下面这些环境变量对应的配置 `shop.channel.stripe.*` / `shop.channel.paypal.*`，所以切换测试模式的操作不变：改这里的变量即可。复演只跑接入包一遍（原「开关翻成 0 再跑一遍」随 MC 取消）。

开发期还没有 PayPal 账号，dev / staging 先对接本地模拟服务 paypal-mock（`deploy/docker/paypal-mock`，接口清单与验签方式见同目录 README）。webhook 由模拟服务按 PayPal 规则签名，投递到网关的 `/webhooks/paypal`；后端调模拟服务的 `verify-webhook-signature` 验签（用户决定 2026-11-03，迭代 5 切片 5E）。

用户提供 PayPal **沙箱**（Sandbox）REST 应用凭证后，按本页切换。只用沙箱凭证，不要放 Live 凭证。沙箱交易不产生真实资金。

## 当前状态（2026-12-04）

- **dev 已切到 PayPal 沙箱**：沙箱 REST 应用 VoyageSeek Test（`APP-89K17667FT3269830`，绑定沙箱商家 store@vsmall.cc；沙箱买家 buyer@vsmall.cc），说明见 Roo 出海空间文档 D14；应用 Secret 在 Roo 凭证库 `vk_2418f498…`，买家 / 商家登录密码 `vk_9f3a…` / `vk_03c5…`。已写进 `~/.config/yuanyuan/dev.secrets` 的 `# --- PayPal 沙盒 ---` 块（`PAYPAL_BASE_URL`、`PAYPAL_CLIENT_ID`、`PAYPAL_CLIENT_SECRET`、`PAYPAL_ENVIRONMENT=sandbox`）；切换前备份 `dev.secrets.bak-20261203-paypal-mock`。
- **staging 已切到 PayPal 沙箱（2026-12-05）**：独立沙箱应用 VoyageSeek Staging（与 dev 共用沙箱商家 / 买家账号），webhook `0E328249KW937030T` 登记在 `https://hooks-staging.vsmall.cc/webhooks/payment/paypal/paypal-vsmall`；凭证写在 vs 的 `~/.config/yuanyuan/staging.secrets` 的 `# --- PayPal 沙箱 ---` 块（备份 `staging.secrets.bak-20261205-real-sandboxes`）。复验（12-06）：沙箱买家批准后订单进入待发货，webhook 200。切回 paypal-mock：删掉该块重新部署（部署按 base-url 是否 https 决定起不起 paypal-mock）。
- **staging 的 Transaction Search 已开（2026-12-23）**：VoyageSeek Staging 是独立应用，权限要单独勾选。`payment.reconcile.paypal` 12-14 打开后，12-15 起每天对账拉 `/v1/reporting/transactions` 都是 403 NOT_AUTHORIZED；12-23 勾选保存、约 1 小时后重启 web / worker，12-24 03:00 UTC 的自动对账成功（当日没有 PayPal 交易，逐笔匹配未验证）。12-14 至 12-22 没有补跑，本地这几天没有 PayPal 流水。正式应用也要勾选（handoff 总清单第 30 条）。
- **webhook 已登记**：沙箱应用 VoyageSeek Test 上登记了 webhook，URL `https://hooks-dev.vsmall.cc/webhooks/payment/paypal/paypal-vsmall`（dev 命名隧道 `shop-dev-hooks-tunnel`，只放行 `/webhooks/`、直连 dev 后端，见 `docs/runbook/easypost-test-mode.md`），订阅第 1 步那 11 个事件；Webhook ID `2MV39643PN191211E` 写在 dev.secrets 的 `PAYPAL_WEBHOOK_ID`。改 URL 用 `PATCH /v1/notifications/webhooks/{id}`（op replace `/url`），ID 不变、不用重新部署。
- **Transaction Search 已开（2026-12-04）**：开发者后台 Apps & Credentials → VoyageSeek Test → Features 勾选 Transaction search 并保存（开发者后台要用正式 PayPal 账户登录，由用户本人登录）。保存后约 50 分钟新 token 的 scope 才出现 `reporting`；平台的 OAuth token 缓存在进程内（`SpiInvoker` 的 `InMemoryTokenCache`，接入包只在 401 时换新），权限变更后要 `docker restart shop-web-1 shop-worker-1` 才会用上新 scope，否则对账报 403 NOT_AUTHORIZED、后台显示渠道不可用。检查脚本 `~/.cache/shop-paypal/ts_check.py`。
- 切换前用模拟服务产生的 PayPal 交易（库里的订单号 / capture id 是 mock 生成的）在沙箱查不到，对它们退款或对账会失败，属预期。
- `scripts/demo/iteration-5/paypal.py` 依赖模拟服务的批准接口，dev 上跑它先按第 6 节切回 paypal-mock。

### dev 验证记录（2026-12-03）

脚本 `~/.cache/shop-paypal/sandbox_flow.py`（复用 `iteration-5/paypal.py` 的建商品与买家；建单后打印批准链接，在沙箱窗口用买家账号批准后自动继续；Agent 登录沙箱买家的做法见 Roo 出海知识库 `payment/paypal-agent`）。第二轮（部署 `bdb8d459`，webhook 已登记）16 / 16 通过：

- 收银台下发 PayPal、`environment=sandbox`、clientId 为沙箱应用；落单前建 PayPal 订单，金额 = 应付（$160.45）。
- 买家批准后 submit 即 capture：capture COMPLETED，金额 = 应付；FEE 流水 $6.09 与 capture 的 `seller_receivable_breakdown.paypal_fee` 一致（3.49% + $0.49）。
- PayPal 真实投递 `PAYMENT.CAPTURE.COMPLETED` → `hooks-dev.vsmall.cc` → 后端 verify-webhook-signature 验签通过，`channel_event` 为 IGNORED（同步 capture 先到，终态忽略，符合设计）。
- 卖家对未发货的一行部分退款 $26.00：沙箱退款 COMPLETED，金额一致，`invoice_id` = 本地退款单号；`PAYMENT.CAPTURE.REFUNDED` webhook 验签通过并消费（DONE）。
- 买家站结算页：选 PayPal 后渲染 PayPal JS SDK 按钮（PayPal / Pay Later），CSP 无拦截，点按钮后 `POST …/paypal-order` 200；批准弹窗要人工点击打开（App 内置浏览器拦截脚本触发的弹窗）。
- 直接整页打开批准链接时，批准后页面停在转圈（建单按 SDK 弹窗方式，没有 return_url），批准已生效，不影响。

### 用沙箱核实到的事实

- 建单（`POST /v2/checkout/orders`，带 `payment_source.paypal.experience_context`）后订单状态是 **`PAYER_ACTION_REQUIRED`**，不是 `CREATED`；批准链接 rel 为 `payer-action`。后端没有按 `CREATED` 判断，不影响流程。
- #117 六项（`docs/design-changes/iteration-5.md`）进展：⑤ **已核实**——verify-webhook-signature 对原文逐字节拼接的做法在沙箱真实 webhook 上验签通过；① 已核实到沙箱能做到的程度——成功的退款推送 `PAYMENT.CAPTURE.REFUNDED`（部分退款也是这个事件名）；`PAYMENT.CAPTURE.REVERSED` 在拒付判买家胜时推送，平台忽略、无副作用（见“拒付结案核实”）；退款被拒的同步返回形态已用模拟响应头核实，异步的 `PAYMENT.REFUND.PENDING / FAILED` 沙箱造不出来，留到 Live；②④ 已核实（见下节）；③ 已核实——UTC 12-04 整日对账真实明细全部对平，拒付明细的缺口已修（见“对账核实”“拒付结案核实”）；⑥（金额上限与可退期限）沙箱不体现真实限额，以 PayPal 文档与 Live 账号为准。

### 对账核实（2026-12-04）

- 沙箱 Transaction Search 实际返回的事件码：收款 `T0006`（状态 S，`fee_amount` 为负）、退款 `T1107`（状态 S，`paypal_reference_id` 指向原 capture，`invoice_id` 是平台退款单号，部分退款没有退手续费）、争议冻结 `T1110`（状态 **P**）与释放 `T1111`（状态 **D**）、沙箱账户充值 `T1900`（与平台无关）。
- 接入包只取状态 S 的明细，所以 T1110 / T1111 不进对账（`PayPalJson.settlementLine` 注释写的“记 ADJUSTMENT 进待办”在沙箱数据上不会发生）；争议金额以 `CUSTOMER.DISPUTE.*` webhook 记的 DISPUTE 流水为准。T1900 记 ADJUSTMENT。
- dev 对 UTC 2026-12-03 跑 provider = paypal：批次 RECONCILED、渠道明细 0 条、差异 10 条，全是切换前 paypal-mock 产生的退款（LOCAL_ONLY，mock 风格的 17 位 id），属预期。
- 沙箱真实交易集中在 UTC 2026-12-04，脚本 `~/.cache/shop-paypal/reconcile_run.py --repo <仓库> --day 2026-12-04`。
- dev 对 UTC 2026-12-04 跑（12-05 00:20 UTC）：渠道明细 12 条，4 笔收款、4 笔手续费、5 笔退款逐笔对平；13 条差异 = 7 条切换前 paypal-mock 留下的（01:05–01:13 UTC，沙箱查无此单）+ 沙箱充值 T1900 + 5 条拒付缺口（本地 DISPUTE / DISPUTE_REVERSAL 对不上、T1106 被当退款、T0114 进调整）。拒付缺口已在 PR“PayPal 拒付按结案记账”修复（见下节），修复前的旧拒付流水在 dev 上仍会留着这几条差异，属预期。

### 拒付结案核实（2026-12-04）

用沙箱专用的 `POST /v1/customer/disputes/{id}/adjudicate`（`{"adjudication_outcome":"BUYER_FAVOR"|"SELLER_FAVOR"}`）把两笔已升级的拒付结案，PayPal 1–3 分钟后结案并推送：

- **买家胜（PP-R-HUS-10204127）**：先推 `PAYMENT.CAPTURE.REVERSED`（接入包忽略，收件表 IGNORED，无副作用），再推 `CUSTOMER.DISPUTE.RESOLVED`（outcome `RESOLVED_BUYER_FAVOUR`）→ 拒付 LOST。`fund_movements`：SELLER DEBIT `HOLD_PLACED`（立案时）、BUYER CREDIT / SELLER DEBIT `DISPUTE_SETTLEMENT` $134.45、SELLER DEBIT **`DISPUTE_FEE` $15.00**。Transaction Search：**T1106**（Payment reversal）S −134.45、**T0114**（争议费）S −15.00、T1111 D +134.45（冻结释放），都只带收款号（`paypal_reference_id`），不带争议号。
- **卖家胜（PP-R-VZC-10204120）**：只推 `CUSTOMER.DISPUTE.RESOLVED`（`RESOLVED_SELLER_FAVOUR`）→ 拒付 WON。`fund_movements` 多一条 SELLER CREDIT `HOLD_RELEASED`；明细只有 T1110 P / T1111 D。
- **结论与修复**：PayPal 索赔期只冻结、钱没有离开账户，结案时才扣回并收争议费。原实现立案即记 DISPUTE、胜诉记 DISPUTE_REVERSAL、争议费不记，对账永远对不上。接入包改为按 `fund_movements` 记账：冻结 / 释放不记（给支付模块一条金额 0 的资金明细，不走“立案即扣款”的兜底），`DISPUTE_SETTLEMENT` 记 DISPUTE（channel_ref = 争议号），`DISPUTE_FEE` 记 FEE（channel_ref = 争议号`:fee`）；对账时把同一收款当天的 T1106 + T0114 按收款号查争议（`GET /v1/customer/disputes?disputed_transaction_id=`，排除问询阶段）合成一条 DISPUTE 明细（channel_ref = 争议号、余额交易号 = 争议号`:fee`），查不到才逐笔记 ADJUSTMENT；T1106 不再当退款。
- **退款被拒的同步返回**（`PayPal-Mock-Response: {"mock_application_codes":"…"}`）：`REFUND_FAILED_INSUFFICIENT_FUNDS`、`REFUND_TIME_LIMIT_EXCEEDED`、`REFUND_NOT_ALLOWED`、`REFUND_AMOUNT_EXCEEDED` 都是 422 + issue，接入包按退款失败处理；`PENDING_CAPTURE`（收款仍 pending 时退款）422，不在拒绝清单，按请求无效处理；`TRANSACTION_REFUSED` 沙箱没有模拟桩（403 空正文，响应无 `matched-stub-id`），不作数。
- **修复后复验（2026-12-05 UTC，dev `7ee28bcf`，PR #295）**：沙箱买家对新付款（收款 0N18319886604130G，$160.45，已部分退 $26）提交未收到货争议 PP-R-ITE-10204243（$134.45）。问询阶段 `HOLD_PLACED` 冻结，平台 UNDER_REVIEW、`inquiry=1`；卖家升级到 CHARGEBACK 后 DISPUTE_FUNDS_WITHDRAWN → 拒付 OPEN / `needs_response`，**无 DISPUTE 流水**（金额 0 占位生效）；后台组装并提交证据 200（单条证据），争议转 UNDER_REVIEW；adjudicate BUYER_FAVOR → `PAYMENT.CAPTURE.REVERSED` IGNORED，`CUSTOMER.DISPUTE.RESOLVED` → 拒付 LOST，流水 **DISPUTE −134.45（channel_ref = PP-R-ITE-10204243）** 与 **FEE −15.00（channel_ref = PP-R-ITE-10204243:fee）**，biz_no 均为拒付单号。注意：adjudicate 只在争议 UNDER_REVIEW 时可用（升级后须先提交证据），提交证据后约 30 分钟内仍返回 `ACTION_NOT_ALLOWED_IN_CURRENT_DISPUTE_STATE`，要重试；升级也要等问询从 UNDER_REVIEW 变成 WAITING_FOR_SELLER_RESPONSE（约 1–2 分钟）。
- **首次自动日对账（UTC 12-06 03:00，对 12-05）**：3 条明细全部 MATCHED、差异 0——T0006 收款 160.45（手续费 6.09）、T1107 退款 −26.00、拒付合成明细 DISPUTE（`T1106+T0114`，channel_ref = PP-R-ITE-10204243，毛额 −134.45、手续费 15.00、净额 −149.45）；本地 5 笔流水（收款、手续费、退款、DISPUTE、争议费）都已标记对平。拒付按结案记账与对账合成在真实数据上闭环。
- 脚本与记录：`~/.cache/shop-paypal/`（`pp.sh` 调沙箱 API、`ts_dump.py` 看明细、`reconcile_run.py` 跑平台对账、`findings-2026-12-04-dispute.md`）。

### 争议核实（2026-12-03）

沙箱买家在 Resolution Center 开两单“未收到商品”争议（各 $134.45，即付款扣掉已退部分）：

- **问询（INQUIRY）冻结资金**：争议一建立，`GET /v1/customer/disputes/{id}` 的 `fund_movements` 就有 SELLER DEBIT `HOLD_PLACED` $134.45，capture 状态变 `PENDING`（`status_details.reason=BUYER_COMPLAINT`）。平台按问询只记录：`CUSTOMER.DISPUTE.CREATED` → DISPUTE_UPDATED（RECORDED），`pay_dispute.inquiry=1`、状态 UNDER_REVIEW，不记 DISPUTE 流水、不冻结售后。
- **问询期间退款照常**：后台卖家主动退款 $134.45 成功；PayPal 把冻结转为 DISPUTE_SETTLEMENT（卖家只扣一次），争议以 `RESOLVED_BUYER_FAVOUR` / `SELLER_ISSUED_REFUND` 结案，`CUSTOMER.DISPUTE.RESOLVED` → 本地 `INQUIRY_CLOSED`。本地流水只有两笔 REFUND，没有重复。
- **建单 webhook 的状态**：CREATED 里 `status=UNDER_REVIEW`，几秒后 PayPal 才变成 `WAITING_FOR_SELLER_RESPONSE`（后续 UPDATED 会带上），所以刚开的问询在后台先显示“审核中”。webhook 里没有 `seller_response_due_date`，要查详情才有。
- **升级（卖家 `POST …/escalate`）**：沙箱直接进入 `CHARGEBACK` 阶段，`allowed_response_options` 只剩 accept_claim / provide_evidence，举证截止约 10 天。`CUSTOMER.DISPUTE.UPDATED` → DISPUTE_FUNDS_WITHDRAWN → 拒付 OPEN / `needs_response`，当时记了一笔 DISPUTE 流水 $134.45（12-04 起改为结案才记，见上节），发货冻结（`dispute hold … deliveries=1`），后台卖家退款被拦（409 `AFTERSALE_DISPUTE_HOLD`），截止时间写入 `evidence_due_by`。UPDATED 比 CREATED 先到也正确处理。
- **提交证据（provide-evidence）**：multipart 的 `input` 部分（application/json，`{"evidences":[…]}`）可用。**一次发多条证据时 PayPal 返回 400 `ITEM_ID_IS_MANDATORY_FOR_MULTIPLE_EVIDENCES`**（要求每条带 item_id，而争议商品没有 item_id）。原实现有运单号时会发 PROOF_OF_FULFILLMENT + OTHER 两条，dev 上 EasyPost 自动打单后必然带运单号，提交失败（后台 503 `PAY_CHANNEL_UNAVAILABLE`）。接入包已改为只发一条：有运单号为 PROOF_OF_FULFILLMENT（带 tracking_info），否则 OTHER，其余字段都进这一条的 notes。单条 OTHER 在沙箱上直接调用返回 200。修复（PR #287）部署到 dev（`1945cb1b`）后用新争议复验：沙箱买家提交未收到货争议 PP-R-HUS-10204127，升级到 CHARGEBACK 后平台登记为拒付（OPEN / needs_response），后台组装并提交证据返回 200，PayPal 收到单条 OTHER 证据，争议转 UNDER_REVIEW。
- 争议提交后 PayPal 进入审核（`UNDER_PAYPAL_REVIEW`），沙箱不会自动结案；结案用沙箱专用的 adjudicate 接口（见上节）或 `accept-claim`。

## 需要用户提供 / 在 PayPal 开发者后台完成

| 项目 | 说明 |
| --- | --- |
| PayPal Business 账号 | 开发者后台 developer.paypal.com 用 Business 账号登录（美国主体）。沙箱会自动生成一对测试账号：Business（商家）与 Personal（买家） |
| 沙箱 REST 应用的 Client ID 与 Secret | Apps & Credentials → Sandbox → Create App（类型 Merchant）。Client ID 是公开值（前端 JS SDK 也用），Secret 是密钥 |
| 应用能力 | 应用详情里确认勾选：Accept payments、**Transaction search**（对账用，默认可能未开）、**Disputes**（争议查询 / 接受 / 提交证据）、Webhooks |
| Webhook 与 Webhook ID | 在应用的 Webhooks 中添加 URL（公网 HTTPS，见第 1 步），订阅下列事件，保存后得到 Webhook ID（验签需要） |
| 沙箱买家账号 | Testing Tools → Sandbox Accounts 中 Personal 账号的邮箱与密码，用于在批准窗口登录付款（可加卡测资金来源被拒） |

订阅的事件：`PAYMENT.CAPTURE.COMPLETED`、`PAYMENT.CAPTURE.PENDING`、`PAYMENT.CAPTURE.DECLINED`、`PAYMENT.CAPTURE.DENIED`、`PAYMENT.CAPTURE.REFUNDED`、`PAYMENT.CAPTURE.REVERSED`、`PAYMENT.REFUND.PENDING`、`PAYMENT.REFUND.FAILED`、`CUSTOMER.DISPUTE.CREATED`、`CUSTOMER.DISPUTE.UPDATED`、`CUSTOMER.DISPUTE.RESOLVED`（`CHECKOUT.ORDER.APPROVED` 可不订阅，后端忽略）。

## 1. 让 PayPal 能访问本机的 webhook 入口

PayPal 只投递到公网 HTTPS 地址，用隧道把网关暴露出去（dev 网关端口 8000，staging 9000；网关把 `/webhooks/` 转发到后端 web）：

```bash
brew install cloudflared
cloudflared tunnel --url http://localhost:8000      # 打印 https://<随机名>.trycloudflare.com；保持该进程运行
```

在应用的 Webhooks 里填 `https://<随机名>.trycloudflare.com/webhooks/paypal`。隧道地址每次重启都会变，变了要在后台改 URL（Webhook ID 不变）。

## 2. 写入 secrets 并重新部署

密钥只放在仓库外的 `~/.config/yuanyuan/{env}.secrets`。部署脚本先读 `deploy/env/{env}.env`（其中 `PAYPAL_CLIENT_ID=mock_paypal_client_dev` 等是模拟阶段的占位值），再读 secrets 文件，同名项覆盖占位值：

```bash
# ~/.config/yuanyuan/dev.secrets（权限 600）
PAYPAL_BASE_URL=https://api-m.sandbox.paypal.com
PAYPAL_CLIENT_ID=…                     # 沙箱 REST 应用 Client ID
PAYPAL_CLIENT_SECRET=…                 # 沙箱 REST 应用 Secret
PAYPAL_WEBHOOK_ID=…                    # 第 1 步得到的 Webhook ID
PAYPAL_ENVIRONMENT=sandbox             # 买家站加载 PayPal JS SDK 并在 CSP 放行 PayPal 来源；后端前端参数同此
# PAYPAL_WEBHOOK_VERIFICATION=api      # 缺省 api（调 verify-webhook-signature）；见第 4 步
```

然后部署：合并到 main 后由自托管 runner 自动执行，也可以手动执行 `scripts/deploy-dev-local.sh`。

- 后端读取 `PAYPAL_*`，对应 `application.yml` 的 `shop.channel.paypal.*`；买家站容器读取 `PAYPAL_ENVIRONMENT`（`src/proxy.ts` 的 `paypalCspSources`：sandbox 放行 `www.paypal.com`、`www.sandbox.paypal.com`、`www.paypalobjects.com`）。
- 结算页的 PayPal 从“模拟批准页弹窗”变为 PayPal JS SDK 的按钮（`components/trade/paypal-button.tsx`）。买家站不需要重新构建（clientId 与环境由后端 `GET /api/buyer/v1/payment-methods/options` 下发）。
- paypal-mock 容器仍会启动，但已不在调用链上。

## 3. 演示与核对

1. 结算页选 PayPal → PayPal 按钮 → 沙箱窗口用 Personal 测试账号登录并批准 → 进入支付结果页为成功。
2. 后台“支付与退款”能看到该支付单：渠道 paypal、方式 PAYPAL、渠道支付号为 PayPal 订单号、扣款号为 capture id。
3. 手续费：收款成功后自动记 FEE 流水（取 capture 的 `seller_receivable_breakdown.paypal_fee`），金额与沙箱商家账户的交易详情一致。
4. 隧道终端和后端日志中 `POST /webhooks/paypal` 返回 2xx。验签失败（400）多半是 `PAYPAL_WEBHOOK_ID` 与后台不一致，或 webhook 指向了另一个应用。
5. 退款：对未发货订单取消或卖家主动退款 → 沙箱商家账户能看到退款；退款单号写在 PayPal 退款的 `invoice_id` 里便于对照。
6. 争议：沙箱 Personal 账号在 sandbox.paypal.com 的 Resolution Center 对该笔付款开争议 → 后台“拒付”出现记录（阶段 INQUIRY 只记录、不暂停退款；升级为 Claim 后暂停退款并发 DisputeOpened）。核对 `CUSTOMER.DISPUTE.*` 的 `status`、`dispute_life_cycle_stage`、`dispute_outcome.outcome_code` 与 `channel-payment` 的 `PayPalJson.disputeStatus` 映射一致（变更 iteration-5 #106，**待沙箱核实**）。
7. 对账（dev 12-05 起已打开 `payment.reconcile.paypal`，每天 UTC 03:00 自动对前一 UTC 日；结果在后台“渠道对账”）：Transaction Search 明细约在交易后 3 小时可查，次日（UTC 03:00 之后）在后台“渠道对账”对前一 UTC 日手动运行 provider = paypal；确认收款（T0006）、退款（T1107）与本地流水逐笔匹配，手续费一致。确认无误后在后台功能开关打开 `payment.reconcile.paypal`（每日自动对账，默认关闭）。
8. 演示脚本：`scripts/demo/iteration-5/paypal.py` 写的是模拟服务阶段的批准方式（`/_mock/orders/{id}/approve`）；沙箱阶段按上面第 1 步人工批准。

## 4. 验签方式

- **api（缺省）**：每条 webhook 调一次 `POST /v1/notifications/verify-webhook-signature`。后端把原始请求体逐字节拼进 `webhook_event`，避免重新序列化导致验签失败。PayPal 接口不可用时 webhook 返回 5xx，PayPal 会重投（另有每小时事件补拉兜底）。
- **cert**：`PAYPAL_WEBHOOK_VERIFICATION=cert`，下载 `PAYPAL-CERT-URL` 的证书本地验签，不调 API。证书地址只接受 https 且主机在白名单（缺省 `api.paypal.com`、`api-m.paypal.com`、`api.sandbox.paypal.com`、`api-m.sandbox.paypal.com`，可用 `PAYPAL_CERT_HOSTS` 覆盖），证书链按 JDK 信任库校验、主题须属于 paypal.com。切换前先在沙箱上用一条真实 webhook 验证通过。

## 5. 切到生产（上线时）

在 `~/.config/yuanyuan/prod.secrets` 写 Live 应用的 `PAYPAL_CLIENT_ID`、`PAYPAL_CLIENT_SECRET`、`PAYPAL_WEBHOOK_ID`（Live 应用里另建 webhook，URL 为 `https://hooks.{base}/webhooks/paypal`）。`deploy/env/prod.env` 已固定 `PAYPAL_BASE_URL=https://api-m.paypal.com`、`PAYPAL_ENVIRONMENT=live`；`scripts/deploy-prod.sh` 检查：配置了 PayPal 就必须三项齐全且不是模拟占位值；没配置时只告警（收银台不展示 PayPal）。

## 6. 切回 paypal-mock

1. 删除 secrets 文件里的 `PAYPAL_BASE_URL`、`PAYPAL_CLIENT_ID`、`PAYPAL_CLIENT_SECRET`、`PAYPAL_WEBHOOK_ID`、`PAYPAL_ENVIRONMENT` 几行。
2. 重新部署。compose 的默认值就是模拟服务（`PAYPAL_BASE_URL=http://paypal-mock:12113`，凭证与 webhook id 用 `deploy/env` 的占位值，买家站 `PAYPAL_ENVIRONMENT=mock`）。

## 模拟服务的常用操作

```bash
# 批准订单（dev 本机端口 12113，staging 22113）；也可在浏览器打开批准页 http://localhost:12113/checkoutnow?token={订单号}
curl -X POST "http://localhost:12113/_mock/orders/{订单号}/approve"
# 资金来源被拒（capture 时 INSTRUMENT_DECLINED）
curl -X POST "http://localhost:12113/_mock/orders/{订单号}/approve?outcome=decline"
# 正式拒付并结案（卖家胜诉）
curl -X POST localhost:12113/_mock/disputes -H 'Content-Type: application/json' -d '{"capture_id":"{capture id}","stage":"CHARGEBACK"}'
curl -X POST "localhost:12113/_mock/disputes/{争议号}/advance?outcome=RESOLVED_SELLER_FAVOUR"
# 最近的 webhook 投递
curl -s localhost:12113/_mock/webhooks
```
