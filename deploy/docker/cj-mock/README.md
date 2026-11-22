# cj-mock — CJdropshipping API 2.0 本地模拟服务

平台 SPI 计划 S5：CJ 沙箱账号到位前，接入包 `plugins/shop-plugin-supply-cj` 在 dev / staging 与集成测试里对接它。Node 22 标准库，单文件，状态在内存（重启清空）。

- 端口 12116（compose：dev 宿主 `127.0.0.1:12116`，staging `22116`）；容器内后端经 `http://cj-mock:12116/api2.0/v1` 访问。
- 健康检查 `GET /_mock/health`。
- 测试：`node --test deploy/docker/cj-mock/test.mjs`（门禁 mocks 一道）。

## 环境变量
| 变量 | 缺省 | 说明 |
|---|---|---|
| `CJ_MOCK_API_KEY` | `mock_cj_api_key` | 换 token 时接受的 API Key（占位值，不是密钥） |
| `CJ_MOCK_OPEN_ID` | `mock_cj_open_id` | webhook 签名密钥（CJ 用账号 openId） |
| `CJ_MOCK_WEBHOOK_URL` | 空 | 缺省回调地址；`webhook/set` 登记的按主题覆盖。compose 缺省 `http://gateway:8000/webhooks/supply/cj/cj-main` |
| `CJ_MOCK_BALANCE` | `1000` | 初始余额（USD） |

## CJ 接口（`/api2.0/v1/…`，请求头 `CJ-Access-Token`）
鉴权 `authentication/getAccessToken`（24 小时内重复换取返回同一 token，有效期 180 天）；`setting/get`；目录 `product/getCategory`、`product/listV2`、`product/query`、`product/variant/query`、`product/stock/queryByVid`；运费 `logistic/freightCalculate`（USPS+ 2-5 天、CJPacket US 3-7 天、CJPacket Slow 12-20 天）；下单 `shopping/order/createOrderV3` → `addCart` → `addCartConfirm` → `saveGenerateParentOrder`，`storeAbnormal/detail|resolve`，`getOrderDetail`、`getOrderDetailBatch`（≤ 100）、`order/list?orderNumber=`、`deleteOrder`（只有 CREATED / IN_CART 可删，否则 1603002）；付款 `shopping/pay/payBalanceV2`（余额不足 1604000）、`getBalance`；轨迹 `logistic/trackInfo`、`getOrderTrackHistory`；`webhook/set`；纠纷 `disputes/disputeConfirmInfo|create|getDisputeDetail|getDisputeList|cancel|reply|uploadFile`。

响应信封 `{code, result, message, data, requestId}`；重复的 orderNumber 返回 `1603003` 并在 `data` 回显已有订单（id 与状态）。演示货源：`CJP-LAMP-001`（变体 `CJV-LAMP-W` / `CJV-LAMP-B`）、`CJP-MUG-002`（`CJV-MUG-BLUE`）、`CJP-SOCK-003`（`CJV-SOCK-M`），各 100 件。

## 控制端点（`/_mock/*`）
| 端点 | 作用 |
|---|---|
| `POST /_mock/orders/{orderNumber}/advance`（可带 `?orderId=` 指定拆出的子单，body `{"to":"SHIPPED"}` 跳到指定状态） | UNPAID → UNSHIPPED·PENDING → UNSHIPPED·PROCESSING → SHIPPED → DELIVERED（同沙箱 updateStatus；从 UNPAID 推进不扣余额，同 simulatePay），推 ORDER，发货时另推 LOGISTIC |
| `POST /_mock/orders/{orderNumber}/split` | 拆成两个新订单（多行按行分，单行按数量分），推 ORDERSPLIT；原单保留原状态 |
| `POST /_mock/orders/{orderNumber}/tracking`（body 可带 `trackNumber`） | 替换运单号，推带 `oldTrackingNumber` 的 LOGISTIC；`getOrderTrackHistory` 返回新号 |
| `POST /_mock/orders/{orderNumber}/change-id` | 订单 id 变化（旧 id 仍可查到，指向新单），推带 `originalOrderId` 的 ORDER |
| `POST /_mock/stock/{vid}` body `{"quantity":0}` | 设库存（0 时加购返回缺货拦截 OUT_OF_STOCK），推 STOCK |
| `POST /_mock/faults` body `{"kind","path","count","delayMs"}` | 之后 `count` 次路径含 `path` 的请求出故障：`429`、`1600200`、`1600201`、`1600014`、`500`、`drop`（不处理直接断开）、`timeout`（先处理再迟迟不应答）；`DELETE` 清空 |
| `POST /_mock/variants/{vid}/delist` | 变体下架：推 VARIANT（messageType DELETE，带 pid、vid），核心记为货源下架（平台 SPI S10） |
| `POST /_mock/variants/{vid}/price` body `{"price":3.72}` | 改变体售价并推 VARIANT（UPDATE，带 variantSellPrice），核心记为成本变化；涨幅超 supply.cost.pause-threshold 时暂停货源（S10） |
| `POST /_mock/freight` body `{"surcharge":1.2}` | 之后新建订单的运费比 `freightCalculate` 试算多收 `surcharge`（模拟试算后运费上涨，核心运费容差用；平台 SPI S3c）；`DELETE` 复位为 0 |
| `GET/POST /_mock/wallet` | 余额与流水（S9 用）；POST `{"balance":…}` 改余额 |
| `POST /_mock/wallet/txns` body `{"id","type","amount","orderId","disputeId","at","applyBalance"}` | 追加一条余额流水，同 id 替换（S9 对账测试造差异；type：RECHARGE、PAY、REFUND、DISPUTE_REFUND、ADJUST；amount 带符号） |
| `POST /_mock/disputes/{disputeId 或 businessDisputeId}/resolve` body `{"status","refundAmount"}` | CJ 侧处理纠纷（APPROVED / REJECTED / COMPLETED）；带退款时退回余额并记 DISPUTE_REFUND 流水（S9） |
| `GET wallet/billingHistory?startTime&endTime&pageNum&pageSize`（CJ 接口） | 余额流水分页（字段 `id`、`type`、`amount`、`balance`、`createTime`、`orderId`、`disputeId` 为本服务约定，待沙箱核对，S9） |
| `GET /_mock/webhooks` | 推送记录（含报文原文与 `sign`，测试可原样重放）与 `webhook/set` 登记的回调 |
| `GET /_mock/requests` | 收到的请求摘要（方法、接口、状态、createOrderV3 的 orderNumber；不含收件人） |

## 与真实 CJ 的差异（沙箱复演时核对）
重复单号的回显形态、`order/list` 的 orderNumber 过滤、ORDER 报文的 `originalOrderId`、LOGISTIC 报文的 `oldTrackingNumber`、DISPUTE 状态写法都是本服务的约定（CJ 文档未写明）；见 `docs/design-changes/platform-spi.md` #362–#369 与 `docs/handoff.md`。
