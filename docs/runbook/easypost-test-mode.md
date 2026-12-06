# 切换到 EasyPost 测试环境

开发期还没有 EasyPost 账号和 key，dev / staging 先对接本地模拟服务 easypost-mock（`deploy/docker/easypost-mock`，接口清单见同目录 README）。轨迹 webhook 由模拟服务按 EasyPost 的签名方式自签，投递到网关的 `/webhooks/logistics/easypost`（迭代 3 用户决定 #1）。

用户提供 EasyPost **测试模式** API key（`EZTK…`）后，按本页切换。

## 当前状态（2026-12-03）

**结论**：打单、作废、合并面单、交接单（ScanForm）、预付退货面单、买家自寄跟踪、webhook 轨迹与验签、地址校验都已在 dev 用真实测试接口验证；剩 UPS（Dashboard 未启用）与测试模式验证不了的退费完成、运费调整两类回调。

- **dev 已切到 EasyPost 测试模式**：账号 VoyageSeek LLC（免费账号，未绑卡、未开生产模式）；测试 key 在 Roo 凭证库 `vk_b2705bc0…`（site easypost.com），已写进 `~/.config/yuanyuan/dev.secrets` 的 `# --- EasyPost 测试模式 ---` 块（`EASYPOST_BASE_URL`、`EASYPOST_API_KEY`、`EASYPOST_LABEL_FETCH_BASE_URL=`）；切换前备份 `dev.secrets.bak-20261203-easypost-mock`。
- **staging 已切到 EasyPost 测试模式（2026-12-05）**：与 dev **共用同一测试 key**（免费账号只有一个测试 key），webhook `hook_88550034…` 登记在 `https://hooks-staging.vsmall.cc/webhooks/logistics/easypost/easypost-main`；地址校验同样切到 EasyPost（`ADDRESS_VERIFIER=easypost`）。凭证写在 vs 的 `staging.secrets` 的 `# --- EasyPost 测试模式 ---` 块。共用 key 意味着两个环境都会收到对方的轨迹事件，各自按运单号找不到包裹就忽略（已接受的取舍）。复验（12-05）：staging 两单由 worker 自动买到 USPS 面单，轨迹 webhook 200。切回 easypost-mock：删掉该块重新部署。
- **webhook 已登记（2026-12-03）**：`https://hooks-dev.vsmall.cc/webhooks/logistics/easypost/easypost-main`（EasyPost `hook_f6206f40…`，mode test），签名密钥在 `dev.secrets` 的 `EASYPOST_WEBHOOK_SECRET`（登记时生成，备份 `dev.secrets.bak-20261203-easypost-webhook`）。入口见下面「dev 的固定 webhook 入口」。轮询兜底仍在。
- **地址校验已切到 EasyPost（2026-12-03）**：`dev.secrets` 加 `ADDRESS_VERIFIER=easypost`（与生产 `prod.env` 一致；切换前备份 `dev.secrets.bak-20261203-address-stub`）。买家地址簿的校验、打单前预检、改地址都经接入包调 EasyPost `verify=["delivery"]`；渠道异常时降级为不拦截（`skipped = true`）。买家保存地址允许未通过校验（`verified = false`），所以演示脚本建地址不受影响；用虚构地址会卡住的是打单（见下文“地址必须真实”）和**改地址**（改到编造的地址会被拒）。开启后 12-04 的发布基线 T0 在 dev 47 个全过（基线用真实地址）。切回桩：删掉这一行重新部署。

### dev 的固定 webhook 入口（Cloudflare Tunnel）

用户 2026-12-03 决定：环境用子域区分（生产 `hooks.vsmall.cc`、staging `hooks-staging.vsmall.cc`、dev `hooks-dev.vsmall.cc`），服务商与连接用路径区分（`/webhooks/payment/stripe/…`、`/webhooks/logistics/easypost/…` 等），以后 dev 的 Stripe 等测试 webhook 也登记在 `hooks-dev` 下。一级子域是为了在 Universal SSL 覆盖内。

