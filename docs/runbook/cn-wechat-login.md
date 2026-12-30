# 中国站微信登录（cn-#28、cn-#129）与小程序 / App 请求头会话

设计：23 页 §5.9 第 2–4 条；变更 `docs/design-changes/cn-site.md` cn-#28、cn-#129。

## 前提（用户待办）
1. **小程序**：用中国实体注册微信小程序，并在微信开放平台绑定，否则微信不给 unionid，各端账号只能各自按 openid 识别（23 页 C1）。
2. **公众号（H5）**：服务号，网页授权域名设为买家站域名（如 `www.vsshop.cn`）。
3. **App**：开放平台移动应用。
4. 手机号快速验证组件（`getPhoneNumber`）由微信**按次收费**，需在小程序后台开通；不开通时让用户改用短信验证码绑定手机号。

## 配置（环境变量 → `shop.wechat.*`）
| 端 | AppID | 密钥 |
| --- | --- | --- |
| 小程序 | `WECHAT_MP_APP_ID` | `WECHAT_MP_APP_SECRET` |
| 公众号 H5 | `WECHAT_H5_APP_ID` | `WECHAT_H5_APP_SECRET` |
| App | `WECHAT_APP_APP_ID` | `WECHAT_APP_APP_SECRET` |
| 电脑网页扫码（网站应用） | `WECHAT_WEB_APP_ID` | 见下一节 |

- 密钥走凭据管家（`secret:`），不写进仓库与 compose 文件。某端没配时该端的接口返回“登录方式未开放”。
- 登录方式：中国站 `shop.auth.login-methods=password,phone-otp,wechat,alipay`（`application-cn.yml`）；buyer-web 登录页只在微信内置浏览器里、且公众号（H5）的 AppID 与密钥都已配置时显示微信按钮（cn-#121），配好后自动出现（站点设置有 60 秒缓存）。
- 请求头会话：`shop.auth.header-session.enabled`（中国站 `true`，美国站 `false`）。
- 最低版本：`CLIENT_MIN_VERSION_MINIPROGRAM` / `CLIENT_MIN_VERSION_APP`（如 `1.2.0`）；留空不检查。配了之后，低于下限或不带 `X-App-Version` 的小程序 / App 请求返回 426 `COMMON_CLIENT_UPGRADE_REQUIRED`，客户端提示升级。

## 电脑网页扫码登录（网站应用，cn-#129）
只在电脑浏览器显示。手机普通浏览器用密码、短信登录；微信内置浏览器走公众号授权。

