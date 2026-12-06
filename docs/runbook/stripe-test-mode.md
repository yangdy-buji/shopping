# 切换到 Stripe 测试环境（迭代 2 退出演示）

> **平台 SPI 计划 M5 之后**：渠道由接入包调用；MC（2026-11-21）起旧实现与切换开关 `spi.cutover.payment` 已删除，只有接入包一条路径。接入包的连接（`stripe-vsmall`、`paypal-vsmall`，`application.yml` 的 `shop.biz.connections`）的凭证与 base-url 直接取自下面这些环境变量对应的配置 `shop.channel.stripe.*` / `shop.channel.paypal.*`，所以切换测试模式的操作不变：改这里的变量即可。复演只跑接入包一遍（原「开关翻成 0 再跑一遍」随 MC 取消）。

> **现状（2026-12-02）**：dev 已切到 Stripe **沙盒** “VOYAGESEEK LLC sandbox”（账号 `acct_1UiJwb…`）。
> **staging（2026-12-05）**：切到独立沙盒 “VOYAGESEEK staging”（账号 `acct_1UjUVz…`），webhook `we_1UjUiY…` 登记在 `https://hooks-staging.vsmall.cc/webhooks/payment/stripe/stripe-vsmall`；密钥写在 vs 的 `~/.config/yuanyuan/staging.secrets` 的 `# --- Stripe 沙盒 ---` 块（切换前备份 `staging.secrets.bak-20261205-real-sandboxes`）。Stripe Tax 同 dev 配置（总部 San Francisco、默认 `txcd_99999999`、登记 CA / CO / NJ / TX），staging 的功能开关 `tax.stripe` 2026-12-05 打开（之前关着，税一直按备用税率估算）。复验（12-05）：4242、3DS 通过、3DS 失败三项通过，webhook 200，tax_transaction COMMITTED。切回 stripe-mock：删掉该块、恢复其上注释掉的 `STRIPE_WEBHOOK_SECRET`，重新部署 staging（部署按 base-url 是否 https 决定起不起 stripe-mock，见 §4）。
> 沙盒已开通 Stripe Tax：总部地址用沙盒测试地址（San Francisco, CA）、默认商品类目 General – Tangible Goods（`txcd_99999999`）、
> 测试登记 CA / CO / NJ / TX（未填税号，列表显示 “Needs attention” 是因为没接 Stripe 的订阅 / 发票 / 付款链接，不影响 Tax Calculation API）。
> 转发服务 `com.yuanyuan.stripe-listen`（launchd）常驻。dev 上自签 Stripe webhook 的演示脚本（`scripts/demo/iteration-2.py`、`iteration-3.py`、`iteration-5/*.py`、`iteration-6/*.py` 等读 `STRIPE_WEBHOOK_SECRET` 的）预期不再适用（见文末“注意”），要跑就先切回（§4）。

### 测试模式与沙盒：key、Tax、CLI 必须来自同一个环境

同一个 Stripe 登录下有两种测试环境，**都发 `sk_test_` / `pk_test_` 前缀的 key**，前缀分不出来：

| | 测试模式（Test mode） | 沙盒（Sandbox） |
| --- | --- | --- |
| 数量 | 每个账号一个，挂在正式账号下（本账号 `acct_1UiPKx…`） | 可建多个，各自独立账号（本项目用 `acct_1UiJwb…`） |
| 设置 | 部分与正式环境共用 | 设置、数据、key 全部独立 |

本项目用**沙盒**。API key、Stripe Tax 配置、`stripe listen` 必须同属一个环境，否则计税为 0 或 webhook 验签失败。
核对 key 所属账号：`stripe get /v1/account --api-key "$STRIPE_API_KEY"`（或 curl 带 Bearer 头） 看 `id`。
Dashboard 左上角账号菜单 → Switch sandbox 切换环境；在 App 内置浏览器里点 Copy key 会失败（面板不能写系统剪贴板），用平时的浏览器复制。

开发期 dev / staging 对接 stripe-mock（Stripe 官方模拟服务，无状态、返回固定样例），webhook 由演示脚本用签名密钥自签（设计变更 iteration-2 决定 #1）。
用户提供 Stripe **测试模式** key 后按本页切换，在真实测试环境跑退出演示。只用测试模式（sk_test / pk_test），不要放 live key。