- Tunnel `shop-dev-hooks`（id `72b5580c-…`）：在 vs 上 `cloudflared tunnel create` 与 `tunnel route dns` 建立（登录证书只在 vs），凭证复制到本机 `~/.cloudflared/shop-dev-hooks/`（600，不入仓库）。
- 连接器在本机以容器运行：`docker run -d --name shop-dev-hooks-tunnel --network shop_default --restart unless-stopped -v $HOME/.cloudflared/shop-dev-hooks:/etc/cloudflared:ro cloudflare/cloudflared:latest tunnel --config /etc/cloudflared/config.yml run`。镜像从 vs `docker save | docker load` 而来。
- ingress 只放 `^/webhooks/` → `http://web:8080`（直连后端，不经网关），其余 `http_status:404`；验签由后端做。
- dev 重新部署不影响隧道容器（compose 网络不重建）；`docker compose down` 或 Colima 重建后要重新 `docker network connect shop_default shop-dev-hooks-tunnel` 或重建容器。
- 本机 T-Mobile 宽带会拦新建域名：直接 curl 可能失败，测试时用 DoH 查到的 Cloudflare IP 加 `--resolve`。核对：`/healthz` 应 404（隧道拒绝），`/webhooks/logistics/easypost` 空请求 400（到达后端）。
- 停用：`docker rm -f shop-dev-hooks-tunnel`；彻底删除在 vs 上 `cloudflared tunnel delete shop-dev-hooks` 并删 DNS 记录 `hooks-dev`，同时在 EasyPost 删掉该 webhook。
- 切换前用模拟服务打的面单（库里 `provider_shipment_id` 是 mock 生成的）在真实 EasyPost 查不到，轮询这些包裹会记 `tracking poll failed`，属预期，不用排查。

### dev 验证记录（2026-12-03，部署 `4e052dab`）

脚本 `~/.cache/shop-easypost/verify_easypost_dev.py`（复用 `scripts/demo/e2e/payment_flows.py`；当时 PayPal 仍是模拟服务，现已改为 Stripe 沙盒卡付款，`--track` 等轨迹到签收；冷静期临时调成 1 分钟，结束后恢复）7 / 7 通过：

- worker 自动打单走真实 EasyPost：USPS GroundAdvantage，`provider_shipment_id` 为 `shp_…`，面单文件在 EasyPost 的 S3，邮资 $6.46，自付款起约 90–110 秒；扫码出库后订单 SHIPPED。
- 后台作废面单：包裹 VOIDED、`void_status` = SUBMITTED（EasyPost 退费异步，之后变 refunded / rejected）。
- 合并打印面单：后端从 EasyPost 主机下载面单生成 PDF（`EASYPOST_LABEL_FETCH_BASE_URL` 为空即可）。
- **地址必须真实**：EasyPost 买面单时会校验地址，演示脚本里的虚构地址（“1 Main St, Edison NJ”、“N Glenarm Pl, Denver”）返回 422 `ADDRESS.VERIFY.FAILURE`，系统按 ADDRESS_INVALID 留在打单异常队列（行为正确）。dev 上要走到打单，仓库与收货地址都用真实地址，例如仓库 388 Townsend St, San Francisco, CA 94107，收货 417 Montgomery St Floor 5, San Francisco, CA 94104。现有 E2E 脚本（iteration-3、payment_flows 的 L05 等）用的是虚构地址，在 dev 上会卡在打单，跑它们之前按第 4 节切回 easypost-mock。
- 轨迹：没有 webhook 时只能靠轮询兜底（每 6 小时，且只查 24 小时无新轨迹的包裹）；webhook 已于同日登记，结果见下面「webhook 验证」。

### webhook 验证（2026-12-03，dev `03dbc515`）

