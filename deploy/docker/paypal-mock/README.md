# paypal-mock：PayPal REST 本地模拟服务

开发期还没有 PayPal 沙箱账号，dev 与 staging 先对接这个本地模拟服务，做法和 easypost-mock 一样（用户决定 2026-11-03，迭代 5 切片 5E）。拿到沙箱凭证后按 `docs/runbook/paypal-test-mode.md` 改配置切换。

- 只实现一期 PayPal 渠道用到的接口：OAuth2、Checkout Orders v2、Payments v2（captures / refunds）、webhook（签名投递、验签接口、事件补拉）、Transaction Search、Disputes。字段名、id 形态（订单 / capture / refund 为 17 位大写字母数字，争议为 `PP-D-…`）、金额字符串（`{"currency_code":"USD","value":"10.00"}`）与错误体 `{name, message, debug_id, details:[{issue, description}]}` 与官方一致。
- 只用 Node 22 标准库，不依赖第三方包。状态默认在内存；设置 `PAYPAL_MOCK_STATE_FILE` 时落盘（见下文“状态落盘”），dev / staging 的 compose 已挂卷，部署重建容器后订单与交易明细仍在。签名密钥始终只在内存、每次启动重新生成（见下文）。
- 日志只打印方法、路径和状态码，不打印请求体（付款人姓名、邮箱属于个人信息）。模拟的付款人是合成数据（`Mock Buyer`、`sb-…@personal.example.com`）。

## 运行

compose 里作为依赖服务启动（与 easypost-mock 一样不挂 profile；生产 `deploy/compose.prod.yaml` 把它放到从不启用的 `dev-mocks`）。dev 端口 12113，staging 22113，只绑本机回环；容器内后端经 `http://paypal-mock:12113` 访问。

```bash
node deploy/docker/paypal-mock/server.mjs                     # 监听 :12113
docker build -t shop-paypal-mock:local deploy/docker/paypal-mock
node --test deploy/docker/paypal-mock/test.mjs                # 接口、签名与状态落盘测试（CI mocks 作业同样执行）
```

| 环境变量 | 说明 |
| --- | --- |
| `PORT` | 监听端口，默认 12113 |
| `PAYPAL_MOCK_CLIENT_ID` / `PAYPAL_MOCK_CLIENT_SECRET` | OAuth 校验的 client 凭证。compose 中与后端的 `PAYPAL_CLIENT_ID` / `PAYPAL_CLIENT_SECRET` 同源（模拟阶段为 `deploy/env/*.env` 的固定占位值）；为空时接受任意非空凭证 |
| `PAYPAL_MOCK_WEBHOOK_ID` | 签名与验签使用的 webhook id。compose 中与后端的 `PAYPAL_WEBHOOK_ID` 同源 |
| `PAYPAL_MOCK_WEBHOOK_URL` | webhook 投递地址。compose 中为 `http://gateway:8000/webhooks/paypal`。未配置时只记录、不投递 |
| `PAYPAL_MOCK_STATE_FILE` | 状态文件路径（JSON）。为空时只在内存、重启即清空（测试缺省）。compose 中为 `/data/state.json`，`/data` 挂命名卷 `paypal-mock-data` |
| `PAYPAL_MOCK_PUBLIC_BASE_URL` | 批准页（`links[rel=approve]`）与证书地址的前缀，须是浏览器能打开的地址。compose 中为 `http://localhost:${PAYPAL_MOCK_HOST_PORT}`；未设置时取请求的 Host |

鉴权与官方相同：`POST /v1/oauth2/token`（HTTP Basic client_id:secret，`grant_type=client_credentials`）换 `access_token`（有效 9 小时），其余 `/v1`、`/v2` 接口带 `Authorization: Bearer <token>`，无效或过期返回 401 `invalid_token`。`/_mock/*` 与批准页不需要鉴权。

写接口支持 `PayPal-Request-Id` 幂等（同一请求号 6 小时内返回首次的成功结果；失败结果不缓存，可用同一请求号重试，与官方一致）。

## 状态落盘

UAT E19：状态只在内存时，每次部署重建容器都会清空，渠道日对账把之前的收款 / 手续费记成 LOCAL_ONLY 假差异。现在：