## 需要用户提供 / 在 Stripe Dashboard 完成

| 项目 | 说明 |
| --- | --- |
| 测试模式 Secret key `sk_test_…` | 后端调用 PaymentIntent 与 Stripe Tax；也可用受限 key（Restricted key），权限至少 PaymentIntents / ConfirmationTokens / Refunds / Events 读写、Tax Calculations / Tax Transactions 读写 |
| 测试模式 Publishable key `pk_test_…` | 买家端 Payment Element（不是秘密，但在构建期写入前端包） |
| 开启 Stripe Tax | Dashboard（测试模式）→ Tax → 开启，填写营业地址（Origin address）与默认税码；在需要代收的州登记（Registrations，测试模式可随意添加，如 CO、CA、NJ、TX）。未登记的州 Stripe Tax 返回 0 税额 |
| Webhook 签名密钥 `whsec_…` | 本机演示用 Stripe CLI 转发时由 `stripe listen` 打印（每台机器 / 每次登录固定）；正式 Dashboard Endpoint 的密钥另行生成 |

## 1. 用 Stripe CLI 把事件转发到本机

dev 的买家站网关（8000）转发 `/webhooks/` 到后端 web；staging 为 9000。支付回调地址用 `/webhooks/payment/stripe/stripe-vsmall`（旧地址 `/webhooks/stripe` 为别名）。

```bash
brew install stripe-cli                         # Homebrew 官方仓库；不需要 stripe/stripe-cli tap
# 签名密钥：用沙盒的 secret key 直接取，不用 stripe login（login 可能选到别的测试环境，且会过期）。
# 同一个 key 取到的 whsec 固定不变，写进 secrets 文件（不要打印到终端或聊天）：
STRIPE_API_KEY=sk_test_… stripe listen --print-secret
```

常驻转发用 launchd 服务（登录后自启、异常退出 30 秒后重启；凭证从 `~/.config/yuanyuan/dev.secrets` 读，key 经环境变量传给 CLI，不出现在 plist 与 `ps` 里）：

```bash
deploy/launchd/install-stripe-listen.sh            # 安装并启动
deploy/launchd/install-stripe-listen.sh --status   # 状态与最近日志（~/Library/Logs/stripe-listen.log，权限 600：启动行含 whsec）
deploy/launchd/install-stripe-listen.sh --remove   # 切回 stripe-mock 时卸载
```

dev.secrets 未配置沙盒（`STRIPE_BASE_URL` 不是 `https://api.stripe.com`）或 key 不是 `sk_test_` / `rk_test_` 时，服务直接退出、不转发。

## 2. 写入 secrets 并重新部署

密钥只放在仓库外的 `~/.config/yuanyuan/{env}.secrets`（部署脚本 source 它；不要写进 deploy/env 或 compose.yaml）。编辑 dev 的文件：

```bash
# ~/.config/yuanyuan/dev.secrets（权限 600）
STRIPE_BASE_URL=https://api.stripe.com
STRIPE_API_KEY=sk_test_…               # 用户提供
STRIPE_PUBLISHABLE_KEY=pk_test_…       # 用户提供；buyer-web 镜像构建参数 NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY
STRIPE_WEBHOOK_SECRET=whsec_…          # 替换部署脚本为 stripe-mock 生成的那一行（stripe listen 打印的值）
```

然后部署（合并到 main 由自托管 runner 自动执行，也可手动）：`scripts/deploy-dev-local.sh`。buyer-web 会带可发布密钥重新构建，结算页出现 Payment Element。

开启真实税务计算（功能开关 `tax.stripe`，种子关闭）：管理后台“系统设置 / 参数与功能开关” → 功能开关页签打开 `tax.stripe`（记审计）。无后台权限时用 SQL：

```bash
docker compose -p shop exec -T mysql mysql -ushop -pshop shop \
  -e "UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'tax.stripe'"
# 各实例的开关缓存 30 秒内刷新；之后结算页不再出现 “Sales tax is estimated”
```

Stripe Tax 不可用或超时时仍按州基础税率降级收单并打标（决定 #2），补算任务 `trade.tax-recalc` 每小时用 Stripe Tax 重算、记录差异并提交税务交易；
差异在管理后台接口 `/api/admin/v1/settlement/tax-recalc`（settlement:read）查看。

## 3. 演示步骤（真实测试卡）