- 测试 tracker（`EZ2000000002`）的 tracker.created 经 `hooks-dev` 投递，dev 返回 200；登记后、重新部署前的几次投递返回 400 `CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID`（后端还是旧密钥），说明验签生效。投递记录用 `GET /v2/events/{id}/payloads` 查（含响应码与正文）。
- 全链路：Stripe 沙盒卡付款（`test_helpers/confirmation_tokens` + `pm_card_visa`）→ 打单 → 扫码出库 → EasyPost 测试面单的模拟轨迹约每分钟推送一次 → 包裹 DELIVERED、订单记录 `delivered_at`，约 10 分钟走完。
- **测试模式的时间戳是假的**：每次推送都按“当前时间”倒推重新生成整套 `tracking_details`，落在一个月前，前后几次的同一状态时间相差 1 分钟。所以 `tracking_event` 会出现同一状态多条、`delivered_at` 早于下单时间的数据，只在测试模式出现，不用排查；依赖签收时间的时限（自动确认、退货窗口）在测试模式下会立即到期。
- dev 的 PayPal 已由另一项工作切到沙盒（同用 `hooks-dev`，路径 `/webhooks/payment/paypal/paypal-vsmall`），验证脚本改用 Stripe 沙盒卡付款，不再走 paypal-mock。

### 其余场景验证（2026-12-03，dev `1945cb1b4`）

脚本 `~/.cache/shop-easypost/verify_easypost_more.py`（同上复用 payment_flows，Stripe 沙盒卡付款）与补充 `followup2.py`，全部通过：

| 场景 | 结果 |
| --- | --- |
| 地址校验（买家 `POST /api/buyer/v1/addresses/verify`） | 真实地址小写输入 → `deliverable = true`、`skipped = false`，标准化建议 `417 MONTGOMERY ST`、`SAN FRANCISCO`、`94104-1129`，`residential = false`；编造地址 → `deliverable = false`、`messages = ["Address not found"]`；`PO Box 7000, 94120` → `poBox = true` |
| 交接单（后台 `POST /api/admin/v1/fulfillment/handovers`，USPS） | 出库后生成批次，`documentUrl` 为 EasyPost 的 ScanForm PDF（`files/scan_form/…`），`provider_handover_id` 为 `sf_…`。只对 USPS 调 ScanForm，其他承运商只建本地交接单 |
| 预付退货面单（PREPAID_LABEL，`is_return`） | 签收后申请退货 → 自动批准、异步买面单：USPS、`shp_…`、面单在 EasyPost S3、面单费 $6.46，买家 `GET …/return-label` 拿到运单号与面单 |
| 预付面单改为买家自寄 | 已有预付面单的售后单登记自寄运单：原面单作废（VOIDED / 退费 SUBMITTED），新建 MANUAL 退货包裹并订阅 tracker；webhook 推进到 OUT_FOR_DELIVERY 后售后单按首扫即退（≤ $100）自动退款 REFUNDED |
| 买家自寄跟踪（BUYER_SELF） | 登记运单后售后单进 WAIT_SELLER_RECEIVE、建 MANUAL 退货包裹并订阅 tracker；轨迹见下一条注意事项 |

- **EasyPost 对同一运单号复用 tracker**：同一账号里已有该运单号的 tracker 时，再次订阅返回原 tracker、**不再推送 webhook**，包裹只能等轮询兜底更新。官方测试运单号是全账号共用的（`EZ2000000002`、`EZ4000000004`、`EZ5000000005`、`EZ6000000006` 在 dev 都已建过 tracker），复测自寄 webhook 时换一个没用过的（2026-12-03 起只剩 `EZ1000000001`、`EZ7000000007`），或改用新买的面单。生产运单号各不相同，只有同一账号里重复订阅同一单号时才会这样。**轮询兜底已实测**：自寄包裹 `EZ4000000004` 登记后没有 webhook，约 27 小时后（24 小时无新轨迹 + 每 6 小时一轮）由 `fulfillment.tracking-poll` 推进到 DELIVERED，售后单照常记首扫、签收并退款成功，不需要改代码。另：系统不允许两张售后单登记同一运单号（`AFTERSALE_TRACKING_INVALID`），所以测试运单号在一个环境里也只能用一次，基线 BL-R02 每轮用随机运单号。
- 测试面单的签收轨迹带随机邮编，后端会记 `RISK delivered zip differs from shipping zip` 告警，只在测试模式出现。
- **测试模式验证不了的**：`refund.successful`（作废后 EasyPost 退费一直停在 submitted，不会走完）与 `shipment.invoice.updated`（运费调整），两者只有对模拟服务的集成测试覆盖，生产首批真实面单后核对一次。

