# 中国站微信支付（C3-1b、C3-1c、C3-3d，cn-#30、#31、#36、#68、#87）

接入包 `payment-wechatpay` 随镜像发布，只有 profile `cn` 登记（`shop.channel.payment.providers` 含 wechatpay，`vsshop.2c` 绑定连接 `wechatpay-main`）。C3-1c 起收银台可选微信支付：网页扫码（Native），小程序 JSAPI（openid 由服务端按登录用户查，小程序端 wx.requestPayment 调起在小程序仓库）；手机微信内置浏览器走公众号 JSAPI（cn-#68，见下文）；普通手机浏览器走 H5 支付，商户号开通后打开开关才列（cn-#87，见下文）。

## 需要的商户资料（用户待办）
- 微信支付**直连**商户号（mchid），与小程序 / 公众号 AppID 完成绑定（商户平台「产品中心 → AppID 账号管理」）。
- 商户 API 证书：证书序列号（`WECHATPAY_MERCHANT_SERIAL_NO`）与私钥 `apiclient_key.pem`（PKCS#8）。
- APIv3 密钥（32 字节，商户平台「API 安全」设置）。
- 微信支付公钥与公钥 ID（PUB_KEY_ID_…，商户平台「API 安全 → 微信支付公钥」）。新商户只有公钥模式；本包不支持平台证书模式。

## 部署配置
| 项 | 环境变量 / secrets |
|---|---|
| 商户号 | `WECHATPAY_MCHID` |
| AppID（缺省小程序 AppID `WECHAT_MP_APP_ID`；须与小程序登录用的 AppID 一致，否则 JSAPI 的 openid 对不上） | `WECHATPAY_APP_ID` |
| 公众号 AppID（手机微信内置浏览器的公众号 JSAPI；缺省公众号网页授权登录的 `WECHAT_H5_APP_ID`，须一致） | `WECHATPAY_OA_APP_ID` |
| 证书序列号 | `WECHATPAY_MERCHANT_SERIAL_NO` |
| 公钥 ID | `WECHATPAY_PUBLIC_KEY_ID` |
| 回调地址（缺省 `https://hooks.vsshop.cn/webhooks/payment/wechatpay/wechatpay-main`，https、无查询串、≤ 255） | `WECHATPAY_NOTIFY_URL` |
| H5 支付开关（手机浏览器微信支付，缺省 `false`） | `WECHATPAY_H5_ENABLED` |
| H5 付款后回到的页面（缺省 `https://www.vsshop.cn/checkout/result?parent={parent}`） | `WECHATPAY_RETURN_URL` |
| 商户私钥 PEM | secrets `SHOP_SECRET_<环境>_WECHATPAY_MERCHANT_PRIVATE_KEY`（或 `WECHATPAY_MERCHANT_PRIVATE_KEY_REF` 指向别处） |
| APIv3 密钥 | secrets `SHOP_SECRET_<环境>_WECHATPAY_API_V3_KEY` |
| 微信支付公钥 PEM | secrets `SHOP_SECRET_<环境>_WECHATPAY_PUBLIC_KEY` |
| 小程序 AppSecret（发货信息录入换 stable_token；缺省取小程序登录的 `WECHAT_MP_APP_SECRET`） | `WECHATPAY_MP_APP_SECRET_REF`（如 `secret:<环境>/wechat/mp-app-secret`） |
| 快递编码映射（平台编码 = 微信 delivery_id，逗号分隔）：承运商字典里的中国九家已内置，只有新增快递公司才填 | `WECHATPAY_EXPRESS_CODES` |

密钥只放 secrets 文件，不进仓库与对话。未配齐时 health 为 DOWN，收银台按渠道不可用处理；美国站不受影响（包非关键）。

## 手机微信内置浏览器：公众号 JSAPI（cn-#68）
- 发起端 `wechat-h5`（买家站带 `X-Client-Type: h5` 且 User-Agent 含 MicroMessenger）。微信扫码不支持长按与相册识别，所以这里只走 JSAPI：服务端用公众号 AppID 下单，买家站用 `WeixinJSBridge.invoke('getBrandWCPayRequest', …)` 调起，付完到结果页查单。
- 付款人 openid：用公众号网页授权登录过的取账号上的；用手机号等方式登录的，收银台微信支付选项带 `clientConfig.payerAuthUrl`（`/api/buyer/v1/auth/wechat/payer`），买家点付款时先整页跳去静默授权（`snsapi_base`，不弹授权页），openid 只记在会话里作付款人、不绑账号，回来再点一次付款。
- 没配公众号（`WECHAT_H5_APP_ID` / `WECHAT_H5_APP_SECRET`）时，手机微信内置浏览器不列微信支付。
- **上线前（用户待办）**：① 公众号（服务号，已认证）在商户平台「产品中心 → AppID 账号管理」与商户号绑定；② 商户平台「产品中心 → 开发配置 → JSAPI 支付授权目录」加 `https://www.vsshop.cn/`（只填域名时覆盖全站，含结算页 `/checkout/` 与重新支付页 `/pay/`；买家站正式地址带 www）；③ 公众号后台「设置与开发 → 公众号设置 → 功能设置 → 网页授权域名」填买家站域名（登录与付款人授权共用）。
- 公众号内付款不上传小程序发货信息（那是小程序交易才有的要求）；支付尝试记发起端 `client_type`，小程序与公众号的调起参数互不复用。