1. 管理后台：建两个不同州的仓、两个商品分别只在一个仓入库（或直接运行 `scripts/demo/iteration-2.py --skip-close` 让脚本准备数据，再在浏览器里下单）
2. 买家站 http://localhost:8000 登录（验证码在 Mailpit http://localhost:8025），把两个商品加入购物车 → 结算，地址选科罗拉多等已在 Stripe Tax 登记的州
3. 结算页显示运费、销售税（不再标注 estimated）与“Ships in 2 packages, one payment”
4. Payment Element 填测试卡：
   - **普通卡** `4242 4242 4242 4242`，任意未来有效期、任意 CVC、任意邮编 → 付款成功，跳到支付结果页“Thank you, your order is placed”
   - **3DS 卡** `4000 0027 6000 3184` → 弹出 3D Secure 验证框，点 “Complete” → 成功；点 “Fail” → 支付失败，订单停在待付款，可在付款时限内重新支付
5. `stripe listen` 的终端应看到 `payment_intent.succeeded` → `[200] POST http://localhost:8000/webhooks/stripe`
6. 核对：
   - 管理后台订单查询：父单下两张子单待发货；库存：两仓各自扣减
   - Mailpit：一封 “Order confirmed: P…”，支付方式为 “Visa ending in 4242”
   - 账本 `/api/admin/v1/settlement/ledger/journals?bizNo={父单号}` 与 `?bizNo={子单号}`：父单收款 = 应付；每张子单合同负债（DEFERRED_REVENUE）= 商品与运费净额、应交销售税（SALES_TAX_PAYABLE）= 税 + 州规定费用；借贷平衡
   - Stripe Dashboard（测试模式）→ Payments：金额与父单应付一致；Tax → Transactions：每张子单一笔，税额与子单税额一致
7. 超时关单：另下一单不付款，15 分钟（+ 1 分钟宽限，任务每分钟一次）后订单关闭、库存释放；Dashboard 中该 PaymentIntent 变为 Canceled

演示脚本 `scripts/demo/iteration-2.py` 的自签 webhook 只适用于 stripe-mock：真实测试环境下 PaymentIntent 由 Stripe 确认并推送事件，脚本里“模拟 Stripe”一步会因签名密钥与事件来源不一致而失败（应改为浏览器用测试卡付款）。

## 4. 切回 stripe-mock

> 部署脚本（PR #311 起）：某个环境的 `STRIPE_BASE_URL` / `EASYPOST_BASE_URL` / `PAYPAL_BASE_URL` 是 `https://` 时不再构建、启动对应模拟服务，compose 里每个模拟服务有自己的 profile；切回模拟服务时把 base-url 改回模拟服务地址再部署，模拟服务会被重新拉起。

执行 `deploy/launchd/install-stripe-listen.sh --remove`；删除 secrets 文件里 `# --- Stripe 沙盒 ---` 块中的 `STRIPE_BASE_URL`、`STRIPE_API_KEY`、`STRIPE_PUBLISHABLE_KEY` 三行（沙盒 key 另存在 `~/.config/yuanyuan/stripe-test.secrets`，切换前的 dev.secrets 备份为 `dev.secrets.bak-20261202-stripe-mock`），把 `STRIPE_WEBHOOK_SECRET` 换回任意 `whsec_` 随机值（或删掉该行让部署脚本重新生成），
关闭 `tax.stripe` 开关，重新部署。compose 的默认值即 stripe-mock（`STRIPE_BASE_URL=http://stripe-mock:12111`、`STRIPE_API_KEY=sk_test_123`）。

## 注意

- 日志、事件、链路中不出现卡信息：卡号只进 Stripe（Payment Element 生成 ConfirmationToken），后端只存品牌、尾号与支付方式身份哈希
- stripe-mock 阶段同步确认一律为固定样例（失败），失败计数会累加（变更 #104）；真实测试环境不受影响
- dev 接沙盒期间，自签 Stripe webhook 的演示步骤（PaymentIntent 由脚本伪造、沙盒里不存在）预期失败，不是回归；跑这些脚本前先切回 stripe-mock（§4）。只走 PayPal 模拟的脚本不受影响
- 不要把 sk_test / whsec 写进仓库、Issue、PR 描述或聊天记录；轮换：Dashboard → Developers → API keys → Roll key，然后更新 secrets 文件并重新部署
