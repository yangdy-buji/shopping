# easypost-mock：EasyPost v2 本地模拟服务

开发期还没有 EasyPost 账号和 key，所以 dev 与 staging 都先对接这个本地模拟服务，做法和 stripe-mock 一样（迭代 3 用户决定 #1）。拿到测试 key 后按 `docs/runbook/easypost-test-mode.md` 改配置切换。

- 只实现履约会用到的 EasyPost v2 接口。字段名、对象 id 前缀（`adr_` / `prcl_` / `shp_` / `rate_` / `pl_` / `trk_` / `evt_` / `rfnd_` / `ca_`）和错误体 `{"error":{"code","message","errors":[]}}` 与官方一致，金额为字符串。
- 只用 Node 22 标准库，不依赖第三方包。状态存在内存里，重启即清空。
- 日志只打印方法、路径和状态码，不打印请求体（地址、姓名、电话属于个人信息）。

## 运行

compose 里作为依赖服务启动，`docker compose up -d` 时一并起来。dev 端口为 12112，staging 为 22112，只绑本机回环；容器内后端通过 `http://easypost-mock:12112` 访问。单独运行：

```bash
node deploy/docker/easypost-mock/server.mjs                      # 监听 :12112
docker build -t shop-easypost-mock:local deploy/docker/easypost-mock
node --test deploy/docker/easypost-mock/test.mjs                 # 接口与签名测试（CI 同样执行）
```

| 环境变量 | 说明 |
| --- | --- |
| `PORT` | 监听端口，默认 12112 |
| `EASYPOST_MOCK_WEBHOOK_URL` | webhook 投递地址。compose 中为 `http://gateway:8000/webhooks/logistics/easypost`。未配置时只更新状态，不投递 |
| `EASYPOST_MOCK_WEBHOOK_SECRET` | webhook 签名密钥。compose 中与后端的 `EASYPOST_WEBHOOK_SECRET` 同源；为空时不带签名头 |
| `EASYPOST_MOCK_PUBLIC_BASE_URL` | `label_url` 和 tracker `public_url` 的前缀，须是浏览器能打开的地址（管理后台要打开面单打印）。compose 中为 `http://localhost:${EASYPOST_MOCK_HOST_PORT}`；未设置时取请求的 Host。注意：后端容器内的 localhost 指向它自己，服务端下载面单（如转存 S3）时，适配器须把 host 换成 `easypost-mock:12112` |
| `EASYPOST_MOCK_AUTO_ADVANCE_SECONDS` | 自动推进，演示用。大于 0 时，买面单 N 秒后轨迹推进到 `in_transit`，2N 秒后推进到 `delivered`，每一步都投递 webhook。已申请作废的面单不再推进。默认关闭 |

鉴权与官方相同，用 HTTP Basic（API key 作用户名、密码留空），也接受 `Bearer <key>`。key 任意非空即可，空或缺失返回 401 `UNAUTHORIZED`。`/_mock/*` 与 `/labels/*` 不需要鉴权。

请求体支持 JSON（官方 SDK 和现有 `EasyPostAddressVerifier` 都用 JSON），也支持 `application/x-www-form-urlencoded` 的方括号写法，例如 `address[zip]=…&verify[]=delivery`。

## EasyPost 接口（子集）