## 手机浏览器（微信以外）：H5 支付（cn-#87）
- 发起端 `h5`。提交后整页跳到微信付款页（`h5_url`，5 分钟有效），由它拉起微信 App；付完或取消回到结果页，结果页主动查单。每次点付款都关掉旧单另下新单。
- **打开步骤**：① 用户在商户平台申请 H5 支付并等审核通过，「H5 支付域名」填 `www.vsshop.cn`（待办见 `docs/handoff.md`）；② 部署环境设 `WECHATPAY_H5_ENABLED=true` 重新部署。没开时手机浏览器只列支付宝，直接调接口也会被拒（`PAY_CAPABILITY_UNSUPPORTED`）。审核通过前不要打开：下单会被微信拒绝。
- **常见报错**：微信页面提示“网络环境未能通过安全验证”是下单带的付款人 IP 与打开付款页的 IP 不同，先查网关与负载均衡有没有把真实客户端 IP 传到后端（可信代理设置）；提示“商家参数格式有误”或“商家存在未配置的参数”，多为 H5 支付域名与买家站域名不一致，或来源头（Referer）被去掉——买家站的 Referrer-Policy 不能设成 `no-referrer`。

## 回调
- 路径 `/webhooks/payment/wechatpay/wechatpay-main`，按微信支付公钥验签（核对 Wechatpay-Serial = 公钥 ID）、时间差 ≤ 300 秒，APIv3 密钥解密后核对商户号；验签失败返回 4xx，微信会重试（最多 15 次）。
- 收件箱按 (provider, 事件 id) 去重，重放只记一次。
- 主机用 `hooks.vsshop.cn`：生产网关只有它放行 `/webhooks/`，`www` 与裸域的 `/webhooks/` 返回 404（`deploy/docker/nginx/templates/domains.conf.template`）。上线前要给 `hooks` 加域名解析与证书。
- 回调地址须经 Cloudflare / 境内负载均衡直通到 web 角色，不能有登录或人机验证拦截。

## 漏回调兜底
- 兜底查询任务（每分钟跑，查上次查询已超过 10 分钟的尝试）覆盖已下发二维码 / 调起参数仍为 CREATED 的微信尝试：查到已支付即推进，未支付只刷新 updated_at；支付单到期关单前也会先查单。
- 结果页 `GET /api/buyer/v1/orders/parents/{父单号}/payment-result?sync=true` 主动查单（同一尝试每 3 秒最多一次）。回调长时间不到时先看回调地址是否直通、回调是否被验签拒收（webhook 4xx 日志）。

## 小程序发货信息上传（C3-3d，cn-#36）
- 微信要求小程序内微信支付的实物订单发货后上传快递公司与运单号，否则资金结算受影响。父单全部实物子单发货后自动登记，提交后上传；只管小程序内付款（JSAPI），网页扫码不上传。
- **“上传发货信息提醒”（2026-12-31 核对）**：小程序付款后，到发货上传或全额退款之前，微信都算待发货并可能提醒小程序管理员。先用 `POST /wxa/sec/order/get_order_list`（`order_state=1`，只读）查有没有待发货的单；测试单付完马上取消。不要上传假的或已作废的运单号，规范按虚假发货处理。中国站发货期限已改为付款后 48 小时（cn-#166）。
- **开通情况**：~~在小程序后台开通「发货信息管理服务」~~（2026-12-25 用 `is_trade_managed` 核对：已开通，交易结算管理确认也已完成）。
- **快递编码**：承运商字典里的中国九家（顺丰、中通、圆通、京东、韵达、申通、EMS、邮政快递包裹、极兔）2026-12-25 用正式小程序调 `get_delivery_list` 核对过，两边编码相同，已内置（cn-#120）。新增快递公司时先用 `POST https://api.weixin.qq.com/cgi-bin/express/delivery/open_msg/get_delivery_list?access_token=…`（body `{}`）按 `delivery_name` 核对，再填 `WECHATPAY_EXPRESS_CODES`（如 `DBL=DBL`）。
- 失败行：`GET /api/admin/v1/payment/shipping-uploads?status=FAILED`（payment:read）。常见原因：`EXPRESS_CODE_MISSING`（补映射后重试）、`NOT_CONFIGURED`（缺 AppSecret / 商户号）、`PAYER_MISSING`（找不到买家小程序 openid）、`10060031`（付款人不符）、`10060001`（订单不存在，多见于 AppID 与商户号未绑定）。修好后 `POST /api/admin/v1/payment/shipping-uploads/{支付尝试号}/retry`（payment:refund:exception，记审计）。
- 系统繁忙（-1）与令牌失效自动退避重试（1 分钟起，约 45 小时内共 8 次），任务 `payment.shipping-info-upload`。
- 令牌用 stable_token 普通模式，与小程序登录共用 AppID 互不影响；**不要**在任何地方用 force_refresh=true 换令牌，会让另一方缓存的令牌失效。
- 纯虚拟父单（只有服务券 / 数字凭证）在全部发券 / 发放后按虚拟发货（logistics_type 3）自动上传（cn-#67）；实物与虚拟混买的父单在实物发出后按快递上传。自提暂不上传；补发包裹不重传（每笔支付只有一次修改机会），需要时在小程序后台手工处理。
- 父单里有子单在别的子单发货之后才关单（未发货取消、整单拦截）时，关单后按剩余子单自动补传（cn-#120）。