- 落盘内容：access token、订单、capture、退款、授权、争议、`PayPal-Request-Id` 幂等记录、webhook 事件（补拉用）、Transaction Search 明细、“下一笔退款结果”设定、付款人序号。不落盘：webhook 签名用的 transmission 记录与最近投递记录（签名密钥重启即换，旧事件本来就无法再验签）。
- 写入时机：每个非 GET 请求处理完、每次生成 webhook 事件后防抖 200 ms 写一次；收到 SIGTERM / SIGINT 关闭时再写一次。写入是原子的：先写同目录的 `state.json.tmp-<pid>`，再 `rename` 覆盖。
- 读回：启动时读取并把订单里的 capture / authorization 重新指向同一对象（否则退款后 `GET /v2/checkout/orders/:id` 里的 capture 状态不跟着变）。文件损坏时改名为 `state.json.corrupt-<时间戳>` 留存，以空状态启动，不会反复崩溃重启。
- compose：dev 与 staging 共用 `compose.yaml`，命名卷按项目隔离（dev 的模拟服务 2026-11-22 起在 vs 上：`shop-mocks_paypal-mock-data`；staging 在 vs 上：`shop-staging_paypal-mock-data`；本机旧卷 `shop_paypal-mock-data` 留作回退）；`scripts/dev-reset.sh`（`down --volumes`）会一并清空。生产不启动本服务。
- 清空模拟数据：`docker compose stop paypal-mock && docker compose rm -f paypal-mock && docker volume rm shop_paypal-mock-data`，再按部署脚本启动（会让之前的 PayPal 交易在对账里变成 LOCAL_ONLY，属预期）。

## PayPal 接口（子集）

| 接口 | 行为 |
| --- | --- |
| `POST /v2/checkout/orders` | 建单。只支持一个 purchase unit、USD；`intent` 为 CAPTURE 或 AUTHORIZE；保留 `custom_id` / `invoice_id` / `description`。返回 201，`status: CREATED`，`links` 含 `approve`（`{PUBLIC_BASE_URL}/checkoutnow?token={id}`） |
| `GET /v2/checkout/orders/:id` | 查询。批准后带 `payer`（payer_id 13 位）与 `payment_source.paypal`；capture 后带 `purchase_units[0].payments.captures[0]` |
| `POST /v2/checkout/orders/:id/capture` | 扣款。未批准 422 `ORDER_NOT_APPROVED`；重复 422 `ORDER_ALREADY_CAPTURED`；AUTHORIZE 单 422 `ACTION_DOES_NOT_MATCH_INTENT`。成功时 capture 带 `seller_receivable_breakdown`（手续费见下）与 `supplementary_data.related_ids.order_id`，并投递 `PAYMENT.CAPTURE.COMPLETED` |
| `POST /v2/checkout/orders/:id/authorize` | 授权（设计预留的授权后扣款；一期不用） |
| `GET /v2/payments/captures/:id` | 查询 capture（状态 COMPLETED / PENDING / DECLINED / PARTIALLY_REFUNDED / REFUNDED） |
| `POST /v2/payments/captures/:id/refund` | 退款（不带 amount 为退余额）。成功投递 `PAYMENT.CAPTURE.REFUNDED`；按美国现行规则退款不退手续费（`paypal_fee` 为 0.00） |
| `GET /v2/payments/refunds/:id` | 查询退款 |
| `POST /v1/notifications/verify-webhook-signature` | 验签（见下文），返回 `{"verification_status":"SUCCESS"\|"FAILURE"}` |
| `GET /v1/notifications/webhooks-events` | 事件补拉：`start_time` / `end_time` / `event_type` / `page_size`（≤ 100，超过回 400），时间只接受整秒（带小数秒回 400，同官方），按创建时间倒序，`links[rel=next]` 翻页 |
| `GET /v1/reporting/transactions` | Transaction Search：`start_date` / `end_date`（ISO 8601，接受 `+0000` 写法，跨度 ≤ 31 天）、`page_size`（≤ 500）、`page`；返回 `transaction_details[].transaction_info` 与 `total_pages` |
| `GET /v1/customer/disputes?disputed_transaction_id=` | 按收款号列出争议（对账用） |
| `GET /v1/customer/disputes/:id` | 查询争议 |
| `POST /v1/customer/disputes/:id/accept-claim` | 接受索赔：结案为 `ACCEPTED` 并投递 `CUSTOMER.DISPUTE.RESOLVED` |
| `POST /v1/customer/disputes/:id/provide-evidence` | 提交证据（官方为 multipart，模拟服务只记录收到，不解析文件）：状态转 `UNDER_REVIEW` 并投递 `CUSTOMER.DISPUTE.UPDATED` |