| 接口 | 行为 |
| --- | --- |
| `POST /v2/addresses` | 创建地址，返回 201 和 Address。带 `verify: ["delivery"]`（或 `true`、`["zip4"]`）时返回 `verifications.delivery {success, errors[], details}`；校验成功时 street / city / state 转为大写，与真实接口一样。带 `verify_strict` 且校验失败时返回 422 `ADDRESS.VERIFY.FAILURE` |
| `POST /v2/addresses/create_and_verify` | 相当于 verify_strict，成功时返回 `{address}` |
| `GET /v2/addresses/:id` | 查询地址 |
| `POST /v2/shipments` | 创建 Shipment，返回 201，带 `rates`（见下方费率表）、`parcel`、`to_address`、`from_address`、`messages`。支持 `is_return`、`options`、`reference`。带 `carrier` + `service` 时一并购买（one-call buy） |
| `GET /v2/shipments/:id` | 查询 Shipment，其中 tracker 为当前状态 |
| `POST /v2/shipments/:id/buy` | 请求体为 `{rate: {id}}`，可带 `insurance`。返回 Shipment：`tracking_code`、`selected_rate`、`postage_label`（`label_url` 指向本服务的 PDF，4×6）、`tracker`（初始为 `pre_transit`）和 `fees`。同时异步投递 `tracker.created` |
| `POST /v2/shipments/:id/refund` | 作废面单。未被扫描（轨迹为 `pre_transit` / `unknown`）时 `refund_status: "submitted"`，已扫描时为 `"rejected"`。重复申请返回 422 `SHIPMENT.REFUND.UNAVAILABLE`，未买面单返回 422 `SHIPMENT.POSTAGE.REQUIRED` |
| `POST /v2/trackers` | 请求体为 `{tracker: {tracking_code, carrier}}`。同一运单号返回已有 tracker。支持官方测试运单号 `EZ1000000001`…`EZ7000000007`，依次对应 pre_transit、in_transit、out_for_delivery、delivered、return_to_sender、failure、unknown。其他运单号从 `pre_transit` 开始（与官方不同：官方测试模式只接受 EZ 测试运单号）；未传 carrier 时，`1Z` 开头视为 UPS，其余视为 USPS |
| `GET /v2/trackers/:id` | 查询 tracker（含全部 `tracking_details`） |

轨迹明细的 `tracking_location`：买面单生成的 tracker 在派送中、待自提、已签收时取 Shipment 的实际目的地（正向为 `to_address`；退货面单收发件人对调，为请求里的 `from_address`），其余状态在始发地 SAN FRANCISCO, CA 94107；直接 `POST /v2/trackers` 创建的 tracker 一律为 94107。履约据签收邮编核对退货仓与收货地址（不一致标 DEST_MISMATCH）。
| `GET /labels/:pl_id.pdf` | 面单 PDF（合法的单页 PDF，含承运商服务、收发件地址和运单号文字）。退货面单上收发件人对调，Shipment 响应里的地址保持请求原样 |

费率按重量确定，便于测试断言具体金额。计费磅数 = ceil(oz / 16)，最少 1 磅：

| 承运商 / 服务 | 费率（美元） | delivery_days | 重量上限 |
| --- | --- | --- | --- |
| USPS `GroundAdvantage` | 4.50 + 0.60 × 磅 | 3 | 1120 oz（70 磅） |
| USPS `Priority` | 8.50 + 1.10 × 磅 | 2 | 1120 oz |
| UPS `Ground` | 11.00 + 0.35 × 磅 | 4 | 2400 oz（150 磅） |

超过上限的服务不返回 rate，并在 `messages` 中写明原因。`retail_rate` 为 rate × 1.15，`list_rate` 为 rate × 1.1。运单号格式：USPS 为 `9400` 开头的 22 位数字，UPS 为 `1Z` 开头。

## 可预测失败（测试打单失败分支用）

| 触发条件 | 接口 | 结果 |
| --- | --- | --- |
| 地址 `zip = 00000` | `POST /v2/addresses` 带 `verify` | 201，`verifications.delivery.success = false`，errors 为 `E.ADDRESS.NOT_FOUND` / `Address not found` |
| 地址 `zip = 00000` | `verify_strict` / `create_and_verify` | 422 `ADDRESS.VERIFY.FAILURE` |
| 缺 `street1` | 地址校验 | `success = false`，errors 为 `E.STREET.MISSING` |
| `parcel.weight` 缺失或 ≤ 0 | `POST /v2/shipments` | 422 `PARCEL.PARAMETERS.INVALID` |
| 缺 `to_address` 或 `from_address` | `POST /v2/shipments` | 422 `SHIPMENT.INVALID` |
| `to_address.zip = 00422` | `POST /v2/shipments` | 422 `SHIPMENT.INVALID` |
| `parcel.weight > 2400` oz | `POST /v2/shipments` | 201，`rates` 为空，`messages` 写明原因 |
| `parcel.weight = 666`（oz） | `POST /v2/shipments/:id/buy` | 422 `SHIPMENT.POSTAGE.FAILURE` |
| `to_address.zip = 00666` | `POST /v2/shipments/:id/buy` | 422 `SHIPMENT.POSTAGE.FAILURE`（006 前缀属 PR：经买家地址簿保存时州须填 PR，地址簿校验 ZIP 与州一致，iteration-5 #734） |
| `to_address.zip = 00402` | `POST /v2/shipments/:id/buy` | 402 `PAYMENT_REQUIRED`（钱包余额不足） |
| rate 不属于该 shipment | `POST /v2/shipments/:id/buy` | 422 `SHIPMENT.MISSING_RATE` |
| 重复购买 | `POST /v2/shipments/:id/buy` | 422 `SHIPMENT.POSTAGE.EXISTS` |

