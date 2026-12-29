# wechatpay-mock：微信支付 APIv3 本地模拟服务

中国站 C5-1c1（变更 cn-#50）。真实商户号就绪前，中国站 staging 的支付接入包 `payment-wechatpay`（`plugins/shop-plugin-payment-wechatpay`，连接 `wechatpay-main`）对接这个服务，扫码 / 小程序下单、付款回调、退款、对账和小程序发货信息录入都能走通。它只用 Node 22 标准库，没有依赖；状态存在内存里，重启就清空。

## 接口（与官方报文同形，只做接入包用到的部分）
| 接口 | 说明 |
| --- | --- |
| `POST /v3/pay/transactions/native` | Native 下单，返回 `code_url`。同一商户单号、同金额重复下单返回原结果；金额不同返回 `INVALID_REQUEST`；已支付返回 `ORDERPAID`；已关单返回 `ORDER_CLOSED` |
| `POST /v3/pay/transactions/jsapi` | JSAPI 下单，必须带 `payer.openid`，返回 `prepay_id` |
| `POST /v3/pay/transactions/h5` | H5 下单（手机浏览器），必须带 `scene_info.payer_client_ip` 与 `scene_info.h5_info.type`，返回 `h5_url`（指向本服务的 `/_mock/h5`，主机名取请求的 Host） |
| `GET /v3/pay/transactions/out-trade-no/{no}?mchid=` | 查单，返回 `trade_state`、`amount`、`transaction_id`、`success_time`、`payer`；单号不存在返回 404 `ORDER_NOT_EXIST` |
| `POST /v3/pay/transactions/out-trade-no/{no}/close` | 关单返回 204；已支付返回 400 `ORDERPAID` |
| `POST /v3/refund/domestic/refunds` | 申请退款，先返回 `PROCESSING`，过 `WECHATPAY_MOCK_REFUND_DELAY_MS`（compose 缺省 3000）毫秒后转 `SUCCESS` 并发 `REFUND.SUCCESS` 回调。同一退款单号返回原结果；超过可退金额返回 `INVALID_REQUEST` |
| `GET /v3/refund/domestic/refunds/{no}` | 查退款 |
| `GET /v3/bill/tradebill?bill_date=&bill_type=ALL` | 交易账单（北京时间的自然日）：返回 `download_url` 与 SHA1 `hash_value`；当天没有交易返回 `NO_STATEMENT_EXIST`。下载地址是 `/v3/billdownload/file?token=`，CSV 与官方同列：字段带反引号，最后是汇总行；手续费按 0.6% 计 |
| `POST /cgi-bin/stable_token`、`POST /wxa/sec/order/upload_shipping_info`、`…/upload_combined_shipping_info` | 小程序接口调用凭证与发货信息录入；token 不对返回 `40001` |
| `GET /sns/jscode2session`、`GET /sns/oauth2/access_token` | 小程序 / App 登录换 openid（cn-#59）。校验 appid 与 secret（`40013` / `40125`）；code 形如 `mock-<名字>` 时 openid 由名字决定（同名是同一个微信用户），其他 code（开发者工具 `wx.login` 的随机值）一律对应同一个 openid；不发 unionid |
| `POST /wxa/business/getuserphonenumber` | 手机号快速验证组件的 code 换手机号（cn-#59）。code 本身是 11 位大陆号码时就用它，否则按 code 派生一个 139 号段号码；token 不对返回 `40001` |

平台收付通（多商家，iteration-5 #1070，`ecommerce.mjs`）：合单下单 / 查单 / 关单、补差、分账与完结、分账回退、按子单退款、图片上传和二级商户进件，接口清单见文件头。每个子单按真实规则记账：付款后扣 0.6% 手续费并冻结，分账上限 30%，分账后的退款从二级商户可用余额出，余额不够返回 `NOT_ENOUGH`。

## 签名与加密
- 设了 `WECHATPAY_MOCK_MERCHANT_PUBLIC_KEY` 时，按官方算法验请求的 `Authorization: WECHATPAY2-SHA256-RSA2048 …`，签名串为 `METHOD\nURL\nTIMESTAMP\nNONCE\nBODY\n`。签名不对、时间戳超过 5 分钟、商户号与 `WECHATPAY_MOCK_MCHID` 不符时返回 401 `SIGN_ERROR`。
- 应答与回调用 `WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY` 签名，带 `Wechatpay-Timestamp/Nonce/Serial/Signature` 头；`Serial` 取 `WECHATPAY_MOCK_PUBLIC_KEY_ID`，应与后端的 `WECHATPAY_PUBLIC_KEY_ID` 一致。账单文件不签名，由接入包按 SHA1 校验。
- 回调的 `resource` 用 `WECHATPAY_MOCK_API_V3_KEY`（32 字节）做 AEAD_AES_256_GCM 加密，发到下单或退款请求里的 `notify_url`。官方要求 https，模拟服务也接受 http，便于在容器里直连网关。
- 密钥可以是 PEM，也可以是单行 Base64 DER（私钥用 PKCS#8，公钥用 SubjectPublicKeyInfo）。部署脚本生成的是后一种；没给平台私钥时，服务启动时会临时生成一对，只适合单测。
- 日志只打印方法、路径、状态码和单号，不打印 openid、收件人和密钥。

