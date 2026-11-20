# CJdropshipping（货源）runbook

平台 SPI 计划 S5（设计变更 `docs/design-changes/platform-spi.md` #362–#369）。供应链核心（`modules/supply`）经接入包 `supply-cj`（`plugins/shop-plugin-supply-cj`）调 CJ API 2.0：目录入库、库存与运费、下单四步与余额付款、订单查询与对账、轨迹、索赔、webhook。

## 开关与登记
- 沿用供应链开关（feature_flag，默认关）：`supply.enabled`、`supply.po.submit`、`supply.sync`，以及 S6 的 `supply.handoff`、S1 的 `inventory.supplier-warehouse`。
- CJ 只有在后台登记了「提供方 cj、连接 cj-main」的供应商（带供应商虚拟仓）并绑定商品后才会被调用。连接 id 全局唯一，一个环境只能有一家 CJ 供应商用 `cj-main`。
- 参数 `supply.po.max-overrun`（缺省 0.05，货款）与运费容差 `supply.po.freight-overrun`（0.10）/ `supply.po.freight-overrun-min`（1.00）：核心下单前预询运费、预期总额含运费，付款前货款与运费分开判定（S3c，platform-spi #348，已解决 #368），用缺省值即可，不要调大。采购单停在 PRICE_ABOVE_MAX 时看工单原因码（FREIGHT_ABOVE_MAX：下单运费比预询高出容差；GOODS_ABOVE_MAX：货款涨价）。

## 现状（沙箱账号到位前）
- dev / staging：compose 的 `cj-mock`（`deploy/docker/cj-mock`，本机端口 dev 12116、staging 22116；接口与控制端点见其 README）。后端 `CJ_BASE_URL=http://cj-mock:12116/api2.0/v1`，API Key / openId 引用指向 compose 里的占位值（不是密钥），`CJ_SANDBOX=true`。cj-mock 的 webhook 推到网关 `http://gateway:8000/webhooks/supply/cj/cj-main`（`CJ_MOCK_WEBHOOK_URL`）。
- 推进订单：`curl -X POST localhost:12116/_mock/orders/<采购单号>/advance`（UNPAID → UNSHIPPED·PENDING → PROCESSING → SHIPPED → DELIVERED）；拆单 `/split`、换运单号 `/tracking`、换订单 id `/change-id`；库存 `curl -X POST localhost:12116/_mock/stock/CJV-MUG-BLUE -d '{"quantity":0}'`；故障 `/_mock/faults`。
- 演示：`python3 -u scripts/demo/platform-spi/supply_cj.py --fast-label`（结果 `docs/demos/platform-spi/`）。
- 生产：`deploy/env/prod.env` 已设正式地址与凭证引用 `secret:prod/cj/api-key`、`open-id`；没有密钥时包照常 ACTIVE（非关键），健康检查为 DOWN。

## 接入 CJ 沙箱 / 正式账号
1. 在 CJ 开发者后台建 API Key，记下账号 openId（webhook 签名密钥）。**预发与生产必须是不同账号**（每个 webhook 主题只能登记一个回调地址）；dev 用沙箱账号。连续 30 天无交易会被停用（`1600014`），预发账号每月做一笔小额交易或告警后登录 MyCJ 手动激活。
2. 仓库外的 secrets 文件：`SHOP_SECRET_<环境>_CJ_API_KEY=<key>`、`SHOP_SECRET_<环境>_CJ_OPEN_ID=<openId>`；该环境设 `CJ_BASE_URL=https://developers.cjdropshipping.com/api2.0/v1`、`CJ_API_KEY_REF=secret:<环境>/cj/api-key`、`CJ_OPEN_ID_REF=secret:<环境>/cj/open-id`、`CJ_SANDBOX=true|false`、`CJ_QPS=<账号等级：Free 1、Plus 2、Prime 4、Advanced 6>`。
3. 部署后核对：web / worker 启动日志 `SPI package supply-cj … active`；后台供应链健康页里 cj-main 的健康说明含 `qps=… points=… sandbox=…`。
4. 回调：`shop.supply.webhook-base-url`（compose 取 `PUBLIC_HOOKS_URL`）配置后，`supply.webhook-health` 会自动 `webhook/set` 登记 `https://hooks.{base}/webhooks/supply/cj/cj-main`；也可在 CJ 后台手工登记。

## 复演（S5 卡「待账号到位后复演」）
dev 配沙箱 key 与 openId、`CJ_SANDBOX=true`、回调登记到 dev 的 hooks 地址后：`createOrderV3`（isSandbox=1）→ `sandbox/simulatePay` → `updateStatus` 逐级推进 → `updateTrackNumber`，核对采购单状态机与事件；同时实测并记入 `docs/handoff.md`：DISPUTE 报文的 status 写法、ORDER 报文的 orderStatus 取值与订单 id 变化时是否带原 id、LOGISTIC 报文换运单号时是否带旧号、重复 orderNumber（1603003）的回显形态、`order/list` 能否按 orderNumber 查、缺货拦截的原因码。复演前 S5 只记「对 cj-mock 通过」。

## 排查
- 调用轨迹：`SELECT operation, outcome, detail, created_at FROM supply_po_call WHERE po_no = '<采购单号>' ORDER BY id`；续传状态在 `supply_purchase_order.adapter_state`（`cp` 为 checkpoint）。
- RATE_LIMITED 频繁：包内按连接的令牌桶 = `CJ_QPS`；QUOTA_EXHAUSTED：积分用尽（listV2 50、商品 / 库存 / 运费 10 分），库存拉取本轮停止，提交与付款只退避。
- PRICE_ABOVE_MAX 工单：见上文 #368。