手续费按 PayPal 美国标准结账费率 3.49% + $0.49（四舍五入到分），便于断言：$100.00 → $3.98。

交易明细（Transaction Search）的事件码：收款 `T0006`（`fee_amount` 为负数）、退款 `T1107`（金额为负，`paypal_reference_id` 为 capture id）、争议冻结 `T1110`（状态 P）/ 释放 `T1111`（状态 D）、拒付买家胜的扣回 `T1106` 与争议费 `T0114`（$15，只在冻结过的争议判 RESOLVED_BUYER_FAVOUR 时）、提现到银行 `T0400`（与沙箱 2026-12-04 核实的形态一致）。争议带 `fund_movements`：冻结 HOLD_PLACED，卖家胜 HOLD_RELEASED，买家胜 / 接受 DISPUTE_SETTLEMENT（买卖双方各一条），买家胜另加 DISPUTE_FEE。

## 可预测失败

| 触发 | 结果 |
| --- | --- |
| 金额不是两位小数的字符串 | 400 `INVALID_PARAMETER_SYNTAX` |
| 币种不是 USD | 422 `CURRENCY_NOT_SUPPORTED` |
| 批准时 `outcome=decline` | capture 422 `INSTRUMENT_DECLINED`，订单回到 `PAYER_ACTION_REQUIRED`（可重新批准） |
| 批准时 `outcome=pending` | capture 为 `PENDING`（`status_details.reason = PENDING_REVIEW`），用 `/_mock/captures/:id/complete` 推进 |
| 退款超过余额 | 422 `REFUND_AMOUNT_EXCEEDED` |
| 已全额退款 | 422 `CAPTURE_FULLY_REFUNDED` |
| capture 超过 180 天（`/_mock/captures/:id/age?days=181`） | 422 `REFUND_TIME_LIMIT_EXCEEDED`（后端按永久失败转线下退款） |
| `/_mock/refunds/next?status=PENDING\|FAILED` 后的下一笔退款 | 退款为 PENDING（投递 `PAYMENT.REFUND.PENDING`）或 FAILED（投递 `PAYMENT.REFUND.FAILED`） |

## 模拟控制接口（非 PayPal 官方，前缀 /_mock）

| 接口 | 行为 |
| --- | --- |
| `GET /_mock/health` | 健康检查 |
| `GET /checkoutnow?token={orderId}` | 模拟批准页（HTML）：“Approve payment”“Approve (card will be declined)”“Cancel and return”。批准或取消后，若由弹窗打开则向 `window.opener` 发 `postMessage({source:"paypal-mock", status:"approved"\|"canceled", orderID, payerID})` 并关闭，否则跳回建单时的 `return_url` / `cancel_url`。买家站据此在弹窗中完成批准（真实环境用 PayPal JS SDK） |
| `POST /_mock/orders/:id/approve?payer=&outcome=` | 不经页面直接批准（演示脚本与测试用）。`payer` 为付款人标签（同一标签 = 同一 PayPal 账户 = 同一 payer id）；不传时取订单 `custom_id`（同一买家同一 payer id）。`outcome`：approve（缺省）/ decline / pending。投递 `CHECKOUT.ORDER.APPROVED` |
| `POST /_mock/captures/:id/complete?status=COMPLETED\|DECLINED` | 推进处理中的 capture，投递 `PAYMENT.CAPTURE.COMPLETED` / `PAYMENT.CAPTURE.DECLINED` |
| `POST /_mock/captures/:id/age?days=N` | 把 capture 的时间往前拨 N 天（测超期退款） |
| `POST /_mock/refunds/next?status=` | 设定下一笔退款结果（PENDING / FAILED / COMPLETED） |
| `POST /_mock/refunds/:id/complete?status=COMPLETED\|FAILED` | 推进处理中的退款并投递对应事件 |
| `POST /_mock/disputes` | 建争议：`{"capture_id", "reason", "stage": "INQUIRY"\|"CHARGEBACK"\|…, "amount": "10.00"}`；投递 `CUSTOMER.DISPUTE.CREATED`。正式阶段（非 INQUIRY）同时记一条 T1110 冻结明细（状态 P）和 HOLD_PLACED |
| `POST /_mock/disputes/:id/advance?stage=&status=&outcome=` | 推进争议：改阶段 / 状态投递 `CUSTOMER.DISPUTE.UPDATED`；带 `outcome`（RESOLVED_SELLER_FAVOUR、RESOLVED_BUYER_FAVOUR、ACCEPTED 等）结案并投递 `CUSTOMER.DISPUTE.RESOLVED` |
| `POST /_mock/payouts?amount=` | 记一条提现到银行明细（T0400），日对账 PAYOUT 用 |
| `GET /_mock/webhooks` | 最近 50 次投递（事件 id、类型、状态码或错误）；`?full=1` 另带原始请求头与请求体，测试与演示据此重放 |
| `POST /_mock/webhooks/:eventId/resend` | 原样重发某个事件（新的 transmission id 与签名），测重放幂等 |
| `POST /_mock/oauth/expire-tokens` | 作废全部 access token（测 401 后刷新 token） |

