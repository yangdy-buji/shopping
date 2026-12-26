# 中国站微信登录与小程序 / App 请求头会话（cn-#28）

设计：23 页 §5.9 第 2–4 条；变更 `docs/design-changes/cn-site.md` cn-#28。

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

- 密钥走凭据管家（`secret:`），不写进仓库与 compose 文件。某端没配时该端的接口返回“登录方式未开放”。
- 登录方式：中国站 `shop.auth.login-methods=password,phone-otp,wechat,alipay`（`application-cn.yml`）；buyer-web 登录页只在微信内置浏览器里、且公众号（H5）的 AppID 与密钥都已配置时显示微信按钮（cn-#121），配好后自动出现（站点设置有 60 秒缓存）。
- 请求头会话：`shop.auth.header-session.enabled`（中国站 `true`，美国站 `false`）。
- 最低版本：`CLIENT_MIN_VERSION_MINIPROGRAM` / `CLIENT_MIN_VERSION_APP`（如 `1.2.0`）；留空不检查。配了之后，低于下限或不带 `X-App-Version` 的小程序 / App 请求返回 426 `COMMON_CLIENT_UPGRADE_REQUIRED`，客户端提示升级。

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
- `AUTH_WECHAT_ALREADY_BOUND`（409）：这个微信已绑在别的账号上，或账号已绑了另一个微信；不自动替换，需客服按账号解绑后重试。