## 控制接口（不属于微信接口）
| 接口 | 说明 |
| --- | --- |
| `GET /_mock/health` | 健康检查 |
| `GET /_mock/pay` | 待付款订单的模拟付款页（测试人员在浏览器里点） |
| `GET /_mock/h5?no=&redirect_url=` | H5 下单返回的付款页：点“模拟付款”或“取消”后回到 `redirect_url` |
| `POST /_mock/transactions/{no}/pay?openid=&notify=false` | 模拟买家付款，缺省会发 `TRANSACTION.SUCCESS` 回调；`notify=false` 模拟回调丢失，这时由平台主动查单补偿 |
| `POST /_mock/refunds/{no}/result?status=SUCCESS\|ABNORMAL\|CLOSED` | 立即给退款定结果并发回调 |
| `GET /_mock/orders`、`GET /_mock/notifications`、`GET /_mock/shipping` | 订单与退款、最近的回调结果、发货信息录入记录（不含联系方式） |
| `POST /_mock/fault` | 故障注入，例如 `{"op":"create","status":500,"code":"SYSTEM_ERROR","count":1}`。`op` 可取 `create`、`query`、`close`、`refund`、`bill`、`upload`，`upload` 的 `code` 是 errcode；`count` 缺省表示一直生效；不带 `code` 时清除该 op 的故障 |
| `GET /_mock/ecommerce` | 合单各子单的冻结 / 已分 / 已退金额、二级商户余额、进件状态 |
| `POST /_mock/applyments/{申请号}/state?state=&reason=` | 改进件状态：`NEED_SIGN`、`ACCOUNT_NEED_VERIFY`、`REJECTED`、`FINISH` 等 |
| `POST /_mock/sellers/{二级商户号}/balance?fen=` | 改二级商户可用余额，模拟商家已提现 |
| `POST /_mock/reset` | 清空全部状态 |
| `GET /_mock/platform-public-key` | 平台公钥（PEM） |

## 运行与测试
- compose 服务是 `wechatpay-mock`（profile `cn-mocks`，只在中国站部署时启动）。容器内地址是 `http://wechatpay-mock:12120`，中国站 staging 的主机端口是 22120。后端通过 `deploy/env/cn-staging.site.env` 的 `WECHATPAY_BASE_URL`、`WECHATPAY_MP_BASE_URL` 等变量指向它。
- 部署脚本在首次部署时生成以下 secrets 条目：
  - 商户私钥 `SHOP_SECRET_STAGING_WECHATPAY_MERCHANT_PRIVATE_KEY`，其公钥在每次部署时导出给模拟服务；
  - 平台私钥 `WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY`，只给模拟服务；
  - 平台公钥 `SHOP_SECRET_STAGING_WECHATPAY_PUBLIC_KEY`；
  - APIv3 密钥 `SHOP_SECRET_STAGING_WECHATPAY_API_V3_KEY`；
  - 小程序 AppSecret `SHOP_SECRET_STAGING_WECHATPAY_MP_APP_SECRET`。
  
  这些都是模拟值，不是微信支付凭证。
- 手机浏览器付款（H5）：中国站 staging 缺省不开（`WECHATPAY_H5_ENABLED` 未设）——staging 有公网入口，而付款页在容器内，外面的手机打不开。要在内网试，临时设 `WECHATPAY_H5_ENABLED=true`，再把跳转地址里的 `wechatpay-mock:12120` 换成 staging 主机的 22120 端口。
- 单测：`node --test deploy/docker/wechatpay-mock/test.mjs`（密钥在运行时生成，不入库）。
- 换成真实商户：把 `cn-staging.site.env` 里的 `WECHATPAY_*` 换成真实值，删掉这几个 `WECHATPAY_*_REF` 覆盖项，再把 secrets 里的 `SHOP_SECRET_STAGING_WECHATPAY_*` 换成真实密钥（商户 API 证书私钥、微信支付公钥、APIv3 密钥）。真实商户的 `notify_url` 必须是公网 https 地址。