### 用测试 key 核实到的事实

- **打单选项（2026-12-06，直连测试接口，脚本 `~/.cache/shop-easypost/options_probe.py`，报文同接入包）**：保价 `insurance` 正常，另收 `InsuranceFee`（约 1%：150 → 1.50、620 → 6.20），现计入面单成本（platform-spi #937）；签收确认 `delivery_confirmation=SIGNATURE` 正常，运费随之上涨（GroundAdvantage 6.47 → 10.62）；面单备注 `print_custom_1` 正常回显；危险品 `LIMITED_QUANTITY` 正常，**锂电池旧取值 PRIMARY_* / SECONDARY_* / LITHIUM / ORMD 在 USPS 报 invalid、没有报价**，已改用 `CLASS_9_NEW_LITHIUM_DEVICE` / `CLASS_9_NEW_LITHIUM_INDIVIDUAL` / 退货 `CLASS_9_USED_LITHIUM`（#936；单独电池只有 GroundAdvantage）。经接入包在 dev 的复验待 dev 恢复真实测试模式后做。另：发货规则种子的退货规则不接危险品，锂电池商品的预付退货面单会因无匹配规则失败，要在后台发货规则里给退货加上锂电池等级（未改种子）。

- 测试模式询价（SF→SF，1 lb）返回 USPS（GroundAdvantage / Priority / Express）与 **FedExDefault**（EasyPost 自带的 FedEx 账户，carrier 名是 `FedExDefault`，不是 `FedEx`）；**UPS 未启用**，要用须在 Dashboard → Carriers 开。接入包 `CARRIERS` 只认 USPS、UPS，所以现阶段只会买到 USPS。
- `GET /v2/carrier_accounts` 在测试模式返回 `MODE.UNAUTHORIZED`（要生产 key），查承运商账户只能看 Dashboard。
- 官方测试运单号的真实轨迹：`EZ5000000005` 为 `return_to_sender/return`，文字 “Address Does Not Exist - Returning to Sender”（原映射判为 OTHER，已补，checklist F1）；`EZ6000000006` 为 `failure/transit_exception` “Dead Mail”；`EZ4000000004` 为 `delivered/arrived_at_destination`。只用测试 key，不要放生产 key（`EZAK…`）。测试模式买的面单不扣费，也不会真的寄出。

## 需要用户提供 / 在 EasyPost Dashboard 完成

| 项目 | 说明 |
| --- | --- |
| 测试 API key `EZTK…` | Dashboard → Account Settings → API Keys → Test API Key。后端用它调用地址校验、Shipment、Tracker 接口 |
| 承运商账户 | 测试模式默认带 USPS；UPS 需在 Dashboard → Carriers 中启用 EasyPost 的 UPS 账户（一期按费率付费，不必签合同） |
| Webhook 与 `webhook_secret` | 创建 webhook 时设置 `webhook_secret`，EasyPost 用它在 `X-Hmac-Signature` 头里签名；后端用同一个值验签。URL 必须是公网 HTTPS，见第 1 步 |

## 1. 让 EasyPost 能访问本机的 webhook 入口

EasyPost 没有 `stripe listen` 那样的本机转发工具，webhook 只会投递到公网地址，所以要用隧道把网关暴露出去。dev 网关端口为 8000，staging 为 9000；网关把 `/webhooks/` 转发到后端 web。

```bash
brew install cloudflared
cloudflared tunnel --url http://localhost:8000      # 打印 https://<随机名>.trycloudflare.com；保持该进程运行
# 也可以用 ngrok：ngrok http 8000
```

然后用测试 key 创建 webhook（`webhook_secret` 自己生成，记下它）：

