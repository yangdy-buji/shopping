# 中国站税与发票（C3-4，cn-#37、#38、#39）

## 价内含税（C3-4a）
- 中国站部署（profile `cn`）`shop.site.tax-inclusive=true`：结算不另加税，税额含在价格里，按税率表拆出写在订单行（`order_item.included_tax_amount`、`tax_rate`）与子单（`trade_order.included_freight_tax`、`freight_tax_rate`）上，供发票与报表用。美国站不受影响。
- 税率表：运行参数 `tax.cn-inclusive.rates`（管理后台“运行参数”页修改，保存时校验格式，最迟 30 秒生效），格式 `税收分类编码=税率`，逗号分隔，税率写小数；运费用键 `SHIPPING`。例：

  ```text
  1090511010000000000=0.13,3040201000000000000=0.06,SHIPPING=0.09
  ```

- 类目（或产品）上的 `tax_code` 填 19 位税收分类编码；产品上的覆盖类目。
- **不设缺省值**：表为空或某税码没配，带这个税码的商品不能上架（上架原因“税收分类编码还没有配置税率”），已在架的商品结算报“该商品暂不能结算”（错误码 `CHANNEL_TAX_RATE_MISSING`，日志 `inclusive tax rate missing` 带税码）；有运费而没配 `SHIPPING` 同样不能结算。

### 待用户（上线前）
1. 请会计确认中国实体是一般纳税人还是小规模纳税人（设计 §7 第 9 项），据此定各类目的税收分类编码与税率（一般纳税人常见 13% / 9% / 6%，小规模按征收率）。
2. 运费税率：运费与货物一起卖属于混合销售时，运费可能按货物税率开票，请会计确认 `SHIPPING` 用哪个税率。
3. 在类目上填税收分类编码，在运行参数 `tax.cn-inclusive.rates` 填税率表；填好后到商品编辑页看上架原因是否消失。

### 排查
- 结算报“该商品暂不能结算”：查应用日志 `inclusive tax rate missing`，按日志里的 taxCode 补税率表；运行参数格式错误时日志有 `invalid tax setting`，沿用上一次的有效值。
- 价内税额按行四舍五入到分，订单合计的价内税额是各行之和（与发票按行开具一致）。

## 电子发票（C3-4b 渠道与诺诺包；C3-4c 开票流程）
- 中国站经接入包 `invoice-nuonuo`（诺诺开放平台“自用型应用”）开数电票；channel-tax 的 `InvoiceChannelApi` 调用，连接 `nuonuo-main`。
- 配置（中国站部署环境与 secrets）：

  | 项 | 环境变量 / secrets |
  | --- | --- |
  | appKey、appSecret | `SHOP_SECRET_<环境>_NUONUO_APP_KEY` / `_APP_SECRET`（或 `NUONUO_APP_KEY_REF` / `NUONUO_APP_SECRET_REF` 指向别的引用） |
  | 销方税号（须在诺诺授权开票） | `NUONUO_SELLER_TAX_NO` |
  | 开票员 | `NUONUO_CLERK` |
  | 网关（缺省生产；沙箱 `https://sandbox.nuonuocs.cn/open/v1/services`，沙箱税号 339902999999789113） | `NUONUO_BASE_URL`、`NUONUO_ENVIRONMENT` |
  | 换 token 地址（缺省 `https://open.nuonuo.com/accessToken`） | `NUONUO_TOKEN_URL` |

- 未配齐时 health 为 DOWN，开票按渠道不可用（稍后重试）。
- **accessToken 30 天最多换 50 次**：令牌缓存在进程内（24 小时有效），web、worker 两个角色和每次重启都会各换一次。dev 不配诺诺连接；staging 少重启。应用日志 `nuonuo access token fetched` 一条即一次换取，可据此核对次数；超限时诺诺返回 0703xx，开票转为重试。
- 诺诺包不声明红冲与开票结果推送（官方字段未确认）：开票结果靠查询（任务 `invoice.issue` 每分钟）；需要红冲时转待人工，见下面“开票处理”。
- 排查：开票被拒看应用日志 `invoice … rejected by the provider` 的原因码（BUYER_INVALID 抬头、LINE_INVALID 商品编码或税率、QUOTA_EXCEEDED 额度、SELLER_INVALID 销方授权）；`nuonuo … 070301` 等为签名或 token 问题，核对 appKey / appSecret。

### 开票处理（C3-4c，cn-#39）
- 流程：买家按子单申请（`PUT /api/buyer/v1/invoices/{子单号}`），子单完成后自动开具；退款或改抬头后先红冲再按剩余金额重开。后台页面随 C4-2，之前用接口（权限 trade:order:read / trade:order:operate）：
  - 待处理清单：`GET /api/admin/v1/invoices?status=FAILED`、`?status=RED_MANUAL`；单个子单 `GET /api/admin/v1/invoices/{子单号}`（含全部开票记录、失败原因码）。
  - **FAILED**：看 `failReason` / 记录的 `reasonCode`——`FREIGHT_TAX_CODE_MISSING` 先在后台运行参数配 `invoice.freight-tax-code`（19 位）；`TAX_RATE_MISSING` / `TAX_CODE_MISSING` 是下单时商品没有税码或税率（C3-4a 之前的单），按实际开票后联系研发；`BUYER_INVALID` 抬头被拒，请买家改抬头（改后自动重提）；`TIMEOUT` 诺诺两天仍在开具中，先在诺诺后台核对。处理后 `POST /api/admin/v1/invoices/{子单号}/retry`（TIMEOUT 继续查同一请求号，不会重开）。
  - **RED_MANUAL**（诺诺不支持自动红冲）：按记录里的 `originalRecordNo` 找到原蓝票（诺诺后台订单号 = 记录号），在诺诺后台红冲（数电红字确认单）后，`POST /api/admin/v1/invoices/records/{红票记录号}/manual-red`，body `{"redInvoiceNo":"红票号码"}`；回填后按剩余金额自动重开（全额退款则不再开）。
- 开具中或待人工红冲时买家不能改抬头；开具后只能改一次。
- 日志：`invoice cannot be issued`（配置缺失）、`invoice red needs manual reversal`、`invoice submit failed` / `invoice failed at provider`（带记录号与原因码，不带抬头）。

### 待用户（电子发票）
1. 注册诺诺开放平台，建自用型应用拿 appKey / appSecret，把销方税号授权给诺诺，定开票员。
2. 用沙箱应用联调一次开票与查询（我来跑，需要沙箱 appKey / appSecret）；拿到数电红字确认单与推送的官方字段后补红冲与推送。
3. 请会计给出运费的税收分类编码（发票的运费行要 19 位编码），在后台运行参数 `invoice.freight-tax-code` 配置；没配时含运费的子单开票记 FAILED。
