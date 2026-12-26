# 中国站支付宝登录（cn-#122）

设计：23 页 §5.9；与支付宝支付共用一个应用和一对密钥（`docs/runbook/cn-alipay.md`）。支付宝不收费。

## 在哪里能用
| 打开方式 | 是否显示“支付宝登录” |
| --- | --- |
| 电脑浏览器 | 显示，支付宝授权页可扫码或输账号 |
| 支付宝 App 里打开网站 | 显示 |
| 手机普通浏览器、微信里 | 不显示，用密码或短信登录 |

手机普通浏览器不支持的原因：支付宝规定授权页要在支付宝客户端里打开（[说明](https://opendocs.alipay.com/support/04y56c)、[唤起方式](https://opendocs.alipay.com/open/020oir)），唤起 App 后回调落在 App 里，原浏览器不会登录。

## 打开前（用户待办，见 `docs/handoff.md`）
用企业主账号登录支付宝开放平台，在应用“开发设置”里：
1. 授权回调地址填 `https://www.vsshop.cn/api/buyer/v1/auth/alipay/callback`；沙箱应用填同一个地址。
   取消勾选“只验证域名”，只允许这一个地址。保存时要同意蚂蚁的漏洞扫描协议，由用户本人点。
2. 确认有“获取会员信息”能力（2026-12-26 核对：正式应用已开通）。
3. 看“openid 配置管理”的状态，正式打开登录前定好（2026-12-26 核对：正式应用已启用 openid，不用改）。系统优先存 open_id，没有才存 user_id；有用户绑定以后再切换，老用户会被当成新的支付宝，要重新绑定。

## 配置
| 环境变量 | 说明 |
| --- | --- |
| `ALIPAY_LOGIN_ENABLED` | 缺省 `false`；`true` 时登录页与账户页显示支付宝 |
| `ALIPAY_APP_ID`、`ALIPAY_GATEWAY_URL`、`ALIPAY_APP_PRIVATE_KEY_REF`、`ALIPAY_PUBLIC_KEY_REF` | 与支付相同，不用另配 |
| `ALIPAY_AUTHORIZE_URL` | 一般留空，随网关取正式或沙箱授权页 |

- 正式授权页 `https://openauth.alipay.com/oauth2/publicAppAuthorize.htm` 已对过官方文档；沙箱授权页 `https://openauth-sandbox.dl.alipaydev.com/oauth2/publicAppAuthorize.htm` **还没在官方页核对**，沙箱联调时打不开就用 `ALIPAY_AUTHORIZE_URL` 改。
- 登录要用与支付不同的应用时，用 `SHOP_ALIPAYLOGIN_APPID`、`SHOP_ALIPAYLOGIN_GATEWAYURL`、`SHOP_ALIPAYLOGIN_APPPRIVATEKEYREF`、`SHOP_ALIPAYLOGIN_ALIPAYPUBLICKEYREF` 单独覆盖。中国站测试站就是这样：付款走沙箱，登录用正式应用“共帆优选”（用户 2026-12-26 同意；沙箱应用不在企业账号下），密钥在 m6 的 secrets 文件 `SHOP_SECRET_STAGING_ALIPAY_LOGIN_APP_PRIVATE_KEY`、`SHOP_SECRET_STAGING_ALIPAY_LOGIN_PUBLIC_KEY`，没填时不显示支付宝。
- 站点设置有 60 秒缓存，开关生效后稍等再看登录页。

## 联调核对（测试站，正式应用）
1. 电脑上点“支付宝登录”，授权后回到绑定手机号页面，用短信或密码绑定，登录成功。（2026-12-26 通过）
2. 退出再登录，不再要手机号。（2026-12-26 通过）
3. 用已有账号在“我的”页面绑定、解绑。（待核对）
4. 在支付宝 App 里打开网站登录。（待核对）

## 排错
- 日志 `alipay login exchange failed` 只记错误码：授权码无效或过期重新登录即可；签名类错误核对应用私钥与支付宝公钥是不是同一应用。
- 支付宝页面提示回调地址不符：核对授权回调地址与买家站地址（`shop.buyer.base-url`）一致。
- `/login?alipay=error`：也可能是授权页开太久、换了浏览器或回调被重复打开，重新点登录。
- `AUTH_ALIPAY_ALREADY_BOUND`（409）：这个支付宝已绑别的账号，或账号已绑另一个支付宝；先在原账号解绑。
- 要停用：`ALIPAY_LOGIN_ENABLED=false` 后重启，已绑用户仍可用手机号登录。