**开通（用户本人在 [微信开放平台](https://open.weixin.qq.com) 办，见 `docs/handoff.md`）**
1. 开放平台账号完成开发者资质认证。
2. “管理中心 → 网站应用”创建应用并提交审核。按官方审核要求：名称不超过 10 个汉字，不能含“测试”“微信”等字样；官网 `https://www.vsshop.cn` 要能打开，有应用介绍、用户协议、备案号和联系方式，主体与认证主体一致；另要提交盖章的《微信开放平台网站信息登记表》。
3. 审核通过后，“授权回调域”填 `www.vsshop.cn`，只填域名，不带 `https://` 和路径。
4. 同一个开放平台账号里“绑定小程序”，绑上小程序“共帆优选”。不绑的话，同一个人在网页和小程序的标识对不上。
5. AppID、AppSecret 存进 Roo 出海空间，站点 `open.weixin.qq.com`，不发到聊天里。

**业务域名（cn-#142）**
- 与授权回调域不是一回事：扫码登录只看授权回调域；业务域名是“拉起小程序”“发送给朋友”“分享到朋友圈”这几项能力的前提。
- 在[微信开发者平台](https://developers.weixin.qq.com/platform)“网站和桌面应用 → 开发信息”配置，填 `https://www.vsshop.cn`，结尾不带 `/`；最多 3 个，每月最多改 5 次。
- 微信要在域名根目录读到校验文件：`frontend/buyer-web/public/sbe0TgRXwx.txt`，内容与平台下载的一致，末尾没有换行，不要删。它是公开内容，不是密钥。文件随买家站镜像发布，换文件要重新部署。
- 小程序的业务域名是另一处配置（公众平台“开发管理 → 开发设置 → 业务域名”，cn-#159），校验文件是同目录的 `MP_verify_12374d98bbce1c74658ba2005ec4a25f.txt`，也不要删；没配时小程序里的协议、隐私政策和营业执照页打不开。
- 这几项能力开通后，网页还要接入微信的 PC OpenSDK 才用得上，现在没有接。

**配置**
| 环境变量 | 放哪里 | 说明 |
| --- | --- | --- |
| `WECHAT_WEB_APP_ID` | 站点环境文件 | 网站应用 AppID；留空时登录页与账户页都不显示微信扫码 |
| `SHOP_SECRET_<环境>_WECHAT_WEB_APP_SECRET` | secrets 文件（测试站 `STAGING`，正式 `PROD`） | AppSecret |

换码地址单独配置（`shop.wechat-web-login.api-base`，缺省正式地址），不跟随小程序的模拟服务。改完重启后端；站点设置有 60 秒缓存。

**联调核对**
1. 电脑打开登录页，勾选协议，点“微信登录”，出现微信二维码。
2. 新微信：扫码后回到绑定手机号，分别用短信、已有账号的密码各绑一次。
3. 退出再扫：直接登录，不再要手机号。
4. “我的”页面绑定、解绑；解绑后小程序也要重新验证手机号。
5. 同一个微信在小程序登录过的，网页扫码应直接进同一个账号。

**排错**
- 微信页面提示 `redirect_uri` 参数错误：授权回调域与 `shop.buyer.base-url` 的域名不一致。
- 日志 `wechat web login exchange failed: errcode=…`：40029 / 40163 是 code 过期或用过，重新扫码；40125 是 AppSecret 不对。
- 日志 `returned no unionid`：网站应用没有拿到 unionid，核对应用状态与开放平台认证。
- 微信里点“拒绝”时微信不会跳回网站，页面停在二维码页，属于微信的规则。

## 客户端约定（小程序 / App）
- 每个买家接口请求都带 `X-Client-Type: miniprogram|app`、`X-App-Version: x.y.z`；登录后带 `X-Session-Token: <登录响应的 sessionToken>`，可带 `X-Device-Id`。
- 不存 Cookie。带了 `SHOP_SID` Cookie 的请求按浏览器处理（要双提交 CSRF）。
- 登录：`wx.login` 拿到 code → `POST /api/buyer/v1/auth/wechat/login {app:"miniprogram", code}`；返回 `PHONE_REQUIRED` 时用手机号组件拿 phoneCode → `POST /auth/wechat/bind-phone {bindToken, phoneCode}`，或先 `POST /auth/otp/send {phone}` 再 `bind-phone {bindToken, phone, challengeId, code}`。绑定令牌 10 分钟有效、用一次就失效。
- 公众号 H5：跳 `GET /api/buyer/v1/auth/wechat/authorize?next=/...`；需要绑手机号时回到 `/login?wechat=bind`。

## 中国站 staging（m6）用模拟服务登录（cn-#59）
真实小程序 AppID 就绪前，m6 的后端换码也走 wechatpay-mock（`deploy/env/cn-staging.site.env`：`WECHAT_MP_APP_ID=wxmock0000000001`、`SHOP_WECHAT_APIBASE=http://wechatpay-mock:12120`；AppSecret 由部署脚本导出 `WECHAT_MP_APP_SECRET`，与模拟服务同一个）。
- 小程序开发者工具：项目 AppID 用测试号或“游客模式”都行，`wx.login` 的 code 会原样发给后端；模拟服务对任意 code 给同一个 openid，所以开发者工具里始终是同一个微信用户。
- 要模拟另一个微信用户（首次登录走 `PHONE_REQUIRED`），code 传 `mock-<名字>`，名字不同 openid 就不同。
- 绑手机号：手机号组件在开发者工具里拿到的 code 发给 `bind-phone {bindToken, phoneCode}`，模拟服务按 code 派生一个 139 号段号码；想绑到指定号码（如已有账号要合并），`phoneCode` 直接传 11 位手机号。也可以走短信验证码（阿里云短信模拟服务，验证码见 cn-staging-m6 runbook）。
- 真机联调仍要真实 AppID 与公网 https 入口（用户待办）。

## 排障
- 日志只记微信 `errcode`：40029 code 无效或已用过；40163 code 已被使用；40001 / 42001 凭据失效（会自动刷新重试一次）；-2 正文无法解析。
- 指标 `shop_client_requests_total{client_type}` 看各端请求量；MDC 字段 `clientType`、`appVersion`。
- `AUTH_WECHAT_ALREADY_BOUND`（409）：这个微信已绑在别的账号上，或账号已绑了另一个微信；不自动替换；网页上可在“我的”页面自己解绑（电脑浏览器），或由客服按账号解绑后重试。
