# 中国站支付宝（C3-2，cn-#32）

接入包 `payment-alipay` 随镜像发布，只有 profile `cn` 登记（`shop.channel.payment.providers` 含 alipay，`vsshop.2c` 绑定连接 `alipay-main`）。网页下单后整页跳到支付宝收银台（电脑网站支付），付款后回到结果页；小程序与 App 不出支付宝。手机浏览器改用手机网站支付的入口随 C4-2。

支付宝登录共用本应用与密钥，见 `docs/runbook/cn-alipay-login.md`（cn-#122）。

## 需要的资料（用户待办）
- 支付宝开放平台网页 / 移动应用的 AppID，签约「电脑网站支付」「手机网站支付」，应用已上线。
- 接口加签方式选**公钥模式**、RSA2：应用私钥（自己生成，PKCS#8）与支付宝公钥（开放平台上传应用公钥后取得）。本包不支持公钥证书模式。
- 卖家 ID（PID，2088 开头）：填了就核对通知的 seller_id。
- 正式应用“共帆优选”（2026-12-25 上线，AppID `2021007135651927`）：凭证在 Roo 出海（voyageseek）空间 `vk_f711fab2-5cff-4bd8-a96d-73f616e869db`，含应用私钥（单行 PKCS#8）、应用公钥、支付宝公钥与卖家 ID；私钥与平台登记的应用公钥已核对配对；2026-12-25 用它在测试站做过一笔 0.10 元付款和全额退款。
- 沙箱凭证已登记在 Roo 出海（voyageseek）空间：应用 `vk_bdb28dd0-5579-48a5-b71f-ed6e1b4c7228`、买家 `vk_885f6767-8c8b-4fb3-a374-94de3457cce2`、商家 `vk_e9b80bc8-d129-4ed5-883d-eeeccb8feddf`；中国站 staging 2026-12-23 至 12-27 接的是沙箱（cn-#90），之后改为正式（cn-#131）。
- 沙箱联调记录（2026-12-23，`4c72a8616`，订单 S213572812166295142641，25.85 元）：付款通知经公网送达并验签通过，由通知更新支付单；签名错误的通知返回 400；待发货时买家取消，约 3 秒全额退款，库存恢复，支付宝侧查询一致。未测：部分退款、发货后退货退款、次日对账。
- 付款后跳回时浏览器报 `ERR_NAME_NOT_RESOLVED`：多半是域名查询偶发超时（当天从美国网络直查阿里云权威 DNS，100 次超时 11 次），不影响到账，刷新即可。正式上线前要从国内网络测一遍 `www.vsshop.cn` 的解析。
- 沙箱验收（设计 §5.6）：开放平台「沙箱应用」的 AppID、密钥与沙箱买家账号，网关 `https://openapi-sandbox.dl.alipaydev.com/gateway.do`。

## 部署配置
| 项 | 环境变量 / secrets |
|---|---|
| AppID | `ALIPAY_APP_ID` |
| 卖家 ID | `ALIPAY_SELLER_ID` |
| 网关（缺省正式；沙箱填上面的地址） | `ALIPAY_GATEWAY_URL` |
| 异步通知地址（缺省 `https://hooks.vsshop.cn/webhooks/payment/alipay/alipay-main`，外网可达） | `ALIPAY_NOTIFY_URL` |
| 付款后回到的页面（缺省 `https://www.vsshop.cn/checkout/result?parent={parent}`） | `ALIPAY_RETURN_URL` |
| 跳转地址有效分钟数（缺省 30） | `ALIPAY_TIME_EXPIRE_MINUTES` |
| 应用私钥（单行 Base64 或 PEM 都可） | secrets `SHOP_SECRET_<环境>_ALIPAY_APP_PRIVATE_KEY`（或 `ALIPAY_APP_PRIVATE_KEY_REF`） |
| 支付宝公钥 | secrets `SHOP_SECRET_<环境>_ALIPAY_PUBLIC_KEY` |

密钥只放 secrets 文件，不进仓库与对话。未配齐时 health 为 DOWN，收银台按渠道不可用处理；美国站不受影响（包非关键）。

订单标题（收银台与支付宝账单里的商品名）用真实商品名，特殊字符会换成空格；取不到时显示缺省文案加父单号（cn-#133，2026-12-27 在真实收银台核对通过）。

## 异步通知
- 路径 `/webhooks/payment/alipay/alipay-main`，表单（application/x-www-form-urlencoded）；按支付宝公钥验签（RSA2），核对 app_id 与 seller_id。
- 处理后回 `success`（text/plain），重复与不关心的通知也一样；验签失败回 4xx，支付宝在约 25 小时内按间隔重发。
- 只有付款成功（TRADE_SUCCESS / TRADE_FINISHED）推进支付；交易关闭、退款类通知只落收件箱。收件箱按 `商户订单号:交易状态` 去重。
- 通知地址须经 Cloudflare / 境内负载均衡直通 web 角色，不能有登录或人机验证拦截。

