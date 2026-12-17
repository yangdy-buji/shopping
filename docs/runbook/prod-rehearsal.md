# 生产彩排（PROD_REHEARSAL=1）

依据：用户 2026-12-16 同意的美国站上线三步走——① 验证机跑全套 → ② **正式主机用测试凭证彩排** → ③ 审核通过后切 live 凭证。本页是第 ② 步与切到第 ③ 步的做法。主机、部署脚本、密钥清单见 [prod-docker.md](prod-docker.md)。

彩排 = 在正式生产主机、正式域名、正式 compose 项目 `shop-prod` 上，用 `scripts/deploy-prod.sh` 完整走一遍部署（构建、迁移、冒烟），只是支付与物流凭证全是测试的。

## 1. 开关做了什么

开关是 `PROD_REHEARSAL=1`，可写在环境变量、`deploy/env/prod.env` 或 `~/.config/yuanyuan/prod.secrets`（建议写在 secrets，切正式时删一行即可）。打开后 `scripts/deploy-prod.sh`：

| 项 | 正式部署 | 彩排 |
| --- | --- | --- |
| `STRIPE_API_KEY` | 须 `sk_live_` / `rk_live_` | 须 `sk_test_` / `rk_test_`，**live 密钥拒绝** |
| `STRIPE_PUBLISHABLE_KEY` | 须 `pk_live_` | 须 `pk_test_`，live 拒绝 |
| `STRIPE_WEBHOOK_SECRET` | 生产端点的 `whsec_` | 测试模式端点的 `whsec_` |
| `EASYPOST_API_KEY` | Production key（`EZAK`），`EZTK` 拒绝 | 须 Test key（`EZTK`），Production key 拒绝 |
| `EASYPOST_ACCEPT_TEST_EVENTS` | 须 `false` | 须 `true`（测试 key 的轨迹事件都是 `mode=test`） |
| PayPal | 配了就须 live 端点 | 只能不配，或配沙箱：`PAYPAL_BASE_URL=https://api-m.sandbox.paypal.com` 且 `PAYPAL_ENVIRONMENT=sandbox` |
| SES | 须 SES SMTP | 同左；SES 仍在沙箱也行（只告警：只能发给 SES 已验证的地址） |
| 买家站 / 后台镜像 | `shop-buyer-web-prod` / `shop-admin-web` | `shop-buyer-web-rehearsal` / `shop-admin-web-rehearsal`，构建参数 `SHOP_REHEARSAL=1`：买家站每页（含结算、支付页）与后台每页、登录页顶部常显“非正式环境”横幅 |
| 部署成功后 | 记 `prod.releases` | 另追加彩排标记 `~/.config/yuanyuan/prod.rehearsal` |

所以彩排期间**不可能真实收款**：后端只拿到测试密钥，买家站只带测试可发布密钥；任何一项是 live 的，预检就拒绝（退出码 3）。

其余预检（域名、证书、SES、内部密钥、`SECURE_COOKIES` 等）与正式部署完全相同——这正是彩排要验证的。B2B 部署档（`--profile b2b`）不支持彩排开关。

**正式部署不得带开关**：`deploy-prod` 工作流设 `SHOP_FORBID_REHEARSAL=1`，并有一步“拒绝彩排开关”检查 runner 环境、`prod.env` 与 `prod.secrets`；开关出现在任何一处，工作流失败、部署脚本退出码 2。所以彩排只在主机上手动执行。

## 2. 彩排怎么做

前提：主机按 [prod-docker.md](prod-docker.md) 第 1–3 节准备好；公网入口用 Cloudflare Access 挡住（彩排站点不给外人看到，横幅只是第二道提示）。

1. `~/.config/yuanyuan/prod.secrets` 写入：
   ```
   PROD_REHEARSAL=1
   EASYPOST_ACCEPT_TEST_EVENTS=true
   STRIPE_API_KEY=sk_test_…            # 或 rk_test_…
   STRIPE_PUBLISHABLE_KEY=pk_test_…
   STRIPE_WEBHOOK_SECRET=whsec_…       # Stripe Dashboard 测试模式下给 https://hooks.<域名>/webhooks/payment/stripe/stripe-vsmall 建端点后得到
   EASYPOST_API_KEY=EZTK…
   EASYPOST_WEBHOOK_SECRET=…           # EasyPost 测试模式 webhook 的 webhook_secret（≥16 位）
   ```
   其余（SES、域名、Grafana SMTP 等）按 prod-docker.md 第 4 节填真实值。PayPal 不需要就不配。
2. 预检：`scripts/deploy-prod.sh --check`，看到“彩排模式”和“预检通过”。
3. 部署：`git checkout <sha> && scripts/deploy-prod.sh --sha <40 位 sha>`。完成时输出“彩排部署完成”。
4. 走查（经 Cloudflare Access 登录后）：
   - 买家站每页顶部、后台每页与登录页顶部都有“非正式环境”横幅；
   - 用 Stripe 测试卡 `4242 4242 4242 4242` 下单付款，Stripe Dashboard 测试模式里看到这笔付款，后台订单进入待发货；
   - 打单（EasyPost 测试面单）、轨迹回调更新订单；退款走通；
   - 用 SES 已验证的邮箱收验证码与订单邮件；
   - Grafana（ops.<域名>）看板有数据，告警邮件能收到；
   - 备份定时任务跑出全量备份（`scripts/ops/mysql-backup.sh full`）。
5. 有问题修完再按第 3 步部署新的 sha，彩排可以反复做。

## 3. 切正式（第 ③ 步）

彩排库里是测试订单、测试支付与物流记录，**不能带进正式**。部署脚本见到彩排标记 `prod.rehearsal` 就拒绝正式部署，直到下面做完：

1. 停掉并清空彩排数据（MySQL、OpenSearch、MinIO、lgtm 数据卷全部删除；确认这台主机上没有别的需要保留的数据）：
   ```bash
   set -a; . deploy/env/prod.env; set +a
   docker compose --profile app --profile obs down -v
   ```
   彩排期间备份目录里的备份也是测试数据，一并删除或移走。
2. 改 `~/.config/yuanyuan/prod.secrets`：删掉 `PROD_REHEARSAL` 与 `EASYPOST_ACCEPT_TEST_EVENTS=true` 两行；Stripe / EasyPost 换成 live 密钥与生产 webhook 签名密钥（第 4 节清单；也可以放 SSM Parameter Store，部署前取到 secrets 文件）。
3. 删除彩排标记：`rm ~/.config/yuanyuan/prod.rehearsal`。
4. 预检 `scripts/deploy-prod.sh --check` 通过后，用 `deploy-prod` 工作流正式部署（不再出现横幅）。
5. Stripe / EasyPost 测试模式下建的 webhook 端点可以留着或删除，不影响正式。

`prod.releases` 里留有彩排部署过的 sha，迁移前向兼容检查会相对它比较，这是对的（正式库从空库执行全部迁移）。