错误码取自官方 [Errors Guide](https://docs.easypost.com/guides/errors-guide)。

## 模拟控制接口（非 EasyPost 官方，前缀 /_mock）

| 接口 | 行为 |
| --- | --- |
| `GET /_mock/health` | 健康检查 |
| `POST /_mock/trackers/:tracking_code/advance?status=…` | 推进轨迹：追加一条 tracking_detail，并投递 `tracker.updated`。status 可取 pre_transit、in_transit、out_for_delivery、available_for_pickup、delivered、return_to_sender、failure、error、cancelled、unknown（即设计“轨迹状态映射”全集），缺省为 in_transit，非法值返回 400。可选 `status_detail`（小写字母与下划线，如 `address_correction`、`refused`、`expired`、`return`）与 `message`（承运商文字，≤ 512 字）覆盖该条明细与 tracker 的 status_detail 及文字，用于模拟退回发件人的具体原因（履约按它们判定地址 / 拒收 / 无人领取，见 iteration-4 #394），例如 `?status=return_to_sender&status_detail=return&message=Return%20to%20Sender%20-%20Insufficient%20Address`；不传时用默认文字。明细的 `datetime` 严格递增（同一秒内连推时加 1 秒），避免下游按 event_time 去重时吞掉事件。响应为 `{tracker, webhook}`，其中 webhook 为投递结果；投递失败不影响状态更新 |
| `GET /_mock/trackers/:tracking_code` | 按运单号查询 tracker（tracker 的 `public_url` 指向这里） |
| `POST /_mock/shipments/:id/refund?status=refunded\|rejected` | 设定作废结果。refunded 时投递 `refund.successful`（result 为 Refund 对象） |
| `GET /_mock/webhooks` | 最近 50 次 webhook 投递记录（事件 id、类型、状态码或错误） |

```bash
# 例：把运单推进到已签收（dev 本机端口 12112）
curl -X POST "http://localhost:12112/_mock/trackers/9400…/advance?status=delivered"
```

## webhook 格式与签名

- 投递 EasyPost Event 对象：`{id: "evt_…", object: "Event", mode: "test", description: "tracker.updated", previous_attributes: {status: <旧状态>}, result: <Tracker>, pending_urls, completed_urls, created_at, updated_at, user_id, status}`。
- 事件类型：`tracker.created`（买面单或创建 tracker 时）、`tracker.updated`（推进时）、`refund.successful`。
- `mode` 固定为 `test`。设计要求生产环境丢弃 test 事件。
- 签名头 `X-Hmac-Signature: hmac-sha256-hex=<hex>`，值为 HMAC-SHA256(key = NFKD 规范化后的 webhook_secret 的 UTF-8 字节, message = 原始请求体)。依据：
  - 官方 [Webhooks Guide](https://docs.easypost.com/guides/webhooks-guide)：事件带 `X-Hmac-Signature` 头，用 SDK 的 `validate_webhook()` 校验。
  - 官方 SDK 实现 [easypost-python `validate_webhook`](https://github.com/EasyPost/easypost-python/blob/master/easypost/util.py)：NFKD 规范化密钥，HMAC-SHA256 整个请求体，前缀 `hmac-sha256-hex=`，常量时间比较。
- 只实现上述 v1 签名。EasyPost Help Center 另有一种 v2 方案（`X-Hmac-Signature-V2` + `X-Timestamp` + `X-Path`，签名内容包含时间戳、方法、路径和请求体），其原文需要登录才能看到，拼接细节无法核实，所以没有模拟。切到真实测试 key 后以实际收到的请求头为准。
- 每个事件只投递一次，超时 7 秒（官方要求 7 秒内响应），不重试（官方会重试 6 次）。只起依赖、gateway 不在时投递失败属于预期，可在 `/_mock/webhooks` 查看。