```bash
WEBHOOK_SECRET=$(openssl rand -hex 32)
# EASYPOST_TEST_KEY 只在当前终端里 export，不要写进文件；HTTP Basic：key 作用户名、密码为空
curl -s https://api.easypost.com/v2/webhooks \
  -H "Authorization: Basic $(printf '%s:' "$EASYPOST_TEST_KEY" | base64)" \
  -H 'Content-Type: application/json' \
  -d "{\"webhook\":{\"url\":\"https://<随机名>.trycloudflare.com/webhooks/logistics/easypost\",\"webhook_secret\":\"$WEBHOOK_SECRET\"}}"
# 返回 hook_… ；隧道地址每次重启都会变，变了要 PATCH /v2/webhooks/{id} 更新 url，或删掉重建
```

也可以在 Dashboard → Webhooks 中创建，同样要设置 secret。

## 2. 写入 secrets 并重新部署

密钥只放在仓库外的 `~/.config/yuanyuan/{env}.secrets`，不要写进 `deploy/env` 或 `compose.yaml`。部署脚本先读 `deploy/env/{env}.env`（其中 `EASYPOST_API_KEY=mock_easypost_key` 是模拟阶段的占位值），再读 secrets 文件，因此 secrets 里的同名项会覆盖占位值。编辑 dev 的文件：

```bash
# ~/.config/yuanyuan/dev.secrets（权限 600）
EASYPOST_BASE_URL=https://api.easypost.com
EASYPOST_API_KEY=EZTK…                 # 用户提供的测试 key
EASYPOST_WEBHOOK_SECRET=…              # 替换部署脚本为模拟阶段生成的那一行，改成第 1 步的 WEBHOOK_SECRET
ADDRESS_VERIFIER=easypost              # 可选：买家地址校验也改走 EasyPost（默认为本地桩）
```

然后部署：合并到 main 后由自托管 runner 自动执行，也可以手动执行 `scripts/deploy-dev-local.sh`。

- 后端读取 `EASYPOST_BASE_URL`、`EASYPOST_API_KEY`、`EASYPOST_WEBHOOK_SECRET`，对应 `application.yml` 的 `shop.channel.easypost.*`。
- 平台 SPI 计划 M3 起，请求由接入包 `logistics-easypost` 发出，连接是 `shop.biz.connections.easypost-main`：它的 `base-url` 与两个凭证（`apiKey`、`webhookSecret`）都引用上面同一组 `shop.channel.easypost.*`，所以切换时改的仍是这三个变量，不需要另改连接。webhook 也可以登记新路径 `/webhooks/logistics/easypost/easypost-main`（与旧路径等价，收件箱去重相同；正式账号开通时登记新路径属于上线前配置）。
- easypost-mock 容器仍会启动，但已不在调用链上。它的签名密钥与后端同源，所以也会变成新值；这无害，它投递的 test 事件只在你手动推进时才会产生。

## 3. 演示与核对

1. 下单付款，冷静期过后自动打单（或在管理后台发货中心手动打单）。
2. 发货中心能看到运单号；面单链接指向 EasyPost 托管的面单文件（测试面单不能实际使用）。
3. 轨迹：测试模式下 EasyPost 对测试面单与测试运单号推送模拟轨迹（推送节奏以实际为准，不能手动推进）。验证各状态映射时，用官方测试运单号单独建 tracker：`EZ1000000001`…`EZ7000000007`，依次对应 pre_transit、in_transit、out_for_delivery、delivered、return_to_sender、failure、unknown。
4. 隧道终端和后端日志中应能看到 `POST /webhooks/logistics/easypost` 返回 2xx。验签失败多半是 `EASYPOST_WEBHOOK_SECRET` 与创建 webhook 时设置的值不一致。
5. 作废：出库前拦截或改地址时调用 `POST /v2/shipments/{id}/refund`，结果先是 `submitted`，之后异步变为 `refunded` / `rejected`（生产环境 USPS 退费至少 15 天）。
6. **核实退回发件人原因的取值（检查表 F1，变更 iteration-4 #394）**：用 `EZ5000000005`（return_to_sender）等测试轨迹及首批真实退回件，记录每条明细的 `status_detail` 与 `message`，对照履约 `domain/ReturnToSenderReasons` 的映射（status_detail：address_correction → 地址、refused → 拒收、expired → 无人领取；通用 return 时按承运商文字判定）。查询：`SELECT raw_code, description FROM tracking_event WHERE tracking_no = ? ORDER BY event_time`。实际取值与映射不符时补映射表与 `ReturnToSenderReasonsTest` 用例；地址原因的退回件售后应停在“等买家选择”（RTS_CHOICE）。