## 漏通知兜底
- 买家打开收银台前支付宝上没有这笔交易：查单按等待付款处理。兜底查询任务（每分钟，上次查询超过 10 分钟）覆盖已下发跳转地址仍为 CREATED 的尝试，支付单到期关单前也会先查单。
- 结果页 `payment-result?sync=true`（支付宝把买家带回结果页时就会调）主动查单，同一尝试每 3 秒最多一次。
- 每次点支付另签新地址并取消旧尝试；旧地址在过期前万一被付款，平台按重复支付全额退款。

## 退款
- 退款应答 fund_change = Y 即退成；N 以退款查询为准（同一退款请求号重复提交也是 N）。
- 商户余额不足可重试；交易状态不对 / 已完结 / 超过可退金额进人工核对（退款异常待办），到支付宝商家平台查实后在后台标记。

## 对账
- 开关 `payment.reconcile.alipay` 缺省关；沙箱或 staging 验证过账单下载后在后台打开。
- 每天 UTC 03:00 对**前两日**：UTC 日 D 要用北京日 D 与 D + 1 两份交易账单（zip，GBK「业务明细」），按完成时间过滤；北京时间次日 10:30 前「账单不存在」本次失败、次日或后台手动重跑，之后仍不存在视为当日无交易。

## 测试站使用正式支付宝（cn-#131）
www.vsshop.cn（m6 的 cn-staging）的支付宝长期用正式应用，付款真扣钱、进公司账户；微信支付、微信登录同日也改为正式（cn-#134，见 `docs/runbook/cn-wechatpay.md`「测试站使用正式微信支付」）。

- 与支付宝登录共用正式应用和密钥（m6 secrets 的 `SHOP_SECRET_STAGING_ALIPAY_LOGIN_*`）。换密钥或清理登录密钥会同时影响付款。
- `ALIPAY_SELLER_ID` 留空：仓库公开，不写卖家 ID；通知仍核对签名与 app_id。
- 自动打单保持关闭：付款后的订单停在“待发货”，由人处理；不发货的订单在发货前取消，会原路全额退款（手续费不退）。
- 测试下单不要付款，确实要付时用 0.10 元的“支付测试”商品并立即取消退款。
- 沙箱时期付过款的订单，切换后不能再查单和退款。
- 换回沙箱（要用户同意）：当时生效的站点文件（现在是 m6 的 `cn-staging.site-live.env`）改为 `ALIPAY_ENVIRONMENT=SANDBOX`、`ALIPAY_GATEWAY_URL=https://openapi-sandbox.dl.alipaydev.com/gateway.do`、`ALIPAY_APP_ID=2021000122652114`、`ALIPAY_SELLER_ID=2088721001785012`、两个 `_REF` 换成 `secret:staging/alipay-sandbox/app-private-key` 与 `secret:staging/alipay-sandbox/public-key`，再部署。切换后正式收的款不能在系统里退，先处理完。
- 只换微信或只换支付宝时，在当时生效的站点文件上改，不要动另一家；不要删 `cn-staging.local.env` 的 `SHOP_SITE_ENV_FILE`。

## 真实商户小额验证
只在中国站 staging、每笔不超过 0.10 元、每次先在对话里确认，验完立即退款。

2026-12-25 已验证：电脑网站支付 0.10 元付款、异步通知、取消订单、全额退款（约 1 秒完成）。没验证：手机网站支付、部分退款、发货后退货退款、对账单下载。

临时切换正式密钥的做法与注意事项（支付宝、微信通用）：
1. 不改仓库里的 `deploy/env/cn-staging.site.env`。在 m6 上复制一份临时站点配置，只改渠道相关的项，用 `cn-staging.local.env` 的 `SHOP_SITE_ENV_FILE` 指过去；正式密钥写进 secrets 时用单独的变量名（带 `_LIVE_`），不覆盖沙箱或模拟值。
2. 付款前核对：后台“自动打单”关闭（测试站的快递鸟是真实接口，打开会下真实顺丰单）、应付总额不超过 0.10 元。
3. 验完先删 secrets 里的 `_LIVE_` 变量和 `SHOP_SITE_ENV_FILE` 那一行，再重新部署，这样新容器里不会带正式密钥。这一行不删，以后每次部署都会继续用正式渠道，仓库里站点配置的改动也不会生效。
4. 从 vs 用 SSH 连 m6 时退出码传不回来，部署是否成功要看容器的提交号与健康状态。

## 正式部署前核对
站点文件（`deploy/env/cn-prod.site.env`）与 secrets 填好后，在生产主机上执行 `scripts/deploy-prod.sh --profile cn --check`，会列出缺的或格式不对的项（只报键名）。正式环境要设 `ALIPAY_ENVIRONMENT=LIVE`；接口地址与通知地址不用写，缺省就是正式值（cn-#92）。