## 微信「小程序购物订单」显示什么（cn-#128）
- 版式由微信决定，改不了；没有上传商品图的入口。我们下单时发 `description`（“标题 规格 ×数量”，超过 120 字写“首个商品 等N种商品”），发货时发 `item_desc`（同一格式，数量写作 `*2`）。
- **实测与官方文档不符（2026-12-27）**：[官方文档](https://developers.weixin.qq.com/miniprogram/dev/platform-capabilities/business-capabilities/order_center/order_center.html)写明该页的商品描述取自 `description`。S261227031111 付款后，微信支付账单的“商品”显示“支付测试（请勿购买） ×1”，说明微信收到了；同一交易单号在「小程序购物订单」里却显示「小程序商品」（未发货即取消、已全额退款；取消前的显示没有截图）。「小程序商品」不是我们发的，应是微信的缺省文案。
- **推断，未证实**：该页可能用的是发货管理里的商品描述，也就是发货时上传的 `item_desc`。依据是发货接口有错误码 10060020“该笔支付单在没有任何商品描述的情况下不允许完成发货，请补充 `item_desc`”，说明那边的商品描述与下单的 `description` 分开存。首笔真实发货后看该页的商品名：变成真名即证实；仍是「小程序商品」就带交易单号向微信反馈。
- 付款后、发货前没有别的官方参数可以补商品名。**不要**为了显示名称提前上传发货信息：订单会变成已发货并通知买家，而每笔支付只有一次修改机会。
- `description` 只在下单时发一次，已下的订单不会变。取不到商品名时退回 `WECHATPAY_DESCRIPTION`（缺省“vsshop 订单”）加父单号，日志有 `goods description failed`。
- 店铺名与头像取小程序后台的名称和头像。

## 小程序支付上线（cn-#120）
后端已具备：微信登录换 openid、JSAPI 下单与调起参数签名、付款通知、漏回调查单、退款、发货信息上传。
- **生产配置**：站点文件写 `WECHAT_MP_APP_ID`（与 `WECHATPAY_APP_ID` 同一个），secrets 文件写 `WECHAT_MP_APP_SECRET`；`deploy-prod.sh --profile cn --check` 会核对。小程序凭证在 Roo 出海（voyageseek）空间，站点 `mp.weixin.qq.com`。
- **真机小额验证（测试站临时切换）**：按 `docs/runbook/cn-alipay.md`「真实商户小额验证」的做法，在临时站点配置里除微信支付各项外，再改 `WECHAT_MP_APP_ID`、`WECHATPAY_APP_ID` 为正式小程序，去掉 `SHOP_WECHAT_APIBASE` 与 `WECHATPAY_MP_BASE_URL`，`WECHATPAY_MP_APP_SECRET_REF=secret:staging/wechatpay-live/mp-app-secret`，secrets 加 `SHOP_SECRET_STAGING_WECHATPAY_LIVE_MP_APP_SECRET`。登录与发货信息上传都跟这一处引用走，缺了部署会报错停下。
- **2026-12-25 只读核对**：AppSecret 能换 stable_token（没有 IP 白名单限制，但只从开发机试过）；用假 openid 下单返回「无效的openid」、没有生成订单，签名与商户号正确。JSAPI 真实下单、调起付款见下一条，发货信息真实上传还没验证。
- **2026-12-26 真机验证通过**（安卓，开发者工具“预览”，小程序未发布、备案审核中）：真实微信登录、绑定手机号、0.10 元付款、到账通知验签（约 1 秒）、取消订单全额退款（约 8 秒）都走通，之后已切回模拟。
- **必须先设订单详情路径**：没设时 `wx.requestPayment` 会被微信弹窗拦下（“由于小程序……支付功能暂时无法使用”），服务端下单仍成功、没有报错。后台页面保存不了时，用微信接口可以设（同一项配置，未发布也能设），值为 `pages/order/order-list/index?outTradeNo=${商品订单号}`；带过来的是支付流水号，用 `GET /api/buyer/v1/orders/by-payment/{txnNo}` 换订单（cn-#124）。改正式小程序的后台配置前先问用户。

## 测试站使用正式微信支付（cn-#134）
2026-12-27 起 www.vsshop.cn（m6 的 cn-staging）的微信支付和微信登录长期用正式商户号与正式小程序，付款真扣钱。

- **配置在 m6，不在仓库**：仓库公开，不写商户号，所以仓库的 `cn-staging.site.env` 里微信仍是模拟值。实际生效的是 m6 `~/.config/yuanyuan/cn-staging.site-live.env`，由 `cn-staging.local.env` 的 `SHOP_SITE_ENV_FILE` 指过去。**这一行不能删**，删了微信会退回模拟（支付宝仍是正式）。
- **每次部署前**：比对要部署的提交与上次部署的提交，`deploy/env/cn-staging.site.env` 有改动就把同样的改动合进 `cn-staging.site-live.env`，否则不生效。
- 密钥是 m6 secrets 的 `SHOP_SECRET_STAGING_WECHATPAY_LIVE_*`（商户私钥、APIv3 密钥、微信支付公钥、小程序 AppSecret），来自 Roo；原来的 `SHOP_SECRET_STAGING_WECHATPAY_*` 是模拟值，留着不用。
- 支付与小程序登录的 AppID 必须相同，要换一起换。`mock-` 开头的 code 不再可用。
- H5 支付审核通过前 `WECHATPAY_H5_ENABLED` 保持关闭，手机浏览器只列支付宝。
- 自动打单保持关闭；测试下单不要付款。切换前用模拟微信付过款的订单（24 笔，都不是真钱）不能再查单和退款，也不要发货。
- 换回模拟（要用户同意）：先处理完正式收的款，再让 `SHOP_SITE_ENV_FILE` 指向只含支付宝正式配置的文件（内容同仓库的 `cn-staging.site.env`），删掉 `_LIVE_` 密钥，重新部署。

## 对账
- 开关 `payment.reconcile.wechatpay` 缺省关；在 staging 验证过账单下载后在后台打开。
- 每天 UTC 03:00 对**前两日**（UTC 日 D 要用北京日 D 与 D + 1 两份账单，D + 1 的账单北京时间 D + 2 的 10 点后才生成）。
- 北京时间次日 10:30 前「账单不存在 / 生成中」本次失败、次日或后台手动重跑；之后仍「账单不存在」视为当日无交易。
- 退款被微信按业务规则拒绝（400 INVALID_REQUEST，含超过可退金额）进人工核对（退款异常待办 `CHANNEL_ALREADY_REFUNDED`），到商户平台查实后在后台标记。

## 真实商户小额验证
只在中国站 staging、每笔不超过 0.10 元、每次先在对话里确认，验完立即退款。临时切换正式密钥的做法见 `docs/runbook/cn-alipay.md` 的同名一节。

2026-12-25 已验证：电脑扫码（Native）0.10 元付款、通知验签与解密、付款后页面自动跳到下单成功页、取消订单、全额退款（约 7 秒完成）。没验证：H5（等审核）、小程序付款、公众号付款、部分退款、对账单下载。

正式凭证在 Roo 出海（voyageseek）空间，站点 `pay.weixin.qq.com`：商户 API 私钥 `vk_caa292a1-1949-4d77-9bf5-4560e1fae272`（商户号、AppID、证书序列号在附加参数）、微信支付公钥 `vk_901ea6f4-470d-4066-9ce4-14100b2665b0`（公钥 ID 在附加参数）、APIv3 密钥 `vk_c764f963-fa6f-4822-9c72-d2ba3853e741`。APIv2 密钥用不到，不用设。公钥 ID 里嵌的数字不是商户号，不要据此推断。

## 正式部署前核对
站点文件（`deploy/env/cn-prod.site.env`）与 secrets 填好后，在生产主机上执行 `scripts/deploy-prod.sh --profile cn --check`，会列出缺的或格式不对的项（只报键名）。正式环境要设 `WECHATPAY_ENVIRONMENT=LIVE`；接口地址与通知地址不用写，缺省就是正式值（cn-#92）。
