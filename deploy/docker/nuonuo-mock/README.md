# nuonuo-mock — 诺诺开放平台（电子发票）本地模拟服务

中国站 C5-1d（变更 cn-#50）。诺诺自用型应用（appKey / appSecret、销方税号授权）就绪前，中国站 staging 的开票接入包 `invoice-nuonuo`（`plugins/shop-plugin-invoice-nuonuo`，连接 `nuonuo-main`）对接它，买家申请开票 → 确认收货 → 定时任务开蓝票 → 查询结果才走得通。Node 22 标准库，无依赖，状态在内存（重启清空）。

## 接口（报文与官方同形）
| 接口 | 说明 |
| --- | --- |
| `POST /accessToken` | 表单 `client_id`、`client_secret`、`grant_type=client_credentials`，返回 `access_token`（24 小时）；计换取次数（真实诺诺 30 天限 50 次），`GET /_mock/tokens` 查看 |
| `POST /open/v1/services?senid=&nonce=&timestamp=&appkey=`，`method: nuonuo.OpeMplatform.requestBillingNew` | 开蓝票：校验销方税号、购方名称、明细（金额、税额、税率、19 位税收分类编码）与合计，受理即回 `E0000` 与流水号 `invoiceSerialNum`，`NUONUO_MOCK_ISSUE_DELAY_MS`（缺省 3000）后变为开具成功；订单号重复回 `E9106` |
| 同上，`method: nuonuo.OpeMplatform.queryInvoiceResult` | 按订单号或流水号查询：`status` 20 开具中、2 已开具、22 失败；已开具带 20 位 `allElectronicInvoiceNumber`、`invoiceTime`（毫秒）、`orderAmount`、`taxAmount`、`pdfUrl` / `ofdUrl`；查无返回空列表 |

## 签名与鉴权
- 设了 `NUONUO_MOCK_APP_SECRET` 时核对请求头 `X-Nuonuo-Sign = Base64(HmacSHA1(appSecret, "a=services&l=v1&p=open&k=<appKey>&i=<senid>&n=<nonce>&t=<timestamp>&f=<body>"))`；设了 `NUONUO_MOCK_APP_KEY` 时核对 `appkey` 与 `client_id`；设了 `NUONUO_MOCK_SELLER_TAX_NO` 时核对请求头 `userTax` 与报文 `salerTaxNum`。
- 签名不对 `070301`、令牌不对或过期 `070314` 等错误码是模拟服务的取值，接入包按 `0703` 前缀归为鉴权失败（清令牌重换）。
- 日志只打印接口名、结果码与订单号，不打印购方名称、税号、手机号与邮箱。

## 控制接口（不是诺诺接口）
| 接口 | 说明 |
| --- | --- |
| `GET /_mock/health` | 健康检查 |
| `GET /_mock/invoices` | 已受理的开票申请与结果（不含购方信息） |
| `POST /_mock/invoices/{orderNo}/result?status=2\|22&reason=` | 立即定结果：开具成功或失败 |
| `GET /_mock/invoices/{serial}.pdf` | 版式文件占位（单页 PDF，写明是模拟发票） |
| `POST /_mock/fault` | 故障注入：`{"method":"nuonuo.OpeMplatform.requestBillingNew","code":"E9999","describe":"系统繁忙","count":1}`；不带 `code` 清除 |
| `POST /_mock/reset` | 清空 |
| `GET /_mock/tokens` | accessToken 换取次数 |

## 运行与测试
- compose 服务 `nuonuo-mock`（profile `cn-mocks`，只在中国站部署启动；容器内 `http://nuonuo-mock:12124`，中国站 staging 主机端口 22124）。后端经 `deploy/env/cn-staging.site.env` 的 `NUONUO_BASE_URL`、`NUONUO_TOKEN_URL`、`NUONUO_SELLER_TAX_NO`（诺诺沙箱税号 339902999999789113）、`NUONUO_CLERK` 指向它。
- 部署脚本首次部署生成 `SHOP_SECRET_STAGING_NUONUO_APP_KEY` / `_APP_SECRET`（模拟值，不是诺诺凭证），每次部署导出给模拟服务。
- 单测：`node --test deploy/docker/nuonuo-mock/test.mjs`。
- 换成真实诺诺（沙箱或生产）：`cn-staging.site.env` 的 `NUONUO_*` 换成诺诺地址、销方税号与开票员，secrets 的 `SHOP_SECRET_STAGING_NUONUO_*` 换成真实 appKey / appSecret；注意 accessToken 30 天 50 次的限制（web、worker 与每次重启各换一次）。
