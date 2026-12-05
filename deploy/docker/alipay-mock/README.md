# alipay-mock — 支付宝开放平台本地模拟服务

中国站 C5-1c2（变更 cn-#50）。支付宝应用（AppID、密钥、签约）就绪前，中国站 staging 的支付接入包 `payment-alipay`（`plugins/shop-plugin-payment-alipay`，连接 `alipay-main`）对接它，电脑网站 / 手机网站支付、异步通知、退款与对账才走得通。Node 22 标准库，无依赖，状态在内存（重启清空）。

## 接口（经典网关，报文与官方同形：一律 HTTP 200，看 `code` / `sub_code`）
| 接口 | 说明 |
| --- | --- |
| `GET /gateway.do?method=alipay.trade.page.pay\|alipay.trade.wap.pay&…` | 买家浏览器打开的支付页：验签，按 `biz_content` 建交易（`WAIT_BUYER_PAY`），显示「确认付款」；`product_code` 须分别为 `FAST_INSTANT_TRADE_PAY` / `QUICK_WAP_WAY`；过了 `time_expire`、同一商户订单号金额不同、交易已关闭都显示失败页。付款后发异步通知、302 回 `return_url`（带签名参数） |
| `alipay.trade.query` | 买家没打开过支付页时 `40004 ACQ.TRADE_NOT_EXIST`（与真实支付宝一致：打开支付页才建单） |
| `alipay.trade.close` | 未付款的关闭；已付款 `ACQ.TRADE_STATUS_ERROR` |
| `alipay.trade.refund` | 同步退款：`fund_change=Y`；同一 `out_request_no` 再请求 `fund_change=N`；超过可退 `ACQ.REFUND_AMT_NOT_EQUAL_TOTAL`；退完交易 `TRADE_CLOSED`。之后另发一条带 `out_biz_no`、`refund_fee`、`gmt_refund` 的交易状态同步通知 |
| `alipay.trade.fastpay.refund.query` | 有这笔退款返回 `refund_amount`、`refund_status=REFUND_SUCCESS`；没有返回 10000 不带退款字段 |
| `alipay.data.dataservice.bill.downloadurl.query` | 交易账单（北京时间自然日）：`bill_download_url` 指向 `/_bill/<token>.zip`（地址前缀 `ALIPAY_MOCK_PUBLIC_URL`，compose 缺省容器内 `http://alipay-mock:12123`）；当日无交易 `isp.bill_not_exist`。zip 里是 GBK 编码、文件名也是 GBK 的「业务明细」与「业务明细(汇总)」CSV，列与官方对账单一致，服务费按 0.6% 计 |

## 签名
- 设了 `ALIPAY_MOCK_APP_PUBLIC_KEY` 时按官方算法验请求签名（除 `sign` 外参数按键名排序 `k=v&…`，SHA256withRSA），不对回 `40002 isv.invalid-signature`；设了 `ALIPAY_MOCK_APP_ID` 时核对 `app_id`。
- 应答对应答节点的 JSON 原文用 `ALIPAY_MOCK_PRIVATE_KEY`（支付宝私钥，与后端配置的支付宝公钥是一对）签名；异步通知是表单，排除 `sign`、`sign_type` 后同样签名，`seller_id` 取 `ALIPAY_MOCK_SELLER_ID`。
- 密钥可以是 PEM，也可以是单行 Base64 DER（私钥 PKCS#8、公钥 SPKI）。部署脚本生成后者；没给支付宝私钥时启动临时生成一对（只适合单测）。
- 日志只打印接口名、结果码与单号，不打印买家账号与密钥。

## 控制接口（不是支付宝接口）
| 接口 | 说明 |
| --- | --- |
| `GET /_mock/health` | 健康检查 |
| `GET /_mock/pay` | 已打开支付页、待付款交易的付款页 |
| `POST /_mock/trades/{out_trade_no}/pay?notify=false&redirect=1` | 模拟买家付款（交易须已由支付页建立）；`notify=false` 模拟通知丢失（平台靠查单补偿）；`redirect=1` 付款后 302 回 `return_url` |
| `GET /_mock/trades`、`GET /_mock/notifications` | 交易与退款、最近的通知结果 |
| `GET /_mock/bill-csv?date=` | 账单明细的 UTF-8 文本（排查用） |
| `POST /_mock/fault` | 故障注入：`{"method":"alipay.trade.query","code":"20000","subCode":"isp.unknow-error","count":1}`；不带 `code` 清除 |
| `POST /_mock/reset` | 清空 |
| `GET /_mock/alipay-public-key` | 支付宝公钥（PEM） |

## 运行与测试
- compose 服务 `alipay-mock`（profile `cn-mocks`，只在中国站部署启动；容器内 `http://alipay-mock:12123`，中国站 staging 主机端口 22123）。后端经 `deploy/env/cn-staging.site.env` 的 `ALIPAY_GATEWAY_URL` 等指向它。
- 支付页地址是平台本地签好的 `ALIPAY_GATEWAY_URL?…`，在 staging 里是容器内名字：浏览器里把地址中的 `alipay-mock:12123` 换成 `m6.lykoi-qilin.ts.net:22123` 打开（参数与签名不变）；付款后回到 `ALIPAY_RETURN_URL`（买家站结果页）。
- 部署脚本首次部署生成：应用私钥 `SHOP_SECRET_STAGING_ALIPAY_APP_PRIVATE_KEY`（公钥每次部署导出给模拟服务）、支付宝私钥 `ALIPAY_MOCK_PRIVATE_KEY`（只给模拟服务）与公钥 `SHOP_SECRET_STAGING_ALIPAY_PUBLIC_KEY`。都是模拟值，不是支付宝凭证。
- 单测：`node --test deploy/docker/alipay-mock/test.mjs`（密钥运行时生成）。
- 换成真实支付宝（沙箱或生产）：`cn-staging.site.env` 的 `ALIPAY_*` 换成真实 AppID、网关（沙箱 `https://openapi-sandbox.dl.alipaydev.com/gateway.do`）、卖家 ID 与公网 https 通知地址，secrets 的 `SHOP_SECRET_STAGING_ALIPAY_*` 换成真实应用私钥与支付宝公钥。