```bash
# 例：直接批准订单（dev 本机端口 12113）
curl -X POST "http://localhost:12113/_mock/orders/5O190127TN364715T/approve"
# 例：对某笔 capture 发起正式拒付，再按卖家胜诉结案
curl -X POST localhost:12113/_mock/disputes -H 'Content-Type: application/json' -d '{"capture_id":"3C679366HH908993F","stage":"CHARGEBACK"}'
curl -X POST "localhost:12113/_mock/disputes/PP-D-123456/advance?outcome=RESOLVED_SELLER_FAVOUR"
```

## webhook 格式与验签

- 事件信封与官方一致：`{id: "WH-…", event_version: "1.0", create_time, resource_type, resource_version, event_type, summary, resource, links}`。
- 事件类型：`CHECKOUT.ORDER.APPROVED`、`PAYMENT.CAPTURE.COMPLETED` / `PENDING` / `DECLINED`、`PAYMENT.CAPTURE.REFUNDED`、`PAYMENT.REFUND.PENDING` / `FAILED`、`CUSTOMER.DISPUTE.CREATED` / `UPDATED` / `RESOLVED`。
- 请求头：`PAYPAL-TRANSMISSION-ID`、`PAYPAL-TRANSMISSION-TIME`、`PAYPAL-TRANSMISSION-SIG`、`PAYPAL-CERT-URL`、`PAYPAL-AUTH-ALGO: SHA256withRSA`、`PAYPAL-AUTH-VERSION: v2`。
- 签名按 PayPal 规则：签名串 = `transmission_id|transmission_time|webhook_id|crc32(原始请求体)`（CRC32 十进制无符号），SHA256withRSA，base64。签名用的 RSA 2048 **测试密钥在启动时生成、只在内存**（不落盘、不进仓库；重启后旧事件无法再验签，属预期），公钥可在 `GET /_mock/certs/webhook-public.pem` 查看。
- **模拟服务支持的验签方式：API 验签**（PayPal 推荐的 `POST /v1/notifications/verify-webhook-signature`）。后端缺省 `PAYPAL_WEBHOOK_VERIFICATION=api`：把原始请求体逐字节拼进验签请求的 `webhook_event`（PayPal 已知问题：重新序列化会改变字节导致验签失败）。模拟服务按 transmission id 找到当初签名的原文，核对 webhook id、证书地址、事件内容一致且签名正确才返回 SUCCESS，事件被改写过返回 FAILURE。
- **证书本地验签（`PAYPAL_WEBHOOK_VERIFICATION=cert`）模拟服务不支持**：该方式要下载 `PAYPAL-CERT-URL` 的 X.509 证书并按 PayPal CA 链校验，Node 标准库不能签发证书，且自签证书在后端的主机白名单（只允许 `api(-m)(.sandbox).paypal.com` 的 https）与信任链校验下必然被拒。后端的证书模式由 channel-payment 单测（运行时用 keytool 生成自签证书作为信任锚）覆盖；接入沙箱后可在沙箱上切换验证。
- 每个事件投递一次、超时 10 秒、不重试（官方会按退避重试 3 天）；只起依赖、网关不在时投递失败属预期，可在 `/_mock/webhooks` 查看。后端另有每小时的事件补拉（`webhooks-events`）兜底。