事件中 `mode` 为 `test`。按设计，生产环境丢弃 test 事件，dev / staging 正常处理：开关为 `EASYPOST_ACCEPT_TEST_EVENTS`（`shop.channel.easypost.accept-test-events`，代码默认 false；compose 默认 true），生产部署必须为 false。

合并打印面单时后端要下载面单文件：模拟服务的面单地址是浏览器地址（localhost），compose 用 `EASYPOST_LABEL_FETCH_BASE_URL=http://easypost-mock:12112` 改走容器内地址；切到真实 EasyPost 时在 secrets 中把它设为空（`EASYPOST_LABEL_FETCH_BASE_URL=`），面单地址按原样下载。

## 4. 切回 easypost-mock

1. 删除 secrets 文件里的 `EASYPOST_BASE_URL`、`EASYPOST_API_KEY` 两行；`ADDRESS_VERIFIER=easypost` 可以保留——easypost-mock 也实现了地址校验（邮编 `00000` 判不可投递，其余都通过），要回到本地桩就一并删掉。
2. 处理 `EASYPOST_WEBHOOK_SECRET`：换回任意随机值，或删掉该行让部署脚本重新生成。
3. 重新部署。

compose 的默认值就是模拟服务：`EASYPOST_BASE_URL=http://easypost-mock:12112`，key 用 `deploy/env` 中的占位值。不再使用的 webhook 在 EasyPost Dashboard 中删除。

## 模拟服务的常用操作

```bash
# 推进轨迹（dev 本机端口 12112，staging 22112）；投递带签名的 tracker.updated 到网关
curl -X POST "http://localhost:12112/_mock/trackers/{运单号}/advance?status=in_transit"
curl -X POST "http://localhost:12112/_mock/trackers/{运单号}/advance?status=delivered"
# 退回发件人并指定原因（可选 status_detail / message；不带时判为其他原因、直接退款）
curl -X POST "http://localhost:12112/_mock/trackers/{运单号}/advance?status=return_to_sender&status_detail=return&message=Return%20to%20Sender%20-%20Insufficient%20Address"
# 作废结果（refund 申请后）
curl -X POST "http://localhost:12112/_mock/shipments/{shp_id}/refund?status=refunded"
# 最近的 webhook 投递记录
curl http://localhost:12112/_mock/webhooks
```

- 演示时想让轨迹自动走完，可在 `deploy/env/{env}.env` 中设 `EASYPOST_MOCK_AUTO_ADVANCE_SECONDS=30`（买面单 30 秒后 in_transit，60 秒后 delivered），然后重新部署。
- 打单失败分支的触发条件（特定邮编或重量）见 `deploy/docker/easypost-mock/README.md` 的“可预测失败”。
- 模拟服务的状态在内存中，容器重启后之前的运单都查不到。这时已打单包裹的轨迹查询会返回 404，须重新打单。

## 注意

- 不要把 `EZTK…` / `EZAK…` 或 webhook secret 写进仓库、Issue、PR 描述或聊天记录。轮换方法：在 Dashboard → API Keys 中重新生成，更新 secrets 文件，然后重新部署。
- 日志、事件、链路中不出现收件人姓名、电话、地址（模拟服务同样只打印方法、路径和状态码）。
- webhook 签名：`X-Hmac-Signature: hmac-sha256-hex=<HMAC-SHA256(NFKD(webhook_secret), 原始请求体)>`，与官方 SDK 的 `validate_webhook` 一致。EasyPost 另有 v2 签名头（`X-Hmac-Signature-V2` + `X-Timestamp` + `X-Path`），模拟服务没有实现；切到真实环境后以实际收到的请求头为准。
