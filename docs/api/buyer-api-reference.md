# 买家接口参考（生成文件）

由 `scripts/docs/gen-buyer-api-reference.py` 从契约快照 `frontend/api-client/openapi/buyer.json` 生成，共 203 个路径、220 个接口。**不要手改**；接口变更后重新生成并提交。

- 路径省略前缀 `/api/buyer/v1`（不以它开头的路径写全）。请求头、登录、错误格式、金额与 id 的写法见 [对接指南](README.md)。
- 结构用接近 TypeScript 的写法：`?` 表示可能不返回或可不传；`//` 后是字段说明。id 一律是字符串。
- 响应只列 200 的结构；失败统一是 `{ code, message, details, traceId }`。

## 目录

- [站点设置](#站点设置)（3）
- [登录与会话](#登录与会话)（36）
- [登录与会话（手机号、微信）](#登录与会话手机号微信)（13）
- [账户资料](#账户资料)（5）
- [收货地址](#收货地址)（5）
- [行政区划](#行政区划)（1）
- [首页、类目与搜索](#首页类目与搜索)（9）
- [商品详情](#商品详情)（7）
- [商品附加服务](#商品附加服务)（1）
- [购物车](#购物车)（6）
- [结算与提交订单](#结算与提交订单)（6）
- [支付方式](#支付方式)（4）
- [订单](#订单)（15）
- [物流](#物流)（5）
- [承运商](#承运商)（1）
- [发票](#发票)（3）
- [售后](#售后)（12）
- [优惠券与活动](#优惠券与活动)（7）
- [评价与问答](#评价与问答)（13）
- [站内信](#站内信)（5）
- [通知偏好](#通知偏好)（4）
- [收藏、足迹与买家资产](#收藏足迹与买家资产)（11）
- [客服](#客服)（13）
- [帮助中心](#帮助中心)（3）
- [服务券与凭证](#服务券与凭证)（7）
- [服务单（送装）](#服务单送装)（3）
- [召回](#召回)（4）
- [隐私权利](#隐私权利)（4）
- [埋点](#埋点)（4）
- [推广落地页](#推广落地页)（2）
- [浏览器安全上报](#浏览器安全上报)（1）
- [buyer-group-sale](#buyer-group-sale)（3）
- [buyer-instant](#buyer-instant)（1）
- [buyer-pickup](#buyer-pickup)（3）

## 站点设置

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/site/free-shipping` | 全店满额包邮门槛（公开，CDN 60 秒；没有生效活动时 active = false） |
| GET | `/site/payment-methods` | 本发起端可用的支付方式（公开；CARD / PAYPAL / WECHAT_PAY / ALIPAY 等） |
| GET | `/site/settings` | 买家站运行时设置：法律页面开关、GA4 衡量 ID、法律页面主体信息与站点参数（币种、语言、业务日时区、备案号、登录方式；公开，CDN 60 秒） |

### GET /site/free-shipping

全店满额包邮门槛（公开，CDN 60 秒；没有生效活动时 active = false）

响应：

```ts
{
  active?: boolean
  shippingMethods?: string[]
  threshold?: {
    amount?: string
    currency?: string
  }
}
```

### GET /site/payment-methods

本发起端可用的支付方式（公开；CARD / PAYPAL / WECHAT_PAY / ALIPAY 等）

响应：

```ts
string[]
```

### GET /site/settings

买家站运行时设置：法律页面开关、GA4 衡量 ID、法律页面主体信息与站点参数（币种、语言、业务日时区、备案号、登录方式；公开，CDN 60 秒）

响应：

```ts
{
  alipayLogin?: boolean
  announcement?: {
    link?: string
    text?: string
  }
  brandName?: string
  brandWordmark?: string
  businessLicenseCompanyType?: string
  businessLicenseCreditCode?: string
  businessLicenseLegalRepresentative?: string
  businessLicenseRegisteredCapital?: string
  businessLicenseUrl?: string
  businessZone?: string
  challengeProvider?: string
  challengeSiteKey?: string
  consentBannerEnabled?: boolean
  consentBody?: string
  consentTextVersion?: string
  consentTitle?: string
  country?: string
  currency?: string
  ga4MeasurementId?: string
  icpNo?: string
  legalAddress?: string
  legalContactEmail?: string
  legalEntityName?: string
  legalPages?: boolean
  locale?: string
  loginMethods?: string[]
  minAmountHints?: { [key: string]: string }
  passkeyLogin?: boolean
  posthogHost?: string
  posthogKey?: string
  psbNo?: string
  returnWindowDays?: number
  serviceHours?: string
  servicePhone?: string
  storeMapKey?: string
  taxInclusive?: boolean
  wechatBrowserLogin?: boolean
  wechatWebLogin?: boolean
}
```

## 登录与会话

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/auth/email-change/confirm-current` | 校验当前邮箱验证码并登记新邮箱，向新邮箱发验证码 |
| POST | `/auth/email-change/confirm-new` | 校验新邮箱验证码并完成更换：其他设备登出，当前会话换新 id，新旧邮箱各发一封安全提醒 |
| POST | `/auth/email-change/start` | 开始更换邮箱：向当前邮箱发验证码（要求 15 分钟内登录过，否则 401 AUTH_REAUTH_REQUIRED） |
| POST | `/auth/email-change/undo` | 撤销邮箱更换（原邮箱邮件中的一次性链接，7 天内有效，免登录）：恢复原邮箱并登出全部设备 |
| POST | `/auth/logout` | 登出当前设备 |
| POST | `/auth/logout-all` | 登出全部设备 |
| POST | `/auth/otp/send` | 发送验证码（邮箱或手机号二选一，60 秒冷却；登录方式见站点设置 loginMethods）；中国站手机号未注册时不发，AUTH_PHONE_NOT_REGISTERED |
| POST | `/auth/otp/verify` | 校验验证码并登录；邮箱或手机号未注册则同时注册（中国站手机号除外，注册走 /auth/register） |
| GET | `/auth/passkeys` | 已开通指纹 / 面容登录的设备 |
| POST | `/auth/passkeys` | 开通：提交设备创建的通行密钥；成功后发站内信提醒 |
| POST | `/auth/passkeys/login` | 指纹 / 面容登录：提交设备签名并登录；失败统一 AUTH_PASSKEY_FAILED，挑战过期为 AUTH_PASSKEY_EXPIRED。不能注册新账号 |
| POST | `/auth/passkeys/login/options` | 指纹 / 面容登录：取挑战（5 分钟有效、只能用一次、只在本浏览器有效）；本站是否开放见站点设置 passkeyLogin |
| POST | `/auth/passkeys/registration/options` | 开通：取创建参数；没先确认短信验证码时 403 AUTH_PASSKEY_VERIFY_REQUIRED |
| POST | `/auth/passkeys/verification` | 开通或删除前确认本人：给账号手机号发短信验证码 |
| POST | `/auth/passkeys/verification/confirm` | 校验短信验证码；之后 10 分钟内可在当前登录会话里开通或删除 |
| DELETE | `/auth/passkeys/{passkeyId}` | 删除一台设备的指纹 / 面容登录；没先确认短信验证码时 403 AUTH_PASSKEY_VERIFY_REQUIRED |
| GET | `/auth/password` | 当前账号的密码状态：本站是否开放密码登录、是否已设密码 |
| PUT | `/auth/password` | 设置或修改密码，登出其他设备：首次设置要求 15 分钟内登录过（否则 401 AUTH_REAUTH_REQUIRED），修改须给当前密码；不发短信 |
| POST | `/auth/password/login` | 手机号 + 密码登录；手机号未注册、没设密码与密码错误同一错误 AUTH_PHONE_LOGIN_FAILED，多次错误后 AUTH_PASSWORD_LOCKED |
| POST | `/auth/password/reset` | 忘记密码：校验短信验证码并设新密码，登出其他设备，当前浏览器登录；密码不合规时验证码不消耗 |
| POST | `/auth/password/reset/otp` | 忘记密码：给已注册的手机号发短信验证码；未注册时不发，AUTH_PHONE_NOT_REGISTERED |
| GET | `/auth/providers` | 已启用的社交登录方式（google、apple） |
| POST | `/auth/register` | 注册：校验短信验证码，建账号并登录；之后可用 PUT /auth/password 设密码 |
| POST | `/auth/register/otp` | 注册：给未注册的手机号发短信验证码；已注册时不发，409 AUTH_PHONE_REGISTERED |
| GET | `/auth/session` | 当前买家会话；未登录、账号已封禁或注销返回 401（每次复核账号状态，显示名取最新） |
| GET | `/auth/sessions` | 登录设备列表 |
| POST | `/auth/sessions/revoke` | “不是我”：凭邮件中的一次性令牌登出该设备 |
| DELETE | `/auth/sessions/{sessionId}` | 远程登出某个设备 |
| POST | `/auth/social/bind` | 同邮箱账号：输入发到该邮箱的验证码后绑定并登录 |
| GET | `/auth/social/identities` | 已绑定的第三方登录（Google、Apple、支付宝、微信） |
| DELETE | `/auth/social/identities/{provider}` | 解绑 Google、Apple、支付宝或微信登录（邮箱或手机号仍可登录；有邮箱的发安全提醒邮件） |
| POST | `/auth/step-up/start` | 开始二次验证（查看凭证）：向账号邮箱发验证码 |
| POST | `/auth/step-up/verify` | 校验验证码，返回 10 分钟有效的验证令牌 |
| GET | `/auth/{provider}/authorize` | 跳转到身份提供方授权页 |
| GET | `/auth/{provider}/callback` | 身份提供方回调（Google 为 GET，Apple 为 form_post） |
| POST | `/auth/{provider}/callback` | 身份提供方回调（Google 为 GET，Apple 为 form_post） |

### POST /auth/email-change/confirm-current

校验当前邮箱验证码并登记新邮箱，向新邮箱发验证码

请求体：

```ts
{
  challengeId?: string
  changeNo?: string
  code?: string
  newEmail?: string
}
```

响应：

```ts
{
  challengeId?: string
  changeNo?: string
  maskedEmail?: string
}
```

### POST /auth/email-change/confirm-new

校验新邮箱验证码并完成更换：其他设备登出，当前会话换新 id，新旧邮箱各发一封安全提醒

请求体：

```ts
{
  challengeId?: string
  changeNo?: string
  code?: string
}
```

响应：

```ts
{
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  userId?: string
}
```

### POST /auth/email-change/start

开始更换邮箱：向当前邮箱发验证码（要求 15 分钟内登录过，否则 401 AUTH_REAUTH_REQUIRED）

响应：

```ts
{
  challengeId?: string
  changeNo?: string
  cooldownSeconds?: number
  maskedEmail?: string
}
```

### POST /auth/email-change/undo

撤销邮箱更换（原邮箱邮件中的一次性链接，7 天内有效，免登录）：恢复原邮箱并登出全部设备

请求体：

```ts
{
  token?: string
}
```

响应：

```ts
{
  reverted?: boolean
}
```

### POST /auth/logout

登出当前设备

响应：无内容。

### POST /auth/logout-all

登出全部设备

响应：无内容。

### POST /auth/otp/send

发送验证码（邮箱或手机号二选一，60 秒冷却；登录方式见站点设置 loginMethods）；中国站手机号未注册时不发，AUTH_PHONE_NOT_REGISTERED

请求体：

```ts
{
  challengeToken?: string
  email?: string
  phone?: string
  wechatBind?: boolean
}
```

响应：

```ts
{
  challengeId?: string
  cooldownSeconds?: number
}
```

### POST /auth/otp/verify

校验验证码并登录；邮箱或手机号未注册则同时注册（中国站手机号除外，注册走 /auth/register）

请求体：

```ts
{
  agreementAccepted?: boolean
  challengeId: string
  challengeToken?: string
  code: string
  email?: string
  marketingEmailOptIn?: boolean
  phone?: string
}
```

响应：

```ts
{
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  userId?: string
}
```

### GET /auth/passkeys

已开通指纹 / 面容登录的设备

响应：

```ts
{
  available?: boolean
  items?: {
    createdAt?: string（ISO-8601 时间）
    credentialId?: string
    label?: string
    lastUsedAt?: string（ISO-8601 时间）
    passkeyId?: string
  }[]
  limit?: number
}
```

### POST /auth/passkeys

开通：提交设备创建的通行密钥；成功后发站内信提醒

请求体：

```ts
{
  attestationObject: string
  clientDataJSON: string
  transports?: string[]
}
```

响应：

```ts
{
  createdAt?: string（ISO-8601 时间）
  credentialId?: string
  label?: string
  lastUsedAt?: string（ISO-8601 时间）
  passkeyId?: string
}
```

### POST /auth/passkeys/login

指纹 / 面容登录：提交设备签名并登录；失败统一 AUTH_PASSKEY_FAILED，挑战过期为 AUTH_PASSKEY_EXPIRED。不能注册新账号

请求体：

```ts
{
  authenticatorData: string
  clientDataJSON: string
  credentialId: string
  signature: string
  userHandle?: string
}
```

响应：

```ts
{
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  userId?: string
}
```

### POST /auth/passkeys/login/options

指纹 / 面容登录：取挑战（5 分钟有效、只能用一次、只在本浏览器有效）；本站是否开放见站点设置 passkeyLogin

响应：

```ts
{
  challenge?: string
  rpId?: string
  timeoutSeconds?: number
}
```

### POST /auth/passkeys/registration/options

开通：取创建参数；没先确认短信验证码时 403 AUTH_PASSKEY_VERIFY_REQUIRED

响应：

```ts
{
  accountName?: string
  algorithms?: number[]
  challenge?: string
  excludeCredentials?: {
    id?: string
    transports?: string[]
  }[]
  rpId?: string
  rpName?: string
  timeoutSeconds?: number
  userId?: string
}
```

### POST /auth/passkeys/verification

开通或删除前确认本人：给账号手机号发短信验证码

请求体：

```ts
{
  challengeToken?: string
}
```

响应：

```ts
{
  challengeId?: string
  cooldownSeconds?: number
  maskedPhone?: string
}
```

### POST /auth/passkeys/verification/confirm

校验短信验证码；之后 10 分钟内可在当前登录会话里开通或删除

请求体：

```ts
{
  challengeId: string
  code: string
}
```

响应：无内容。

### DELETE /auth/passkeys/{passkeyId}

删除一台设备的指纹 / 面容登录；没先确认短信验证码时 403 AUTH_PASSKEY_VERIFY_REQUIRED

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `passkeyId` | 路径 | string | 是 |  |

响应：无内容。

### GET /auth/password

当前账号的密码状态：本站是否开放密码登录、是否已设密码

响应：

```ts
{
  available?: boolean
  passwordSet?: boolean
}
```

### PUT /auth/password

设置或修改密码，登出其他设备：首次设置要求 15 分钟内登录过（否则 401 AUTH_REAUTH_REQUIRED），修改须给当前密码；不发短信

请求体：

```ts
{
  currentPassword?: string
  newPassword: string
}
```

响应：无内容。

### POST /auth/password/login

手机号 + 密码登录；手机号未注册、没设密码与密码错误同一错误 AUTH_PHONE_LOGIN_FAILED，多次错误后 AUTH_PASSWORD_LOCKED

请求体：

```ts
{
  challengeToken?: string
  password: string
  phone: string
  wechatBindToken?: string
}
```

响应：

```ts
{
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  userId?: string
}
```

### POST /auth/password/reset

忘记密码：校验短信验证码并设新密码，登出其他设备，当前浏览器登录；密码不合规时验证码不消耗

请求体：

```ts
{
  challengeId: string
  code: string
  newPassword: string
  phone: string
}
```

响应：

```ts
{
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  userId?: string
}
```

### POST /auth/password/reset/otp

忘记密码：给已注册的手机号发短信验证码；未注册时不发，AUTH_PHONE_NOT_REGISTERED

请求体：

```ts
{
  challengeToken?: string
  phone: string
}
```

响应：

```ts
{
  challengeId?: string
  cooldownSeconds?: number
}
```

### GET /auth/providers

已启用的社交登录方式（google、apple）

响应：

```ts
{
  providers?: string[]
}
```

### POST /auth/register

注册：校验短信验证码，建账号并登录；之后可用 PUT /auth/password 设密码

请求体：

```ts
{
  agreementAccepted?: boolean
  challengeId: string
  challengeToken?: string
  code: string
  phone: string
}
```

响应：

```ts
{
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  userId?: string
}
```

### POST /auth/register/otp

注册：给未注册的手机号发短信验证码；已注册时不发，409 AUTH_PHONE_REGISTERED

请求体：

```ts
{
  challengeToken?: string
  phone: string
}
```

响应：

```ts
{
  challengeId?: string
  cooldownSeconds?: number
}
```

### GET /auth/session

当前买家会话；未登录、账号已封禁或注销返回 401（每次复核账号状态，显示名取最新）

响应：

```ts
{
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  userId?: string
}
```

### GET /auth/sessions

登录设备列表

响应：

```ts
{
  createdAt?: string（ISO-8601 时间）
  current?: boolean
  deviceLabel?: string
  ipRegion?: string
  sessionId?: string
}[]
```

### POST /auth/sessions/revoke

“不是我”：凭邮件中的一次性令牌登出该设备

请求体：

```ts
{
  token: string
}
```

响应：

```ts
{
  revoked?: boolean
}
```

### DELETE /auth/sessions/{sessionId}

远程登出某个设备

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `sessionId` | 路径 | string | 是 |  |

响应：无内容。

### POST /auth/social/bind

同邮箱账号：输入发到该邮箱的验证码后绑定并登录

请求体：

```ts
{
  challengeId: string
  code: string
}
```

响应：

```ts
{
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  userId?: string
}
```

### GET /auth/social/identities

已绑定的第三方登录（Google、Apple、支付宝、微信）

响应：

```ts
{
  boundAt?: string（ISO-8601 时间）
  provider?: string
}[]
```

### DELETE /auth/social/identities/{provider}

解绑 Google、Apple、支付宝或微信登录（邮箱或手机号仍可登录；有邮箱的发安全提醒邮件）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `provider` | 路径 | string | 是 |  |

响应：无内容。

### POST /auth/step-up/start

开始二次验证（查看凭证）：向账号邮箱发验证码

响应：

```ts
{
  challengeId?: string
  cooldownSeconds?: number
  maskedEmail?: string
}
```

### POST /auth/step-up/verify

校验验证码，返回 10 分钟有效的验证令牌

请求体：

```ts
{
  challengeId?: string
  code?: string
}
```

响应：

```ts
{
  expiresAt?: string（ISO-8601 时间）
  verificationToken?: string
}
```

### GET /auth/{provider}/authorize

跳转到身份提供方授权页

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `provider` | 路径 | string | 是 |  |
| `next` | 查询 | string | 否 |  |

响应：无内容。

### GET /auth/{provider}/callback

身份提供方回调（Google 为 GET，Apple 为 form_post）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `provider` | 路径 | string | 是 |  |
| `code` | 查询 | string | 否 |  |
| `state` | 查询 | string | 否 |  |
| `error` | 查询 | string | 否 |  |

响应：无内容。

### POST /auth/{provider}/callback

身份提供方回调（Google 为 GET，Apple 为 form_post）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `provider` | 路径 | string | 是 |  |
| `code` | 查询 | string | 否 |  |
| `state` | 查询 | string | 否 |  |
| `error` | 查询 | string | 否 |  |

响应：无内容。

## 登录与会话（手机号、微信）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/auth/alipay/authorize` | 跳转到支付宝授权页登录（电脑浏览器与支付宝 App 内置浏览器） |
| POST | `/auth/alipay/bind-phone` | 支付宝首次登录绑定手机号（手机号已有账号则合并）并登录：短信验证码，或已有账号的登录密码 |
| GET | `/auth/alipay/callback` | 支付宝授权回调 |
| GET | `/auth/alipay/link` | 已登录的买家绑定支付宝：跳转到支付宝授权页（15 分钟内没登录过先去重新登录） |
| GET | `/auth/wechat/authorize` | 公众号 H5：跳转到微信网页授权页（只在微信内置浏览器里有效） |
| POST | `/auth/wechat/bind-phone` | 微信首次登录绑定手机号（手机号已有账号则合并）并登录：手机号组件、短信验证码，或已有账号的登录密码 |
| GET | `/auth/wechat/callback` | 公众号 H5：微信网页授权回调 |
| POST | `/auth/wechat/login` | 小程序 / App 微信登录：用 code 换身份；已有账号即登录，否则返回 PHONE_REQUIRED 与绑定令牌 |
| GET | `/auth/wechat/payer` | 公众号 H5：付款前静默授权取付款人 openid（只在微信内置浏览器里有效） |
| GET | `/auth/wechat/payer-callback` | 公众号 H5：付款人静默授权回调（openid 记在会话里，跳回付款页） |
| GET | `/auth/wechat/web/authorize` | 跳转到微信扫码登录页（电脑浏览器） |
| GET | `/auth/wechat/web/callback` | 微信扫码登录回调 |
| GET | `/auth/wechat/web/link` | 已登录的买家绑定微信：跳转到微信扫码页（15 分钟内没登录过先去重新登录） |

### GET /auth/alipay/authorize

跳转到支付宝授权页登录（电脑浏览器与支付宝 App 内置浏览器）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `next` | 查询 | string | 否 |  |

响应：无内容。

### POST /auth/alipay/bind-phone

支付宝首次登录绑定手机号（手机号已有账号则合并）并登录：短信验证码，或已有账号的登录密码

请求体：

```ts
{
  agreementAccepted?: boolean
  challengeId?: string
  challengeToken?: string
  code?: string
  password?: string
  phone: string
}
```

响应：

```ts
{
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  userId?: string
}
```

### GET /auth/alipay/callback

支付宝授权回调

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `auth_code` | 查询 | string | 否 |  |
| `state` | 查询 | string | 否 |  |

响应：无内容。

### GET /auth/alipay/link

已登录的买家绑定支付宝：跳转到支付宝授权页（15 分钟内没登录过先去重新登录）

响应：无内容。

### GET /auth/wechat/authorize

公众号 H5：跳转到微信网页授权页（只在微信内置浏览器里有效）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `next` | 查询 | string | 否 |  |

响应：无内容。

### POST /auth/wechat/bind-phone

微信首次登录绑定手机号（手机号已有账号则合并）并登录：手机号组件、短信验证码，或已有账号的登录密码

请求体：

```ts
{
  agreementAccepted?: boolean
  bindToken?: string
  challengeId?: string
  challengeToken?: string
  code?: string
  password?: string
  phone?: string
  phoneCode?: string
}
```

响应：

```ts
{
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  userId?: string
}
```

### GET /auth/wechat/callback

公众号 H5：微信网页授权回调

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `code` | 查询 | string | 否 |  |
| `state` | 查询 | string | 否 |  |

响应：无内容。

### POST /auth/wechat/login

小程序 / App 微信登录：用 code 换身份；已有账号即登录，否则返回 PHONE_REQUIRED 与绑定令牌

请求体：

```ts
{
  app: string
  code: string
}
```

响应：

```ts
{
  bindToken?: string
  displayName?: string
  newlyRegistered?: boolean
  sessionToken?: string
  status?: string
  userId?: string
}
```

### GET /auth/wechat/payer

公众号 H5：付款前静默授权取付款人 openid（只在微信内置浏览器里有效）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `next` | 查询 | string | 否 |  |

响应：无内容。

### GET /auth/wechat/payer-callback

公众号 H5：付款人静默授权回调（openid 记在会话里，跳回付款页）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `code` | 查询 | string | 否 |  |
| `state` | 查询 | string | 否 |  |

响应：无内容。

### GET /auth/wechat/web/authorize

跳转到微信扫码登录页（电脑浏览器）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `next` | 查询 | string | 否 |  |

响应：无内容。

### GET /auth/wechat/web/callback

微信扫码登录回调

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `code` | 查询 | string | 否 |  |
| `state` | 查询 | string | 否 |  |

响应：无内容。

### GET /auth/wechat/web/link

已登录的买家绑定微信：跳转到微信扫码页（15 分钟内没登录过先去重新登录）

响应：无内容。

## 账户资料

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/account/avatar-uploads` | 头像上传：签发预签名 PUT（JPEG / PNG / WebP，≤ 2MB，15 分钟有效）；上传后把 key 作为 avatarUrl 提交 PUT /account/profile；类型不支持 415 USER_AVATAR_TYPE_UNSUPPORTED，超限 413 USER_AVATAR_TOO_LARGE |
| POST | `/account/close` | 注销账户：提交已验证的删除请求并登出（15 分钟内登录过；有未完结订单或售后 422 USER_CLOSURE_BLOCKED）；幂等键 requestId |
| GET | `/account/closure-check` | 注销前检查：未完结订单 / 售后、是否需要重新登录 |
| GET | `/account/profile` | 我的资料 |
| PUT | `/account/profile` | 修改资料（昵称 1–50 字符，去首尾空白；avatarUrl 传头像上传得到的 key，不传不变，空串或 null 清空，只改头像可不传昵称；与当前值相同不写库）；不合规 400 USER_PROFILE_INVALID |

### POST /account/avatar-uploads

头像上传：签发预签名 PUT（JPEG / PNG / WebP，≤ 2MB，15 分钟有效）；上传后把 key 作为 avatarUrl 提交 PUT /account/profile；类型不支持 415 USER_AVATAR_TYPE_UNSUPPORTED，超限 413 USER_AVATAR_TOO_LARGE

请求体：

```ts
{
  contentLength?: number
  contentType?: string
}
```

响应：

```ts
{
  expiresAt?: string（ISO-8601 时间）
  headers?: { [key: string]: string }
  key?: string
  uploadUrl?: string
}
```

### POST /account/close

注销账户：提交已验证的删除请求并登出（15 分钟内登录过；有未完结订单或售后 422 USER_CLOSURE_BLOCKED）；幂等键 requestId

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  confirm?: boolean
  jurisdiction?: string
  requestId?: string
}
```

响应：

```ts
{
  dueAt?: string（ISO-8601 时间）
  requestNo?: string
  status?: string
}
```

### GET /account/closure-check

注销前检查：未完结订单 / 售后、是否需要重新登录

响应：

```ts
{
  blockers?: string[]
  canClose?: boolean
  reauthRequired?: boolean
}
```

### GET /account/profile

我的资料

响应：

```ts
{
  avatarUrl?: string
  email?: string
  nickname?: string
  phoneMasked?: string
  userId?: string
}
```

### PUT /account/profile

修改资料（昵称 1–50 字符，去首尾空白；avatarUrl 传头像上传得到的 key，不传不变，空串或 null 清空，只改头像可不传昵称；与当前值相同不写库）；不合规 400 USER_PROFILE_INVALID

请求体：

```ts
{
  avatarUrl?: string
  nickname?: string
}
```

响应：

```ts
{
  avatarUrl?: string
  email?: string
  nickname?: string
  phoneMasked?: string
  userId?: string
}
```

## 收货地址

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/addresses` | 地址列表（默认地址在前） |
| POST | `/addresses` | 新增地址（最多 20 个；第一个自动设为默认） |
| POST | `/addresses/verify` | 校验地址并返回标准化建议；渠道不可用时 skipped = true |
| DELETE | `/addresses/{addressId}` | 删除地址；删除默认地址时最近编辑的地址成为默认 |
| PUT | `/addresses/{addressId}` | 编辑地址（version 乐观锁） |

### GET /addresses

地址列表（默认地址在前）

响应：

```ts
{
  address?: {
    city?: string
    country?: string
    district?: string
    latitude?: string
    line1?: string
    line2?: string
    longitude?: string
    phone?: string
    postalCode?: string
    receiverName?: string
    region?: string
    regionCode?: string
  }
  id?: string
  isDefault?: boolean
  military?: boolean
  poBox?: boolean
  verified?: boolean
  version?: number
}[]
```

### POST /addresses

新增地址（最多 20 个；第一个自动设为默认）

请求体：

```ts
{
  address?: {
    city?: string
    country?: string
    district?: string
    latitude?: string
    line1?: string
    line2?: string
    longitude?: string
    phone?: string
    postalCode?: string
    receiverName?: string
    region?: string
    regionCode?: string
  }
  isDefault?: boolean
  verified?: boolean
  version?: number
}
```

响应：

```ts
{
  address?: {
    city?: string
    country?: string
    district?: string
    latitude?: string
    line1?: string
    line2?: string
    longitude?: string
    phone?: string
    postalCode?: string
    receiverName?: string
    region?: string
    regionCode?: string
  }
  id?: string
  isDefault?: boolean
  military?: boolean
  poBox?: boolean
  verified?: boolean
  version?: number
}
```

### POST /addresses/verify

校验地址并返回标准化建议；渠道不可用时 skipped = true

请求体：

```ts
{
  city?: string
  country?: string
  district?: string
  latitude?: string
  line1?: string
  line2?: string
  longitude?: string
  phone?: string
  postalCode?: string
  receiverName?: string
  region?: string
  regionCode?: string
}
```

响应：

```ts
{
  deliverable?: boolean
  messages?: string[]
  military?: boolean
  poBox?: boolean
  residential?: boolean
  skipped?: boolean
  suggested?: {
    city?: string
    country?: string
    district?: string
    latitude?: string
    line1?: string
    line2?: string
    longitude?: string
    phone?: string
    postalCode?: string
    receiverName?: string
    region?: string
    regionCode?: string
  }
}
```

### DELETE /addresses/{addressId}

删除地址；删除默认地址时最近编辑的地址成为默认

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `addressId` | 路径 | string | 是 |  |

响应：无内容。

### PUT /addresses/{addressId}

编辑地址（version 乐观锁）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `addressId` | 路径 | string | 是 |  |

请求体：

```ts
{
  address?: {
    city?: string
    country?: string
    district?: string
    latitude?: string
    line1?: string
    line2?: string
    longitude?: string
    phone?: string
    postalCode?: string
    receiverName?: string
    region?: string
    regionCode?: string
  }
  isDefault?: boolean
  verified?: boolean
  version?: number
}
```

响应：

```ts
{
  address?: {
    city?: string
    country?: string
    district?: string
    latitude?: string
    line1?: string
    line2?: string
    longitude?: string
    phone?: string
    postalCode?: string
    receiverName?: string
    region?: string
    regionCode?: string
  }
  id?: string
  isDefault?: boolean
  military?: boolean
  poBox?: boolean
  verified?: boolean
  version?: number
}
```

## 行政区划

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/geo/regions` | 下级行政区划（parent 为空取省级） |

### GET /geo/regions

下级行政区划（parent 为空取省级）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `parent` | 查询 | string | 否 |  |

响应：

```ts
{
  code?: string
  leaf?: boolean
  level?: number
  name?: string
}[]
```

## 首页、类目与搜索

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/catalog/categories` | 前台类目树 |
| GET | `/catalog/feeds/{name}` | Google Merchant Center 商品 feed（买家站 /feeds/{name} 回源） |
| GET | `/catalog/home` | 首页楼层（已发布且在生效时间内；商品楼层已解析为卡片） |
| GET | `/catalog/product-cards` | 按 id 取商品卡片（最多 50 个，顺序与入参一致，不存在的不返回） |
| GET | `/catalog/search` | 搜索与类目列表（按款折叠） |
| GET | `/catalog/search/click` | 搜索结果点击计数 |
| GET | `/catalog/search/hot` | 热搜词（运营配置 + 统计合成） |
| GET | `/catalog/search/suggest` | 搜索联想词 |
| GET | `/catalog/sitemaps/{name}` | sitemap 文件（买家站 /sitemap.xml 与 /sitemap-{name}.xml 回源） |

### GET /catalog/categories

前台类目树

响应：

```ts
{
  children?: CategoryNode（同上，递归）[]
  id?: string
  image?: string
  name?: string
  parentId?: string
  slug?: string
}[]
```

### GET /catalog/feeds/{name}

Google Merchant Center 商品 feed（买家站 /feeds/{name} 回源）

name 只接受 google-merchant.xml；文件由 worker 定期生成写入对象存储。开关 search.merchant-feed 关闭或尚未生成时 404。

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `name` | 路径 | string | 是 |  |

响应：

```ts
string
```

### GET /catalog/home

首页楼层（已发布且在生效时间内；商品楼层已解析为卡片）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `page` | 查询 | string，缺省 "HOME" | 否 |  |

响应：

```ts
{
  floors?: {
    banners?: {
      alt?: string
      image?: string
      link?: string
    }[]
    categories?: {
      id?: string
      image?: string
      name?: string
      slug?: string
    }[]
    id?: string
    items?: {
      brandName?: string
      familyId?: string
      fulfillmentTypes?: string[]
      hasInstallService?: boolean
      inStock?: boolean
      lowestOfferId?: string
      mainImage?: string
      minPrice?: {
        amount?: string
        currency?: string
      }
      minStrikePrice?: {
        amount?: string
        currency?: string
      }
      offerCount?: number
      priceHidden?: boolean
      productId?: string
      slug?: string
      tags?: string[]
      title?: string
      variantCount?: number
    }[]
    title?: string
    type?: "BANNER" | "CATEGORY_ENTRY" | "PRODUCT_LIST" | "RECENTLY_VIEWED" | "COUPON_ENTRY" | "ANNOUNCEMENT" | "HERO"
  }[]
  hero?: {
    body?: string
    ctaLabel?: string
    ctaLink?: string
    eyebrow?: string
    titleLine1?: string
    titleLine2?: string
  }
  page?: string
}
```

### GET /catalog/product-cards

按 id 取商品卡片（最多 50 个，顺序与入参一致，不存在的不返回）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `productIds` | 查询 | string | 是 |  |

响应：

```ts
{
  items?: {
    available?: boolean
    brandName?: string
    mainImage?: string
    offerId?: string
    outOfStock?: boolean
    price?: {
      amount?: string
      currency?: string
    }
    priceHidden?: boolean
    productId?: string
    strikePrice?: {
      amount?: string
      currency?: string
    }
    title?: string
    url?: string
  }[]
}
```

### GET /catalog/search

搜索与类目列表（按款折叠）

attr 形如 attrId:valueId，可重复；同一属性多个值为“或”，不同属性为“且”。tag 为标签 code，可重复，多个为“且”，只接受买家可见的标签。promotion 为活动 id（购物车凑单提示 “Shop qualifying items”）：只返回该活动适用范围内的商品，活动未生效或不存在时返回空结果且 promotion 为空。coupon 为券模板 id（券详情页“适用商品”）：只返回该券适用范围内的商品，券模板未启用或不存在时返回空结果且 coupon 为空；promotion 与 coupon 不能同时传。page × size ≤ 1000，size ≤ 48。

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `q` | 查询 | string | 否 |  |
| `categoryId` | 查询 | string | 否 |  |
| `brand` | 查询 | string[] | 否 |  |
| `minPrice` | 查询 | number | 否 |  |
| `maxPrice` | 查询 | number | 否 |  |
| `attr` | 查询 | string[] | 否 |  |
| `inStock` | 查询 | boolean | 否 |  |
| `fulfillmentType` | 查询 | string | 否 |  |
| `deliveryBy` | 查询 | string | 否 |  |
| `sort` | 查询 | string | 否 |  |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 24 | 否 |  |
| `tag` | 查询 | string[] | 否 |  |
| `promotion` | 查询 | string | 否 |  |
| `coupon` | 查询 | string | 否 |  |

响应：

```ts
{
  coupon?: {
    id?: string
    label?: string
  }
  degraded?: boolean
  didYouMean?: string
  facets?: {
    buckets?: {
      count?: number
      label?: string
      value?: string
    }[]
    key?: string
    name?: string
  }[]
  items?: {
    brandName?: string
    familyId?: string
    fulfillmentTypes?: string[]
    hasInstallService?: boolean
    inStock?: boolean
    lowestOfferId?: string
    mainImage?: string
    minPrice?: {
      amount?: string
      currency?: string
    }
    minStrikePrice?: {
      amount?: string
      currency?: string
    }
    offerCount?: number
    priceHidden?: boolean
    productId?: string
    slug?: string
    tags?: string[]
    title?: string
    variantCount?: number
  }[]
  page?: number
  promotion?: {
    id?: string
    label?: string
  }
  redirectUrl?: string
  relaxedQuery?: boolean
  size?: number
  total?: number
}
```

### GET /catalog/search/click

搜索结果点击计数

只累加按天汇总的 click_count，不关联买家、不读会话；用 GET 是因为页面跳转时要用 keepalive 发出且不需要 CSRF 令牌。

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `q` | 查询 | string | 是 |  |

响应：无内容。

### GET /catalog/search/hot

热搜词（运营配置 + 统计合成）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `limit` | 查询 | number，缺省 10 | 否 |  |

响应：

```ts
string[]
```

### GET /catalog/search/suggest

搜索联想词

词源：运营干预词、热搜词、类目名、商品标题与品牌。OpenSearch 不可用时返回空列表，不报错。limit 上限 10。

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `q` | 查询 | string | 是 |  |
| `limit` | 查询 | number，缺省 8 | 否 |  |

响应：

```ts
{
  items?: {
    targetCategoryId?: string
    targetCategoryName?: string
    text?: string
  }[]
}
```

### GET /catalog/sitemaps/{name}

sitemap 文件（买家站 /sitemap.xml 与 /sitemap-{name}.xml 回源）

name 为 index、categories、pages 或 products-N；文件由 worker 定期生成写入对象存储。

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `name` | 路径 | string | 是 |  |

响应：

```ts
string
```

## 商品详情

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/offers/shipping-estimate` | 中国站按收货省或市试算运费与预计送达（regionCode 省级或市级；items 为 offerId:数量，可重复，最多 50 项；不锁库存，以结算页为准） |
| GET | `/offers/{offerId}/delivery-estimate` | 详情页按邮编预计送达（选仓预演 + 履约时效，不锁库存）；不可配送时 deliverable = false 并给原因 |
| GET | `/offers/{offerId}/price-estimate` | 详情页预估到手价（DISPLAY 计价；游客 60 秒缓存；以结算页为准）；无有效价时 204 |
| GET | `/offers/{offerId}/subtotal-estimate` | 购买区小计（CART 计价：商品金额与优惠后小计，不含运费与税；以结算页为准） |
| GET | `/product-families/{familyId}` | 商品详情：产品 + offers + 有效价 + 可售 + 店铺名 + 同款变体；v 为空或不属于该款时取默认变体 |
| GET | `/product-families/{familyId}/route` | 详情页路由判定（slug、变体参数、状态），不含价格与库存；供买家端 301 / 410 / 404 判定 |
| GET | `/sellers/{sellerId}/license` | 查看第三方商家的营业执照：跳转到图片或 PDF |

### GET /offers/shipping-estimate

中国站按收货省或市试算运费与预计送达（regionCode 省级或市级；items 为 offerId:数量，可重复，最多 50 项；不锁库存，以结算页为准）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `regionCode` | 查询 | string | 是 |  |
| `items` | 查询 | string[] | 是 |  |

响应：

```ts
{
  beforeCutoff?: boolean
  carrierCode?: string
  deliverable?: boolean
  earliest?: string（日期）
  freight?: { [key: string]: any }
  latest?: string（日期）
  reason?: string
  reasonCode?: string
  shippable?: boolean
}
```

### GET /offers/{offerId}/delivery-estimate

详情页按邮编预计送达（选仓预演 + 履约时效，不锁库存）；不可配送时 deliverable = false 并给原因

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `offerId` | 路径 | string | 是 |  |
| `zip` | 查询 | string | 是 |  |
| `quantity` | 查询 | string | 否 |  |

响应：

```ts
{
  beforeCutoff?: boolean
  deliverable?: boolean
  earliest?: string（日期）
  latest?: string（日期）
  offerId?: string
  reason?: string
  reasonCode?: string
  shippable?: boolean
}
```

### GET /offers/{offerId}/price-estimate

详情页预估到手价（DISPLAY 计价；游客 60 秒缓存；以结算页为准）；无有效价时 204

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `offerId` | 路径 | string | 是 |  |

响应：

```ts
{
  couponClaimRequired?: boolean
  couponTemplateId?: string
  effectivePrice?: { [key: string]: any }
  estimatedFinalPrice?: { [key: string]: any }
  hasDiscount?: boolean
  offerId?: string
  promotionTags?: string[]
  regularPrice?: { [key: string]: any }
}
```

### GET /offers/{offerId}/subtotal-estimate

购买区小计（CART 计价：商品金额与优惠后小计，不含运费与税；以结算页为准）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `offerId` | 路径 | string | 是 |  |
| `quantity` | 查询 | string | 否 |  |

响应：

```ts
{
  estimatedSubtotal?: { [key: string]: any }
  itemAmount?: { [key: string]: any }
  offerId?: string
  quantity?: number
}
```

### GET /product-families/{familyId}

商品详情：产品 + offers + 有效价 + 可售 + 店铺名 + 同款变体；v 为空或不属于该款时取默认变体

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `familyId` | 路径 | string | 是 |  |
| `v` | 查询 | string | 否 |  |

响应：

```ts
{
  attrs?: {
    code?: string
    name?: string
    number?: string
    unit?: string
    values?: string[]
  }[]
  availability?: string
  brandName?: string
  breadcrumbs?: {
    id?: string
    name?: string
    slug?: string
  }[]
  bulletPoints?: string[]
  canonicalUrl?: string
  detailHtml?: string
  familyId?: string
  familySlug?: string
  gtin?: string
  inTheBox?: string[]
  mainImage?: string
  media?: {
    altText?: string
    mediaType?: string
    url?: string
  }[]
  modelNumber?: string
  offers?: {
    attrChoices?: {
      code?: string
      label?: string
      required?: boolean
      values?: {
        label?: string
        value?: string
      }[]
    }[]
    condition?: string
    fulfillmentType?: "PHYSICAL" | "VOUCHER" | "CREDENTIAL" | "SERVICE_APPOINTMENT"
    handlingDays?: number
    inStock?: boolean
    offerId?: string
    pickupOnly?: boolean
    price?: {
      priceVersion?: string
      regularPrice?: {
        amount?: string
        currency?: string
      }
      saleEndsAt?: string（ISO-8601 时间）
      source?: string
      strikePrice?: {
        amount?: string
        currency?: string
      }
      strikeType?: string
      unitPrice?: {
        amount?: string
        currency?: string
      }
    }
    priceHidden?: boolean
    purchasable?: boolean
    returnPolicy?: {
      buyerPaysReturnShipping?: boolean
      exemptReason?: "CUSTOM_MADE" | "PERISHABLE" | "DIGITAL" | "PERIODICAL"
      qualityHours?: number
      returnDays?: number
      returnable?: boolean
    }
    selfOperated?: boolean
    seller?: {
      address?: string
      email?: string
      homeAddress?: boolean
      legalName?: string
      licenseUrl?: any
      phone?: string
      registrationNo?: any
      shopName?: string
    }
    sellerId?: string
    shopId?: string
    shopName?: string
    virtualTerms?: { [key: string]: any }
    warranty?: {
      coverage?: string
      durationDays?: number
      name?: string
    }
  }[]
  productId?: string
  productType?: string
  prop65?: {
    chemicals?: string[]
    warningType?: string
  }
  siblings?: {
    onSale?: boolean
    productId?: string
    sellable?: boolean
    status?: string
    title?: string
    url?: string
    variantAttrs?: {
      attrId?: string
      value?: string
      valueId?: string
    }[]
  }[]
  similar?: {
    brandName?: string
    familyId?: string
    mainImage?: string
    minPrice?: {
      amount?: string
      currency?: string
    }
    minStrikePrice?: {
      amount?: string
      currency?: string
    }
    priceHidden?: boolean
    productId?: string
    title?: string
    url?: string
  }[]
  slug?: string
  status?: string
  testProduct?: boolean
  title?: string
  url?: string
  variantAttrs?: {
    attrId?: string
    value?: string
    valueId?: string
  }[]
  variantDimensions?: {
    attrId?: string
    name?: string
  }[]
}
```

### GET /product-families/{familyId}/route

详情页路由判定（slug、变体参数、状态），不含价格与库存；供买家端 301 / 410 / 404 判定

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `familyId` | 路径 | string | 是 |  |
| `v` | 查询 | string | 否 |  |

响应：

```ts
{
  canonicalUrl?: string
  familyId?: string
  familySlug?: string
  productId?: string
  requestedMatched?: boolean
  status?: string
  testProduct?: boolean
  url?: string
}
```

### GET /sellers/{sellerId}/license

查看第三方商家的营业执照：跳转到图片或 PDF

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `sellerId` | 路径 | number | 是 |  |

响应：无内容。

## 商品附加服务

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/offers/{offerId}/services` | 商品可选服务（带 zip 校验覆盖） |

### GET /offers/{offerId}/services

商品可选服务（带 zip 校验覆盖）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `offerId` | 路径 | number | 是 |  |
| `zip` | 查询 | string | 否 |  |

响应：

```ts
{
  completedServiceRefund?: string
  covered?: boolean
  excludes?: string[]
  exclusiveGroup?: string
  includes?: string[]
  kind?: string
  mode?: string
  requiresOnSite?: boolean
  requiresSlot?: boolean
  serviceOfferId?: string
  title?: string
  unitPrice?: {
    amount?: string
    currency?: string
  }
}[]
```

## 购物车

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/cart` | 购物车（按店铺分组、失效行、合计）；游客没有令牌时返回空购物车 |
| POST | `/cart/actions` | 购物车操作列表（勾选、改数量、换规格、删除、清理失效、留言等，同批原子；版本不一致按最新数据执行） |
| GET | `/cart/count` | 购物车角标（件数：各行数量合计） |
| POST | `/cart/items` | 加入购物车（同 offer 合并数量；超可售量或限购按上限加入并提示；Idempotency-Key 防重试重复加量） |
| GET | `/cart/lines/{lineKey}/spec-options` | 换规格候选：同款其他规格的价格、库存与可选状态 |
| GET | `/purchase-limits` | 限购展示：每人限购与还可买数量（详情页与购物车） |

### GET /cart

购物车（按店铺分组、失效行、合计）；游客没有令牌时返回空购物车

响应：

```ts
{
  components?: { [key: string]: {
    actions?: {
      disabledReason?: string
      enabled?: boolean
      fixedParams?: { [key: string]: any }
      inputParams?: { [key: string]: {
        max?: any
        min?: any
        options?: any[]
        required?: boolean
        valueType?: string
      } }
      type?: string
    }[]
    data?: { [key: string]: any }
    hash?: string
    id?: string
    type?: string
  } }
  hierarchy?: {
    children?: { [key: string]: string[] }
    root?: string
  }
  messages?: {
    code?: string
    componentId?: string
    level?: string
    text?: string
  }[]
  pageCode?: string
  requestSeq?: number
  sid?: string
  version?: number
}
```

### POST /cart/actions

购物车操作列表（勾选、改数量、换规格、删除、清理失效、留言等，同批原子；版本不一致按最新数据执行）

请求体：

```ts
{
  actions?: {
    addressId?: string
    code?: string
    contactName?: string
    contactPhone?: string
    couponId?: string
    extAttrs?: { [key: string]: string }
    giftOfferIds?: string[]
    groupKey?: string
    lineKey?: string
    lineKeys?: string[]
    method?: string
    mode?: string
    newOfferId?: string
    path?: string
    promotionId?: string
    quantity?: string
    selected?: boolean
    sellerId?: string
    serviceLineKey?: string
    serviceOfferId?: string
    serviceOfferIds?: string[]
    slotId?: string
    storeId?: string
    type?: string
    value?: string
  }[]
  expectVersion?: number
  requestSeq?: number
}
```

响应：

```ts
{
  components?: { [key: string]: {
    actions?: {
      disabledReason?: string
      enabled?: boolean
      fixedParams?: { [key: string]: any }
      inputParams?: { [key: string]: {
        max?: any
        min?: any
        options?: any[]
        required?: boolean
        valueType?: string
      } }
      type?: string
    }[]
    data?: { [key: string]: any }
    hash?: string
    id?: string
    type?: string
  } }
  hierarchy?: {
    children?: { [key: string]: string[] }
    root?: string
  }
  messages?: {
    code?: string
    componentId?: string
    level?: string
    text?: string
  }[]
  pageCode?: string
  requestSeq?: number
  sid?: string
  version?: number
}
```

### GET /cart/count

购物车角标（件数：各行数量合计）

响应：

```ts
{
  count?: number
}
```

### POST /cart/items

加入购物车（同 offer 合并数量；超可售量或限购按上限加入并提示；Idempotency-Key 防重试重复加量）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  extAttrs?: { [key: string]: string }
  offerId?: string
  quantity?: string
  serviceOfferIds?: string[]
}
```

响应：

```ts
{
  components?: { [key: string]: {
    actions?: {
      disabledReason?: string
      enabled?: boolean
      fixedParams?: { [key: string]: any }
      inputParams?: { [key: string]: {
        max?: any
        min?: any
        options?: any[]
        required?: boolean
        valueType?: string
      } }
      type?: string
    }[]
    data?: { [key: string]: any }
    hash?: string
    id?: string
    type?: string
  } }
  hierarchy?: {
    children?: { [key: string]: string[] }
    root?: string
  }
  messages?: {
    code?: string
    componentId?: string
    level?: string
    text?: string
  }[]
  pageCode?: string
  requestSeq?: number
  sid?: string
  version?: number
}
```

### GET /cart/lines/{lineKey}/spec-options

换规格候选：同款其他规格的价格、库存与可选状态

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `lineKey` | 路径 | string | 是 |  |

响应：

```ts
{
  lineKey?: string
  options?: {
    effectivePrice?: { [key: string]: any }
    inStock?: boolean
    maxPurchasable?: string
    offerId?: string
    saleAttrs?: string[]
    selectable?: boolean
    unselectableReason?: string
  }[]
  productFamilyId?: string
}
```

### GET /purchase-limits

限购展示：每人限购与还可买数量（详情页与购物车）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `offerIds` | 查询 | string[] | 是 |  |

响应：

```ts
{
  offerId?: string
  perBuyerMax?: string
  perOrderMax?: string
  remaining?: string
}[]
```

## 结算与提交订单

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/checkout/sessions` | 创建结算会话（FROM_CART 带勾选的购物车行，BUY_NOW 带商品与数量）并首算 |
| GET | `/checkout/sessions/{sid}` | 刷新结算页：按会话输入与最新价格、库存重算（过期 CHECKOUT_SESSION_EXPIRED，details.source） |
| POST | `/checkout/sessions/{sid}/actions` | 结算页操作列表（同批原子；版本不一致 CHECKOUT_VERSION_CONFLICT，details.latest 为最新组件树） |
| POST | `/checkout/sessions/{sid}/paypal-order` | PayPal 按钮：按当前 submitToken 的应付金额建 PayPal 订单（落单前；同一 token 幂等） |
| POST | `/checkout/sessions/{sid}/submit` | 提交订单并付款（幂等键 submitToken；价格变化 TRADE_PRICE_CHANGED，details.latest 为最新组件树） |
| GET | `/checkout/submit-results/{submitToken}` | 提交超时后轮询：PROCESSING / CREATED / ABORTED |

### POST /checkout/sessions

创建结算会话（FROM_CART 带勾选的购物车行，BUY_NOW 带商品与数量）并首算

请求体：

```ts
{
  addressId?: string
  buyNowLines?: {
    offerId?: string
    quantity?: string
    serviceOfferIds?: string[]
  }[]
  cartItemIds?: string[]
  reorderNo?: string
  source?: string
}
```

响应：

```ts
{
  components?: { [key: string]: {
    actions?: {
      disabledReason?: string
      enabled?: boolean
      fixedParams?: { [key: string]: any }
      inputParams?: { [key: string]: {
        max?: any
        min?: any
        options?: any[]
        required?: boolean
        valueType?: string
      } }
      type?: string
    }[]
    data?: { [key: string]: any }
    hash?: string
    id?: string
    type?: string
  } }
  hierarchy?: {
    children?: { [key: string]: string[] }
    root?: string
  }
  messages?: {
    code?: string
    componentId?: string
    level?: string
    text?: string
  }[]
  pageCode?: string
  requestSeq?: number
  sid?: string
  version?: number
}
```

### GET /checkout/sessions/{sid}

刷新结算页：按会话输入与最新价格、库存重算（过期 CHECKOUT_SESSION_EXPIRED，details.source）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `sid` | 路径 | string | 是 |  |

响应：

```ts
{
  components?: { [key: string]: {
    actions?: {
      disabledReason?: string
      enabled?: boolean
      fixedParams?: { [key: string]: any }
      inputParams?: { [key: string]: {
        max?: any
        min?: any
        options?: any[]
        required?: boolean
        valueType?: string
      } }
      type?: string
    }[]
    data?: { [key: string]: any }
    hash?: string
    id?: string
    type?: string
  } }
  hierarchy?: {
    children?: { [key: string]: string[] }
    root?: string
  }
  messages?: {
    code?: string
    componentId?: string
    level?: string
    text?: string
  }[]
  pageCode?: string
  requestSeq?: number
  sid?: string
  version?: number
}
```

### POST /checkout/sessions/{sid}/actions

结算页操作列表（同批原子；版本不一致 CHECKOUT_VERSION_CONFLICT，details.latest 为最新组件树）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `sid` | 路径 | string | 是 |  |

请求体：

```ts
{
  actions?: {
    addressId?: string
    code?: string
    contactName?: string
    contactPhone?: string
    couponId?: string
    extAttrs?: { [key: string]: string }
    giftOfferIds?: string[]
    groupKey?: string
    lineKey?: string
    lineKeys?: string[]
    method?: string
    mode?: string
    newOfferId?: string
    path?: string
    promotionId?: string
    quantity?: string
    selected?: boolean
    sellerId?: string
    serviceLineKey?: string
    serviceOfferId?: string
    serviceOfferIds?: string[]
    slotId?: string
    storeId?: string
    type?: string
    value?: string
  }[]
  expectVersion?: number
  requestSeq?: number
}
```

响应：

```ts
{
  components?: { [key: string]: {
    actions?: {
      disabledReason?: string
      enabled?: boolean
      fixedParams?: { [key: string]: any }
      inputParams?: { [key: string]: {
        max?: any
        min?: any
        options?: any[]
        required?: boolean
        valueType?: string
      } }
      type?: string
    }[]
    data?: { [key: string]: any }
    hash?: string
    id?: string
    type?: string
  } }
  hierarchy?: {
    children?: { [key: string]: string[] }
    root?: string
  }
  messages?: {
    code?: string
    componentId?: string
    level?: string
    text?: string
  }[]
  pageCode?: string
  requestSeq?: number
  sid?: string
  version?: number
}
```

### POST /checkout/sessions/{sid}/paypal-order

PayPal 按钮：按当前 submitToken 的应付金额建 PayPal 订单（落单前；同一 token 幂等）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `sid` | 路径 | string | 是 |  |

请求体：

```ts
{
  submitToken?: string
}
```

响应：

```ts
{
  amount?: {
    amount?: string
    currency?: string
  }
  approveUrl?: string
  orderId?: string
  provider?: string
}
```

### POST /checkout/sessions/{sid}/submit

提交订单并付款（幂等键 submitToken；价格变化 TRADE_PRICE_CHANGED，details.latest 为最新组件树）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `sid` | 路径 | string | 是 |  |

请求体：

```ts
{
  acceptedTermsVersions?: string[]
  captchaToken?: string
  expectVersion?: number
  expectedPayAmount?: {
    amount?: string
    currency?: string
  }
  groupSaleCode?: string
  marketingSmsOptIn?: boolean
  paymentMethod?: {
    confirmationRef?: string
    methodType?: string
    savePaymentMethod?: boolean
    savedMethodId?: string
  }
  submitToken?: string
}
```

响应：

```ts
{
  failReason?: string
  nextAction?: {
    type?: string
    value?: string
  }
  nextActionClientSecret?: string
  orderNos?: string[]
  parentOrderNo?: string
  payAmount?: {
    amount?: string
    currency?: string
  }
  payDeadline?: string（ISO-8601 时间）
  payNo?: string
  paymentStatus?: string
}
```

### GET /checkout/submit-results/{submitToken}

提交超时后轮询：PROCESSING / CREATED / ABORTED

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `submitToken` | 路径 | string | 是 |  |

响应：

```ts
{
  abortReason?: string
  order?: {
    failReason?: string
    nextAction?: {
      type?: string
      value?: string
    }
    nextActionClientSecret?: string
    orderNos?: string[]
    parentOrderNo?: string
    payAmount?: {
      amount?: string
      currency?: string
    }
    payDeadline?: string（ISO-8601 时间）
    payNo?: string
    paymentStatus?: string
  }
  parentOrderNo?: string
  status?: string
}
```

## 支付方式

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/payment-methods` | 已保存的支付方式（默认在前，过期的不列） |
| GET | `/payment-methods/options` | 收银台可用的支付方式（按应付金额与渠道路由；结算页传 checkout 会话、待付款订单传 parentOrderNo，用来排除入驻商家收不了款的方式；PayPal 带 JS SDK 的 clientId 与环境） |
| DELETE | `/payment-methods/{id}` | 删除（先在支付渠道解除关联；被订阅使用时 PAY_METHOD_IN_USE） |
| POST | `/payment-methods/{id}/default` | 设为默认 |

### GET /payment-methods

已保存的支付方式（默认在前，过期的不列）

响应：

```ts
{
  brand?: string
  expMonth?: number
  expYear?: number
  id?: string
  isDefault?: boolean
  last4?: string
  method?: string
  usedBySubscription?: boolean
}[]
```

### GET /payment-methods/options

收银台可用的支付方式（按应付金额与渠道路由；结算页传 checkout 会话、待付款订单传 parentOrderNo，用来排除入驻商家收不了款的方式；PayPal 带 JS SDK 的 clientId 与环境）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `amount` | 查询 | string | 否 |  |
| `checkout` | 查询 | string | 否 |  |
| `parentOrderNo` | 查询 | string | 否 |  |

响应：

```ts
{
  clientConfig?: { [key: string]: string }
  method?: string
  provider?: string
}[]
```

### DELETE /payment-methods/{id}

删除（先在支付渠道解除关联；被订阅使用时 PAY_METHOD_IN_USE）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `id` | 路径 | string | 是 |  |

响应：无内容。

### POST /payment-methods/{id}/default

设为默认

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `id` | 路径 | string | 是 |  |

响应：无内容。

## 订单

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/orders` | 订单列表（子单卡片，按创建时间倒序；前端按父单合并为一张订单卡片） |
| GET | `/orders/by-payment/{txnNo}` | 按支付流水号取本人的订单（cn-#124）：微信“小程序购物订单”打开小程序时只带商户订单号，用它换成父单号与子单号再打开详情；查不到、不属于本人或已全部删除 TRADE_ORDER_NOT_FOUND |
| GET | `/orders/counts` | 各页签的订单数量（子单数，判定与订单列表页签相同；个人中心角标与小程序订单页签，cn-#56） |
| POST | `/orders/parents/{parentOrderNo}/address-change` | 付款后改收货地址（Idempotency-Key 幂等；版本冲突 TRADE_ADDRESS_VERSION_CONFLICT；差额退款结果异步） |
| GET | `/orders/parents/{parentOrderNo}/address-change/preview` | 付款后改收货地址试算（父单维度：是否可改、按子单运费与税差额、应退差额、新的预计送达） |
| POST | `/orders/parents/{parentOrderNo}/delete` | 删除整张订单卡片（按父单）：一次删掉该父单下全部能删的子单，规则同按子单删除；还不能删的（未完成、售后或拒付处理中）保留，在 remainingOrderNos 返回。一个都不能删时 TRADE_ACTION_NOT_ALLOWED；重复删除返回成功；不属于本人 TRADE_ORDER_NOT_FOUND（iteration-5 #1057） |
| POST | `/orders/parents/{parentOrderNo}/pay` | 重新支付待支付父单（不延长付款时限）；Idempotency-Key 复用支付尝试 |
| GET | `/orders/parents/{parentOrderNo}/payment-result` | 支付结果（按父单）：SUCCEEDED / PROCESSING / FAILED / CLOSED，附各子单详情；sync=true 时对微信支付等待买家操作的尝试先向渠道查一次（cn-#31） |
| POST | `/orders/parents/{parentOrderNo}/paypal-order` | 重新支付选 PayPal：按父单应付金额建 PayPal 订单，买家批准后带订单号调 /pay（methodType = PAYPAL） |
| GET | `/orders/parents/{parentOrderNo}/receipt` | 收据（父单维度，付款后可用；按订单快照即时生成，含已退款；买家端渲染为可打印页，iteration-4 #335） |
| GET | `/orders/{orderNo}` | 订单详情（含可执行操作） |
| POST | `/orders/{orderNo}/cancel` | 取消订单：待支付按父单关闭全部子单（支付处理中 TRADE_PAYMENT_IN_PROGRESS）；已付款未出库的子单发起取消请求（冷静期内一键取消，之后申请取消，售后拦截后退款；已出库 TRADE_CANCEL_NOT_ALLOWED） |
| POST | `/orders/{orderNo}/confirm-receipt` | 确认收货（中国站，C4-1a，cn-#40）：已发货的子单由买家完成，返回最新详情；售后、退款或纠纷处理中 TRADE_ACTION_NOT_ALLOWED，已完成的直接返回。美国站没有这个动作（订单动作里不出现，调用 TRADE_ACTION_NOT_ALLOWED） |
| POST | `/orders/{orderNo}/delete` | 删除订单（按子单）：已完成或已取消的订单从买家侧隐藏，不能恢复，交易数据保留；重复删除返回成功。待付款、待发货、待收货，或售后、拒付处理中 TRADE_ACTION_NOT_ALLOWED；不属于本人 TRADE_ORDER_NOT_FOUND（iteration-5 #1057） |
| POST | `/orders/{orderNo}/rebuy` | 再次购买：把该订单仍在售的商品按当前价加入购物车（赠品与服务不加回）；加不进的商品返回标题（iteration-4 #335） |

### GET /orders

订单列表（子单卡片，按创建时间倒序；前端按父单合并为一张订单卡片）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `tab` | 查询 | string | 否 |  |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 20 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    actions?: {
      code?: string
      deadline?: string（ISO-8601 时间）
      enabled?: boolean
      reason?: string
    }[]
    bizCode?: string
    cancelRequested?: boolean
    createdAt?: string（ISO-8601 时间）
    lines?: {
      aftersaleStatus?: string
      discount?: {
        amount?: string
        currency?: string
      }
      extAttrs?: { [key: string]: string }
      image?: string
      itemAmount?: {
        amount?: string
        currency?: string
      }
      itemId?: string
      itemType?: string
      offerId?: string
      parentItemId?: string
      payAmount?: {
        amount?: string
        currency?: string
      }
      productId?: string
      quantity?: string
      refundedQuantity?: string
      saleAttrs?: string[]
      service?: {
        appointmentText?: string
        status?: string
        workOrderNo?: string
      }
      title?: string
      unitPrice?: {
        amount?: string
        currency?: string
      }
    }[]
    logistics?: {
      carrierName?: string
      latestAt?: string（ISO-8601 时间）
      latestStatus?: string
      latestText?: string
      packageCount?: number
      trackingNo?: string
    }
    orderNo?: string
    parentOrderCount?: number
    parentOrderNo?: string
    parentPayAmount?: {
      amount?: string
      currency?: string
    }
    payAmount?: {
      amount?: string
      currency?: string
    }
    status?: string
    statusText?: string
    subText?: string
  }[]
  page?: number
  size?: number
  total?: number
}
```

### GET /orders/by-payment/{txnNo}

按支付流水号取本人的订单（cn-#124）：微信“小程序购物订单”打开小程序时只带商户订单号，用它换成父单号与子单号再打开详情；查不到、不属于本人或已全部删除 TRADE_ORDER_NOT_FOUND

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `txnNo` | 路径 | string | 是 |  |

响应：

```ts
{
  orderNos?: string[]
  parentOrderNo?: string
}
```

### GET /orders/counts

各页签的订单数量（子单数，判定与订单列表页签相同；个人中心角标与小程序订单页签，cn-#56）

响应：

```ts
{
  aftersale?: number
  aftersaleInProgress?: number
  completed?: number
  shipped?: number
  toReview?: number
  waitPay?: number
  waitShip?: number
}
```

### POST /orders/parents/{parentOrderNo}/address-change

付款后改收货地址（Idempotency-Key 幂等；版本冲突 TRADE_ADDRESS_VERSION_CONFLICT；差额退款结果异步）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `parentOrderNo` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  addressId?: string
  challengeToken?: string
  expectedVersion?: number
}
```

响应：

```ts
{
  addressVersion?: number
  changeNo?: string
  refundAmount?: {
    amount?: string
    currency?: string
  }
  refundNo?: string
}
```

### GET /orders/parents/{parentOrderNo}/address-change/preview

付款后改收货地址试算（父单维度：是否可改、按子单运费与税差额、应退差额、新的预计送达）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `parentOrderNo` | 路径 | string | 是 |  |
| `addressId` | 查询 | string | 是 |  |

响应：

```ts
{
  addressVersion?: number
  diffs?: {
    freightDiff?: {
      amount?: string
      currency?: string
    }
    orderNo?: string
    taxDiff?: {
      amount?: string
      currency?: string
    }
  }[]
  modifiable?: boolean
  newLatestDelivery?: string
  reasonCode?: string
  refundAmount?: {
    amount?: string
    currency?: string
  }
  remainingChanges?: number
}
```

### POST /orders/parents/{parentOrderNo}/delete

删除整张订单卡片（按父单）：一次删掉该父单下全部能删的子单，规则同按子单删除；还不能删的（未完成、售后或拒付处理中）保留，在 remainingOrderNos 返回。一个都不能删时 TRADE_ACTION_NOT_ALLOWED；重复删除返回成功；不属于本人 TRADE_ORDER_NOT_FOUND（iteration-5 #1057）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `parentOrderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  deletedOrderNos?: string[]
  parentOrderNo?: string
  remainingOrderNos?: string[]
}
```

### POST /orders/parents/{parentOrderNo}/pay

重新支付待支付父单（不延长付款时限）；Idempotency-Key 复用支付尝试

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `parentOrderNo` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  captchaToken?: string
  paymentMethod?: {
    confirmationRef?: string
    methodType?: string
    savePaymentMethod?: boolean
    savedMethodId?: string
  }
}
```

响应：

```ts
{
  failReason?: string
  nextAction?: {
    type?: string
    value?: string
  }
  nextActionClientSecret?: string
  orderNos?: string[]
  parentOrderNo?: string
  payAmount?: {
    amount?: string
    currency?: string
  }
  payDeadline?: string（ISO-8601 时间）
  payNo?: string
  paymentStatus?: string
}
```

### GET /orders/parents/{parentOrderNo}/payment-result

支付结果（按父单）：SUCCEEDED / PROCESSING / FAILED / CLOSED，附各子单详情；sync=true 时对微信支付等待买家操作的尝试先向渠道查一次（cn-#31）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `parentOrderNo` | 路径 | string | 是 |  |
| `sync` | 查询 | boolean，缺省 false | 否 |  |

响应：

```ts
{
  failReason?: string
  orders?: {
    actions?: {
      code?: string
      deadline?: string（ISO-8601 时间）
      enabled?: boolean
      reason?: string
    }[]
    bizCode?: string
    closeReason?: string
    createdAt?: string（ISO-8601 时间）
    instant?: {
      canceling?: boolean
      delayed?: boolean
      distanceMeters?: number
      expectedReadyAt?: string（ISO-8601 时间）
      readyAt?: string（ISO-8601 时间）
      stage?: string
      storeName?: string
    }
    lines?: {
      aftersaleStatus?: string
      discount?: {
        amount?: string
        currency?: string
      }
      extAttrs?: { [key: string]: string }
      image?: string
      itemAmount?: {
        amount?: string
        currency?: string
      }
      itemId?: string
      itemType?: string
      offerId?: string
      parentItemId?: string
      payAmount?: {
        amount?: string
        currency?: string
      }
      productId?: string
      quantity?: string
      refundedQuantity?: string
      saleAttrs?: string[]
      service?: {
        appointmentText?: string
        status?: string
        workOrderNo?: string
      }
      title?: string
      unitPrice?: {
        amount?: string
        currency?: string
      }
    }[]
    orderNo?: string
    paidAt?: string（ISO-8601 时间）
    parentOrderCount?: number
    parentOrderNo?: string
    parentPayAmount?: {
      amount?: string
      currency?: string
    }
    payDeadline?: string（ISO-8601 时间）
    paymentMethodBrief?: string
    pickup?: {
      businessHours?: { [key: string]: string[] }
      cancelNeedsStoreCheck?: boolean
      cancelUntil?: string（ISO-8601 时间）
      cancelWaitingForStore?: boolean
      closedDates?: string[]
      closedUncollectedAt?: string（ISO-8601 时间）
      dueAmount?: string
      expectedReadyAt?: string（ISO-8601 时间）
      holdUntil?: string（ISO-8601 时间）
      note?: string
      packageCount?: number
      pickedUpAt?: string（ISO-8601 时间）
      pickupNo?: string
      readyAt?: string（ISO-8601 时间）
      refunding?: boolean
      selfService?: boolean
      staffedHours?: { [key: string]: string[] }
      status?: string
      storeAddress?: string
      storeName?: string
      storePhone?: string
      storePlace?: {
        latitude?: string
        longitude?: string
        photos?: string[]
      }
    }
    price?: {
      coupon?: {
        amount?: string
        currency?: string
      }
      freight?: {
        amount?: string
        currency?: string
      }
      itemAmount?: {
        amount?: string
        currency?: string
      }
      orderPromo?: {
        amount?: string
        currency?: string
      }
      payAmount?: {
        amount?: string
        currency?: string
      }
      regulatoryFee?: {
        amount?: string
        currency?: string
      }
      saved?: {
        amount?: string
        currency?: string
      }
      shippingDiscount?: {
        amount?: string
        currency?: string
      }
      tax?: {
        amount?: string
        currency?: string
      }
    }
    progress?: string
    receiver?: {
      city?: string
      country?: string
      district?: string
      line1?: string
      line2?: string
      name?: string
      phone?: string
      regionCode?: string
      state?: string
      zip?: string
    }
    refundedAmount?: {
      amount?: string
      currency?: string
    }
    returningToSender?: boolean
    selfOperated?: boolean
    status?: string
    statusText?: string
    subText?: string
    timeline?: {
      at?: string（ISO-8601 时间）
      label?: string
      text?: string
    }[]
  }[]
  parentOrderNo?: string
  payAmount?: {
    amount?: string
    currency?: string
  }
  payDeadline?: string（ISO-8601 时间）
  status?: string
}
```

### POST /orders/parents/{parentOrderNo}/paypal-order

重新支付选 PayPal：按父单应付金额建 PayPal 订单，买家批准后带订单号调 /pay（methodType = PAYPAL）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `parentOrderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  amount?: {
    amount?: string
    currency?: string
  }
  approveUrl?: string
  orderId?: string
  provider?: string
}
```

### GET /orders/parents/{parentOrderNo}/receipt

收据（父单维度，付款后可用；按订单快照即时生成，含已退款；买家端渲染为可打印页，iteration-4 #335）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `parentOrderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  giftOrder?: boolean
  orderedAt?: string（ISO-8601 时间）
  orders?: {
    lines?: {
      aftersaleStatus?: string
      discount?: {
        amount?: string
        currency?: string
      }
      extAttrs?: { [key: string]: string }
      image?: string
      itemAmount?: {
        amount?: string
        currency?: string
      }
      itemId?: string
      itemType?: string
      offerId?: string
      parentItemId?: string
      payAmount?: {
        amount?: string
        currency?: string
      }
      productId?: string
      quantity?: string
      refundedQuantity?: string
      saleAttrs?: string[]
      service?: {
        appointmentText?: string
        status?: string
        workOrderNo?: string
      }
      title?: string
      unitPrice?: {
        amount?: string
        currency?: string
      }
    }[]
    orderNo?: string
    price?: {
      coupon?: {
        amount?: string
        currency?: string
      }
      freight?: {
        amount?: string
        currency?: string
      }
      itemAmount?: {
        amount?: string
        currency?: string
      }
      orderPromo?: {
        amount?: string
        currency?: string
      }
      payAmount?: {
        amount?: string
        currency?: string
      }
      regulatoryFee?: {
        amount?: string
        currency?: string
      }
      saved?: {
        amount?: string
        currency?: string
      }
      shippingDiscount?: {
        amount?: string
        currency?: string
      }
      tax?: {
        amount?: string
        currency?: string
      }
    }
    refunded?: {
      amount?: string
      currency?: string
    }
    status?: string
  }[]
  paidAt?: string（ISO-8601 时间）
  parentOrderNo?: string
  paymentMethodBrief?: string
  receiptNo?: string
  refunded?: {
    amount?: string
    currency?: string
  }
  revision?: number
  shipTo?: {
    city?: string
    country?: string
    district?: string
    line1?: string
    line2?: string
    name?: string
    phone?: string
    regionCode?: string
    state?: string
    zip?: string
  }
  totals?: {
    coupon?: {
      amount?: string
      currency?: string
    }
    freight?: {
      amount?: string
      currency?: string
    }
    itemAmount?: {
      amount?: string
      currency?: string
    }
    orderPromo?: {
      amount?: string
      currency?: string
    }
    payAmount?: {
      amount?: string
      currency?: string
    }
    regulatoryFee?: {
      amount?: string
      currency?: string
    }
    saved?: {
      amount?: string
      currency?: string
    }
    shippingDiscount?: {
      amount?: string
      currency?: string
    }
    tax?: {
      amount?: string
      currency?: string
    }
  }
}
```

### GET /orders/{orderNo}

订单详情（含可执行操作）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  actions?: {
    code?: string
    deadline?: string（ISO-8601 时间）
    enabled?: boolean
    reason?: string
  }[]
  bizCode?: string
  closeReason?: string
  createdAt?: string（ISO-8601 时间）
  instant?: {
    canceling?: boolean
    delayed?: boolean
    distanceMeters?: number
    expectedReadyAt?: string（ISO-8601 时间）
    readyAt?: string（ISO-8601 时间）
    stage?: string
    storeName?: string
  }
  lines?: {
    aftersaleStatus?: string
    discount?: {
      amount?: string
      currency?: string
    }
    extAttrs?: { [key: string]: string }
    image?: string
    itemAmount?: {
      amount?: string
      currency?: string
    }
    itemId?: string
    itemType?: string
    offerId?: string
    parentItemId?: string
    payAmount?: {
      amount?: string
      currency?: string
    }
    productId?: string
    quantity?: string
    refundedQuantity?: string
    saleAttrs?: string[]
    service?: {
      appointmentText?: string
      status?: string
      workOrderNo?: string
    }
    title?: string
    unitPrice?: {
      amount?: string
      currency?: string
    }
  }[]
  orderNo?: string
  paidAt?: string（ISO-8601 时间）
  parentOrderCount?: number
  parentOrderNo?: string
  parentPayAmount?: {
    amount?: string
    currency?: string
  }
  payDeadline?: string（ISO-8601 时间）
  paymentMethodBrief?: string
  pickup?: {
    businessHours?: { [key: string]: string[] }
    cancelNeedsStoreCheck?: boolean
    cancelUntil?: string（ISO-8601 时间）
    cancelWaitingForStore?: boolean
    closedDates?: string[]
    closedUncollectedAt?: string（ISO-8601 时间）
    dueAmount?: string
    expectedReadyAt?: string（ISO-8601 时间）
    holdUntil?: string（ISO-8601 时间）
    note?: string
    packageCount?: number
    pickedUpAt?: string（ISO-8601 时间）
    pickupNo?: string
    readyAt?: string（ISO-8601 时间）
    refunding?: boolean
    selfService?: boolean
    staffedHours?: { [key: string]: string[] }
    status?: string
    storeAddress?: string
    storeName?: string
    storePhone?: string
    storePlace?: {
      latitude?: string
      longitude?: string
      photos?: string[]
    }
  }
  price?: {
    coupon?: {
      amount?: string
      currency?: string
    }
    freight?: {
      amount?: string
      currency?: string
    }
    itemAmount?: {
      amount?: string
      currency?: string
    }
    orderPromo?: {
      amount?: string
      currency?: string
    }
    payAmount?: {
      amount?: string
      currency?: string
    }
    regulatoryFee?: {
      amount?: string
      currency?: string
    }
    saved?: {
      amount?: string
      currency?: string
    }
    shippingDiscount?: {
      amount?: string
      currency?: string
    }
    tax?: {
      amount?: string
      currency?: string
    }
  }
  progress?: string
  receiver?: {
    city?: string
    country?: string
    district?: string
    line1?: string
    line2?: string
    name?: string
    phone?: string
    regionCode?: string
    state?: string
    zip?: string
  }
  refundedAmount?: {
    amount?: string
    currency?: string
  }
  returningToSender?: boolean
  selfOperated?: boolean
  status?: string
  statusText?: string
  subText?: string
  timeline?: {
    at?: string（ISO-8601 时间）
    label?: string
    text?: string
  }[]
}
```

### POST /orders/{orderNo}/cancel

取消订单：待支付按父单关闭全部子单（支付处理中 TRADE_PAYMENT_IN_PROGRESS）；已付款未出库的子单发起取消请求（冷静期内一键取消，之后申请取消，售后拦截后退款；已出库 TRADE_CANCEL_NOT_ALLOWED）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

请求体：

```ts
{
  reason?: string
}
```

响应：无内容。

### POST /orders/{orderNo}/confirm-receipt

确认收货（中国站，C4-1a，cn-#40）：已发货的子单由买家完成，返回最新详情；售后、退款或纠纷处理中 TRADE_ACTION_NOT_ALLOWED，已完成的直接返回。美国站没有这个动作（订单动作里不出现，调用 TRADE_ACTION_NOT_ALLOWED）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  actions?: {
    code?: string
    deadline?: string（ISO-8601 时间）
    enabled?: boolean
    reason?: string
  }[]
  bizCode?: string
  closeReason?: string
  createdAt?: string（ISO-8601 时间）
  instant?: {
    canceling?: boolean
    delayed?: boolean
    distanceMeters?: number
    expectedReadyAt?: string（ISO-8601 时间）
    readyAt?: string（ISO-8601 时间）
    stage?: string
    storeName?: string
  }
  lines?: {
    aftersaleStatus?: string
    discount?: {
      amount?: string
      currency?: string
    }
    extAttrs?: { [key: string]: string }
    image?: string
    itemAmount?: {
      amount?: string
      currency?: string
    }
    itemId?: string
    itemType?: string
    offerId?: string
    parentItemId?: string
    payAmount?: {
      amount?: string
      currency?: string
    }
    productId?: string
    quantity?: string
    refundedQuantity?: string
    saleAttrs?: string[]
    service?: {
      appointmentText?: string
      status?: string
      workOrderNo?: string
    }
    title?: string
    unitPrice?: {
      amount?: string
      currency?: string
    }
  }[]
  orderNo?: string
  paidAt?: string（ISO-8601 时间）
  parentOrderCount?: number
  parentOrderNo?: string
  parentPayAmount?: {
    amount?: string
    currency?: string
  }
  payDeadline?: string（ISO-8601 时间）
  paymentMethodBrief?: string
  pickup?: {
    businessHours?: { [key: string]: string[] }
    cancelNeedsStoreCheck?: boolean
    cancelUntil?: string（ISO-8601 时间）
    cancelWaitingForStore?: boolean
    closedDates?: string[]
    closedUncollectedAt?: string（ISO-8601 时间）
    dueAmount?: string
    expectedReadyAt?: string（ISO-8601 时间）
    holdUntil?: string（ISO-8601 时间）
    note?: string
    packageCount?: number
    pickedUpAt?: string（ISO-8601 时间）
    pickupNo?: string
    readyAt?: string（ISO-8601 时间）
    refunding?: boolean
    selfService?: boolean
    staffedHours?: { [key: string]: string[] }
    status?: string
    storeAddress?: string
    storeName?: string
    storePhone?: string
    storePlace?: {
      latitude?: string
      longitude?: string
      photos?: string[]
    }
  }
  price?: {
    coupon?: {
      amount?: string
      currency?: string
    }
    freight?: {
      amount?: string
      currency?: string
    }
    itemAmount?: {
      amount?: string
      currency?: string
    }
    orderPromo?: {
      amount?: string
      currency?: string
    }
    payAmount?: {
      amount?: string
      currency?: string
    }
    regulatoryFee?: {
      amount?: string
      currency?: string
    }
    saved?: {
      amount?: string
      currency?: string
    }
    shippingDiscount?: {
      amount?: string
      currency?: string
    }
    tax?: {
      amount?: string
      currency?: string
    }
  }
  progress?: string
  receiver?: {
    city?: string
    country?: string
    district?: string
    line1?: string
    line2?: string
    name?: string
    phone?: string
    regionCode?: string
    state?: string
    zip?: string
  }
  refundedAmount?: {
    amount?: string
    currency?: string
  }
  returningToSender?: boolean
  selfOperated?: boolean
  status?: string
  statusText?: string
  subText?: string
  timeline?: {
    at?: string（ISO-8601 时间）
    label?: string
    text?: string
  }[]
}
```

### POST /orders/{orderNo}/delete

删除订单（按子单）：已完成或已取消的订单从买家侧隐藏，不能恢复，交易数据保留；重复删除返回成功。待付款、待发货、待收货，或售后、拒付处理中 TRADE_ACTION_NOT_ALLOWED；不属于本人 TRADE_ORDER_NOT_FOUND（iteration-5 #1057）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  deletedAt?: string（ISO-8601 时间）
  orderNo?: string
}
```

### POST /orders/{orderNo}/rebuy

再次购买：把该订单仍在售的商品按当前价加入购物车（赠品与服务不加回）；加不进的商品返回标题（iteration-4 #335）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  added?: number
  unavailableTitles?: string[]
}
```

## 物流

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/delay-responses` | 邮件链接查看延迟通知（只读，免登录） |
| POST | `/delay-responses` | 邮件链接回复延迟通知（免登录；判定同登录态） |
| GET | `/orders/{orderNo}/delay-notices` | 发货延迟通知（FTC），含是否可回复 |
| POST | `/orders/{orderNo}/delay-notices/respond` | 回复延迟通知（同意须在截止前且未回复；发货前都可取消；重复同一回复幂等） |
| GET | `/orders/{orderNo}/tracking` | 子单的包裹与物流轨迹（逐包裹） |

### GET /delay-responses

邮件链接查看延迟通知（只读，免登录）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `token` | 查询 | string | 是 |  |

响应：

```ts
{
  canCancel?: boolean
  consentDeadlineAt?: string（ISO-8601 时间）
  consentRequired?: boolean
  lines?: {
    quantity?: string
    title?: string
  }[]
  newShipBy?: string（日期）
  orderNo?: string
  originalShipBy?: string（日期）
  outcome?: string
  respondable?: boolean
  seq?: number
}
```

### POST /delay-responses

邮件链接回复延迟通知（免登录；判定同登录态）

请求体：

```ts
{
  response?: string
  token?: string
}
```

响应：

```ts
{
  canCancel?: boolean
  consentDeadlineAt?: string（ISO-8601 时间）
  consentRequired?: boolean
  lines?: {
    quantity?: string
    title?: string
  }[]
  newShipBy?: string（日期）
  orderNo?: string
  originalShipBy?: string（日期）
  outcome?: string
  respondable?: boolean
  seq?: number
}
```

### GET /orders/{orderNo}/delay-notices

发货延迟通知（FTC），含是否可回复

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  canCancel?: boolean
  consentDeadlineAt?: string（ISO-8601 时间）
  consentRequired?: boolean
  deliveryNo?: string
  newShipBy?: string（日期）
  originalShipBy?: string（日期）
  outcome?: string
  respondable?: boolean
  respondedAt?: string（ISO-8601 时间）
  response?: string
  sentAt?: string（ISO-8601 时间）
  seq?: number
}[]
```

### POST /orders/{orderNo}/delay-notices/respond

回复延迟通知（同意须在截止前且未回复；发货前都可取消；重复同一回复幂等）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

请求体：

```ts
{
  deliveryNo?: string
  response?: string
  seq?: number
}
```

响应：

```ts
{
  canCancel?: boolean
  consentDeadlineAt?: string（ISO-8601 时间）
  consentRequired?: boolean
  deliveryNo?: string
  newShipBy?: string（日期）
  originalShipBy?: string（日期）
  outcome?: string
  respondable?: boolean
  respondedAt?: string（ISO-8601 时间）
  response?: string
  sentAt?: string（ISO-8601 时间）
  seq?: number
}
```

### GET /orders/{orderNo}/tracking

子单的包裹与物流轨迹（逐包裹）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  carrierCode?: string
  carrierName?: string
  deliveredAt?: string（ISO-8601 时间）
  estimatedDelivery?: string（日期）
  events?: {
    description?: string
    eventTime?: string（ISO-8601 时间）
    location?: string
    status?: string
  }[]
  itemIds?: string[]
  packageNo?: string
  serviceLevel?: string
  shippedAt?: string（ISO-8601 时间）
  trackStatus?: string
  trackingNo?: string
  trackingUrl?: string
}[]
```

## 承运商

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/carriers` | 买家自寄退货可选的快递公司 |

### GET /carriers

买家自寄退货可选的快递公司

响应：

```ts
{
  code?: string
  name?: string
  trackingRegex?: string
}[]
```

## 发票

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/invoices` | 我的开票申请，新的在前（limit 1–100，缺省 20） |
| GET | `/invoices/{orderNo}` | 子单的开票申请与已开具的发票（含 PDF / OFD 下载地址）；没有申请 INVOICE_NOT_FOUND |
| PUT | `/invoices/{orderNo}` | 申请开票或修改抬头：子单已付款、未关闭（INVOICE_ORDER_NOT_ELIGIBLE）；子单完成后开具。开具后最多改一次抬头（INVOICE_TITLE_CHANGE_LIMIT，先红冲再重开）；开具中不能改（INVOICE_BUSY）。单位抬头须 15–20 位税号，专票只能单位抬头（INVOICE_TITLE_INVALID） |

### GET /invoices

我的开票申请，新的在前（limit 1–100，缺省 20）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `limit` | 查询 | number，缺省 20 | 否 |  |

响应：

```ts
{
  company?: boolean
  createdAt?: string（ISO-8601 时间）
  failReason?: string
  orderNo?: string
  parentOrderNo?: string
  records?: {
    amount?: {
      amount?: number
      currency?: {
        currencyCode?: string
        defaultFractionDigits?: number
        displayName?: string
        numericCode?: number
        numericCodeAsString?: string
        symbol?: string
      }
      negative?: boolean
      positive?: boolean
      zero?: boolean
    }
    attempts?: number
    invoiceNo?: string
    issuedAt?: string（ISO-8601 时间）
    nextRetryAt?: string（ISO-8601 时间）
    ofdUrl?: string
    originalRecordNo?: string
    pdfUrl?: string
    reasonCode?: string
    recordNo?: string
    redReason?: string
    status?: string
    taxAmount?: {
      amount?: number
      currency?: {
        currencyCode?: string
        defaultFractionDigits?: number
        displayName?: string
        numericCode?: number
        numericCodeAsString?: string
        symbol?: string
      }
      negative?: boolean
      positive?: boolean
      zero?: boolean
    }
    type?: string
  }[]
  sellerId?: string
  special?: boolean
  status?: "PENDING" | "ISSUING" | "ISSUED" | "RED_MANUAL" | "FAILED" | "CANCELED"
  taxNo?: string
  titleChanges?: number
  titleName?: string
}[]
```

### GET /invoices/{orderNo}

子单的开票申请与已开具的发票（含 PDF / OFD 下载地址）；没有申请 INVOICE_NOT_FOUND

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  company?: boolean
  createdAt?: string（ISO-8601 时间）
  failReason?: string
  orderNo?: string
  parentOrderNo?: string
  records?: {
    amount?: {
      amount?: number
      currency?: {
        currencyCode?: string
        defaultFractionDigits?: number
        displayName?: string
        numericCode?: number
        numericCodeAsString?: string
        symbol?: string
      }
      negative?: boolean
      positive?: boolean
      zero?: boolean
    }
    attempts?: number
    invoiceNo?: string
    issuedAt?: string（ISO-8601 时间）
    nextRetryAt?: string（ISO-8601 时间）
    ofdUrl?: string
    originalRecordNo?: string
    pdfUrl?: string
    reasonCode?: string
    recordNo?: string
    redReason?: string
    status?: string
    taxAmount?: {
      amount?: number
      currency?: {
        currencyCode?: string
        defaultFractionDigits?: number
        displayName?: string
        numericCode?: number
        numericCodeAsString?: string
        symbol?: string
      }
      negative?: boolean
      positive?: boolean
      zero?: boolean
    }
    type?: string
  }[]
  sellerId?: string
  special?: boolean
  status?: "PENDING" | "ISSUING" | "ISSUED" | "RED_MANUAL" | "FAILED" | "CANCELED"
  taxNo?: string
  titleChanges?: number
  titleName?: string
}
```

### PUT /invoices/{orderNo}

申请开票或修改抬头：子单已付款、未关闭（INVOICE_ORDER_NOT_ELIGIBLE）；子单完成后开具。开具后最多改一次抬头（INVOICE_TITLE_CHANGE_LIMIT，先红冲再重开）；开具中不能改（INVOICE_BUSY）。单位抬头须 15–20 位税号，专票只能单位抬头（INVOICE_TITLE_INVALID）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

请求体：

```ts
{
  address?: string
  bankAccount?: string
  bankName?: string
  company?: boolean
  email?: string
  mobile?: string
  name?: string
  phone?: string
  special?: boolean
  taxNo?: string
}
```

响应：

```ts
{
  company?: boolean
  createdAt?: string（ISO-8601 时间）
  failReason?: string
  orderNo?: string
  parentOrderNo?: string
  records?: {
    amount?: {
      amount?: number
      currency?: {
        currencyCode?: string
        defaultFractionDigits?: number
        displayName?: string
        numericCode?: number
        numericCodeAsString?: string
        symbol?: string
      }
      negative?: boolean
      positive?: boolean
      zero?: boolean
    }
    attempts?: number
    invoiceNo?: string
    issuedAt?: string（ISO-8601 时间）
    nextRetryAt?: string（ISO-8601 时间）
    ofdUrl?: string
    originalRecordNo?: string
    pdfUrl?: string
    reasonCode?: string
    recordNo?: string
    redReason?: string
    status?: string
    taxAmount?: {
      amount?: number
      currency?: {
        currencyCode?: string
        defaultFractionDigits?: number
        displayName?: string
        numericCode?: number
        numericCodeAsString?: string
        symbol?: string
      }
      negative?: boolean
      positive?: boolean
      zero?: boolean
    }
    type?: string
  }[]
  sellerId?: string
  special?: boolean
  status?: "PENDING" | "ISSUING" | "ISSUED" | "RED_MANUAL" | "FAILED" | "CANCELED"
  taxNo?: string
  titleChanges?: number
  titleName?: string
}
```

## 售后

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/aftersales` | 我的售后单 |
| POST | `/aftersales` | 申请售后（政策内自动批准并给出退货方式；政策外转客服审核） |
| GET | `/aftersales/eligibility` | 订单行可申请的售后类型、原因、可退上限、退货方式与须退赠品（只读） |
| POST | `/aftersales/evidence-uploads` | 上传凭证：签发对象存储预签名 PUT（照片或视频，≤ 20MB），申请时提交返回的 fileKey |
| POST | `/aftersales/not-received` | 没收到包裹（签收 48 小时后或过承诺送达上限才可申请；低风险自动退款或补发，其余转客服） |
| GET | `/aftersales/{aftersaleNo}` | 售后详情（进度时间线、退货方式与标签、退款金额） |
| POST | `/aftersales/{aftersaleNo}/cancel` | 撤销（待审核、待寄回、已拒绝时；作废未使用的退货面单） |
| POST | `/aftersales/{aftersaleNo}/escalate` | 联系客服（对处理结果有异议）：建客服工单，返回工单号 |
| POST | `/aftersales/{aftersaleNo}/modify` | 修改（待审核时）或被拒后修改重提 |
| POST | `/aftersales/{aftersaleNo}/redelivery` | 退回发件人后选择：改地址免费重发（只一次）或退款 |
| GET | `/aftersales/{aftersaleNo}/return-label` | 退货标签（预付面单 / 二维码）；还没生成时即时生成，没有面单返回空 |
| POST | `/aftersales/{aftersaleNo}/return-shipment` | 自寄退货：填写运单号（运费自理） |

### GET /aftersales

我的售后单

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `status` | 查询 | string[] | 否 | 售后状态，可多选：重复参数或逗号分隔（如 status=REFUNDING,REFUNDED）；空为全部 |
| `orderNo` | 查询 | string | 否 |  |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 20 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    actions?: string[]
    aftersaleNo?: string
    applyAmount?: {
      amount?: string
      currency?: string
    }
    createdAt?: string（ISO-8601 时间）
    firstItemImage?: string
    firstItemTitle?: string
    initiator?: string
    nodeDeadlineAt?: string（ISO-8601 时间）
    orderNo?: string
    policyIn?: boolean
    reasonCode?: string
    refundStatus?: string
    refundTotal?: {
      amount?: string
      currency?: string
    }
    status?: string
    statusText?: string
    type?: string
  }[]
  page?: number
  size?: number
  total?: number
}
```

### POST /aftersales

申请售后（政策内自动批准并给出退货方式；政策外转客服审核）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  description?: string
  evidenceFileKeys?: string[]
  giftChoices?: {
    giftItemId?: string
    handling?: string
  }[]
  items?: {
    amount?: {
      amount?: string
      currency?: string
    }
    itemId?: string
    quantity?: string
    uses?: number
  }[]
  orderNo?: string
  pickupAddressId?: string
  reasonCode?: string
  requestId?: string
  returnMethod?: string
  type?: string
}
```

响应：

```ts
{
  actions?: string[]
  aftersaleNo?: string
  nodeDeadlineAt?: string（ISO-8601 时间）
  status?: string
}
```

### GET /aftersales/eligibility

订单行可申请的售后类型、原因、可退上限、退货方式与须退赠品（只读）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 查询 | string | 是 |  |
| `itemId` | 查询 | string | 是 |  |

响应：

```ts
{
  allowedTypes?: string[]
  deadline?: string（ISO-8601 时间）
  deadlineKind?: string
  estimatedLabelFee?: {
    amount?: string
    currency?: string
  }
  giftsToReturn?: {
    deductIfNotReturned?: {
      amount?: string
      currency?: string
    }
    giftItemId?: string
    quantity?: string
    title?: string
  }[]
  maxQuantity?: string
  maxRefundable?: {
    amount?: string
    currency?: string
  }
  notAllowedReason?: string
  pickupAddressRequired?: boolean
  policyIn?: boolean
  qualityHours?: number
  reasons?: {
    code?: string
    name?: string
    requireEvidence?: boolean
    responsibility?: string
  }[]
  refundByQuantity?: {
    amount?: string
    currency?: string
  }[]
  returnMethods?: string[]
  virtual?: {
    amount?: {
      amount?: string
      currency?: string
    }
    block?: string
    maxQuantity?: string
    maxUses?: number
    refundable?: boolean
    type?: string
  }
}
```

### POST /aftersales/evidence-uploads

上传凭证：签发对象存储预签名 PUT（照片或视频，≤ 20MB），申请时提交返回的 fileKey

请求体：

```ts
{
  contentLength?: number
  contentType?: string
}
```

响应：

```ts
{
  expiresAt?: string（ISO-8601 时间）
  fileKey?: string
  uploadUrl?: string
}
```

### POST /aftersales/not-received

没收到包裹（签收 48 小时后或过承诺送达上限才可申请；低风险自动退款或补发，其余转客服）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  description?: string
  evidenceFileKeys?: string[]
  items?: {
    amount?: {
      amount?: string
      currency?: string
    }
    itemId?: string
    quantity?: string
    uses?: number
  }[]
  orderNo?: string
  preferReship?: boolean
  requestId?: string
}
```

响应：

```ts
{
  actions?: string[]
  aftersaleNo?: string
  nodeDeadlineAt?: string（ISO-8601 时间）
  status?: string
}
```

### GET /aftersales/{aftersaleNo}

售后详情（进度时间线、退货方式与标签、退款金额）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `aftersaleNo` | 路径 | string | 是 |  |

响应：

```ts
{
  actions?: string[]
  caseNo?: string
  description?: string
  giftDeduction?: {
    amount?: string
    currency?: string
  }
  gifts?: {
    deductValue?: {
      amount?: string
      currency?: string
    }
    giftItemId?: string
    handling?: string
    quantity?: string
    result?: string
    title?: string
  }[]
  items?: {
    applyAmount?: {
      amount?: string
      currency?: string
    }
    approvedAmount?: {
      amount?: string
      currency?: string
    }
    image?: string
    inspectedAmount?: {
      amount?: string
      currency?: string
    }
    itemId?: string
    itemType?: string
    maxRefundable?: {
      amount?: string
      currency?: string
    }
    offerId?: string
    quantity?: string
    title?: string
  }[]
  refundFreight?: {
    amount?: string
    currency?: string
  }
  refundTo?: string
  responsibility?: string
  returnAddress?: {
    city?: string
    country?: string
    district?: string
    line1?: string
    line2?: string
    name?: string
    phone?: string
    postalCode?: string
    region?: string
    regionCode?: string
  }
  returnLabelFee?: {
    amount?: string
    currency?: string
  }
  returnShipment?: {
    carrierCode?: string
    carrierName?: string
    inspectRemark?: string
    inspectResult?: string
    labelFee?: {
      amount?: string
      currency?: string
    }
    labelIssue?: string
    labelUrl?: string
    method?: string
    qrCodeUrl?: string
    shipBy?: string（ISO-8601 时间）
    shippedAt?: string（ISO-8601 时间）
    signedAt?: string（ISO-8601 时间）
    trackException?: string
    trackingNo?: string
  }
  summary?: {
    actions?: string[]
    aftersaleNo?: string
    applyAmount?: {
      amount?: string
      currency?: string
    }
    createdAt?: string（ISO-8601 时间）
    firstItemImage?: string
    firstItemTitle?: string
    initiator?: string
    nodeDeadlineAt?: string（ISO-8601 时间）
    orderNo?: string
    policyIn?: boolean
    reasonCode?: string
    refundStatus?: string
    refundTotal?: {
      amount?: string
      currency?: string
    }
    status?: string
    statusText?: string
    type?: string
  }
  systemTrigger?: string
  timeline?: {
    action?: string
    actionText?: string
    actorType?: string
    at?: string（ISO-8601 时间）
    content?: string
    evidenceUrls?: string[]
    proposedAmount?: {
      amount?: string
      currency?: string
    }
  }[]
}
```

### POST /aftersales/{aftersaleNo}/cancel

撤销（待审核、待寄回、已拒绝时；作废未使用的退货面单）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `aftersaleNo` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

响应：

```ts
{
  actions?: string[]
  aftersaleNo?: string
  nodeDeadlineAt?: string（ISO-8601 时间）
  status?: string
}
```

### POST /aftersales/{aftersaleNo}/escalate

联系客服（对处理结果有异议）：建客服工单，返回工单号

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `aftersaleNo` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  reason?: string
  requestId?: string
}
```

响应：

```ts
{
  caseNo?: string
}
```

### POST /aftersales/{aftersaleNo}/modify

修改（待审核时）或被拒后修改重提

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `aftersaleNo` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  description?: string
  evidenceFileKeys?: string[]
  giftChoices?: {
    giftItemId?: string
    handling?: string
  }[]
  items?: {
    amount?: {
      amount?: string
      currency?: string
    }
    itemId?: string
    quantity?: string
    uses?: number
  }[]
  reasonCode?: string
  requestId?: string
}
```

响应：

```ts
{
  actions?: string[]
  aftersaleNo?: string
  nodeDeadlineAt?: string（ISO-8601 时间）
  status?: string
}
```

### POST /aftersales/{aftersaleNo}/redelivery

退回发件人后选择：改地址免费重发（只一次）或退款

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `aftersaleNo` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  addressId?: string
  requestId?: string
  reship?: boolean
}
```

响应：

```ts
{
  actions?: string[]
  aftersaleNo?: string
  nodeDeadlineAt?: string（ISO-8601 时间）
  status?: string
}
```

### GET /aftersales/{aftersaleNo}/return-label

退货标签（预付面单 / 二维码）；还没生成时即时生成，没有面单返回空

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `aftersaleNo` | 路径 | string | 是 |  |

响应：

```ts
{
  carrierCode?: string
  expiresAt?: string（ISO-8601 时间）
  fee?: {
    amount?: string
    currency?: string
  }
  labelUrl?: string
  qrCodeUrl?: string
  trackingNo?: string
}
```

### POST /aftersales/{aftersaleNo}/return-shipment

自寄退货：填写运单号（运费自理）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `aftersaleNo` | 路径 | string | 是 |  |

请求体：

```ts
{
  carrierCode?: string
  requestId?: string
  trackingNo?: string
}
```

响应：

```ts
{
  actions?: string[]
  aftersaleNo?: string
  nodeDeadlineAt?: string（ISO-8601 时间）
  status?: string
}
```

## 优惠券与活动

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/coupons` | 我的券：AVAILABLE / USED / EXPIRED |
| POST | `/coupons/claim` | 领券（幂等键 requestId 或 Idempotency-Key；超每人限领 PROMO_CLAIM_LIMIT，领完 PROMO_TEMPLATE_EXHAUSTED） |
| GET | `/coupons/claimable` | 可领的券（offerId 为空为领券中心，否则为商品页该商品可用的券） |
| POST | `/coupons/redeem` | 兑换优惠码为可用券（输错过多 PROMO_CODE_CHALLENGE_REQUIRED，无效 PROMO_CODE_INVALID） |
| GET | `/coupons/{couponId}` | 券详情（只能看自己的券；不存在或不是本人的 404） |
| GET | `/promotions/tags` | 活动标签（详情页、列表页；offerIds 逗号分隔，最多 500） |
| GET | `/promotions/{promotionId}` | 活动详情（公开，CDN 60 秒）：规则、满减阶梯、包邮门槛、买赠与适用范围；未生效或不存在 404 PROMO_PROMOTION_NOT_FOUND |

### GET /coupons

我的券：AVAILABLE / USED / EXPIRED

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `tab` | 查询 | string，缺省 "AVAILABLE" | 否 |  |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 20 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    couponId?: string
    expiringSoon?: boolean
    faceValue?: {
      amount?: string
      currency?: string
    }
    maxDiscount?: {
      amount?: string
      currency?: string
    }
    name?: string
    percentOff?: string
    purpose?: string
    scopeText?: string
    source?: string
    status?: string
    statusText?: string
    templateId?: string
    termsVersion?: string
    threshold?: {
      amount?: string
      currency?: string
    }
    type?: string
    usedOrderNo?: string
    validFrom?: string（ISO-8601 时间）
    validTo?: string（ISO-8601 时间）
  }[]
  page?: number
  size?: number
  total?: number
}
```

### POST /coupons/claim

领券（幂等键 requestId 或 Idempotency-Key；超每人限领 PROMO_CLAIM_LIMIT，领完 PROMO_TEMPLATE_EXHAUSTED）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  requestId?: string
  templateId?: string
}
```

响应：

```ts
{
  couponId?: string
  expiringSoon?: boolean
  faceValue?: {
    amount?: string
    currency?: string
  }
  maxDiscount?: {
    amount?: string
    currency?: string
  }
  name?: string
  percentOff?: string
  purpose?: string
  scopeText?: string
  source?: string
  status?: string
  statusText?: string
  templateId?: string
  termsVersion?: string
  threshold?: {
    amount?: string
    currency?: string
  }
  type?: string
  usedOrderNo?: string
  validFrom?: string（ISO-8601 时间）
  validTo?: string（ISO-8601 时间）
}
```

### GET /coupons/claimable

可领的券（offerId 为空为领券中心，否则为商品页该商品可用的券）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `offerId` | 查询 | string | 否 |  |

响应：

```ts
{
  claimed?: boolean
  faceValue?: {
    amount?: string
    currency?: string
  }
  maxDiscount?: {
    amount?: string
    currency?: string
  }
  name?: string
  percentOff?: string
  templateId?: string
  termsVersion?: string
  threshold?: {
    amount?: string
    currency?: string
  }
  type?: string
  validityText?: string
}[]
```

### POST /coupons/redeem

兑换优惠码为可用券（输错过多 PROMO_CODE_CHALLENGE_REQUIRED，无效 PROMO_CODE_INVALID）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  challengeToken?: string
  code?: string
  requestId?: string
}
```

响应：

```ts
{
  couponId?: string
  expiringSoon?: boolean
  faceValue?: {
    amount?: string
    currency?: string
  }
  maxDiscount?: {
    amount?: string
    currency?: string
  }
  name?: string
  percentOff?: string
  purpose?: string
  scopeText?: string
  source?: string
  status?: string
  statusText?: string
  templateId?: string
  termsVersion?: string
  threshold?: {
    amount?: string
    currency?: string
  }
  type?: string
  usedOrderNo?: string
  validFrom?: string（ISO-8601 时间）
  validTo?: string（ISO-8601 时间）
}
```

### GET /coupons/{couponId}

券详情（只能看自己的券；不存在或不是本人的 404）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `couponId` | 路径 | string | 是 |  |

响应：

```ts
{
  couponId?: string
  expiringSoon?: boolean
  faceValue?: {
    amount?: string
    currency?: string
  }
  maxDiscount?: {
    amount?: string
    currency?: string
  }
  name?: string
  percentOff?: string
  purpose?: string
  qualifyingItemsPath?: string
  scope?: {
    allItems?: boolean
    brandIds?: string[]
    categoryIds?: string[]
    excludeProductIds?: string[]
    fulfillmentTypes?: string[]
    productIds?: string[]
  }
  scopeText?: string
  source?: string
  status?: string
  statusText?: string
  templateId?: string
  termsVersion?: string
  threshold?: {
    amount?: string
    currency?: string
  }
  type?: string
  usedOrderNo?: string
  validFrom?: string（ISO-8601 时间）
  validTo?: string（ISO-8601 时间）
}
```

### GET /promotions/tags

活动标签（详情页、列表页；offerIds 逗号分隔，最多 500）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `offerIds` | 查询 | string | 是 |  |

响应：

```ts
{ [key: string]: {
  promotionId?: string
  termsVersion?: string
  text?: string
  type?: string
}[] }
```

### GET /promotions/{promotionId}

活动详情（公开，CDN 60 秒）：规则、满减阶梯、包邮门槛、买赠与适用范围；未生效或不存在 404 PROMO_PROMOTION_NOT_FOUND

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `promotionId` | 路径 | number | 是 |  |

响应：

```ts
{
  endAt?: string（ISO-8601 时间）
  freeShipping?: {
    shippingMethods?: string[]
    threshold?: {
      amount?: string
      currency?: string
    }
  }
  gift?: {
    chooseCount?: number
    perBuyerLimit?: number
    perOrderMax?: number
    pool?: {
      offerId?: string
      quantity?: string
    }[]
    repeatable?: boolean
    returnPolicyText?: string
    threshold?: string
    trigger?: string
  }
  includeSalePrice?: boolean
  label?: string
  promotionId?: string
  qualifyingItemsPath?: string
  scope?: {
    allItems?: boolean
    brandIds?: string[]
    categoryIds?: string[]
    excludeProductIds?: string[]
    fulfillmentTypes?: string[]
    includeServices?: boolean
    productIds?: string[]
  }
  startAt?: string（ISO-8601 时间）
  termsVersion?: string
  tiers?: {
    discount?: {
      amount?: string
      currency?: string
    }
    threshold?: {
      amount?: string
      currency?: string
    }
  }[]
  type?: string
}
```

## 评价与问答

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/product-families/{familyId}/rating-summary` | 款级评分汇总（平均分保留一位小数、星级分布、评价数） |
| GET | `/product-families/{familyId}/reviews` | 款级评价列表（已发布主评；sort = NEWEST \| MOST_HELPFUL；star 1–5；productId 为“只看此规格”） |
| POST | `/reviews` | 提交评价（同款已有主评时更新原评价，更新后重新审核） |
| POST | `/reviews/follow-ups` | 追评（每条主评一次） |
| GET | `/reviews/invitations` | 邀评邮件设置 |
| POST | `/reviews/invitations/opt-out` | 不再邀请评价 |
| POST | `/reviews/invitations/opt-out-by-token` | 邀评邮件的一键退出（签名令牌，免登录） |
| POST | `/reviews/media-uploads` | 评价图片上传：签发预签名 PUT（JPEG / PNG / WebP，≤ 10MB，私有，审核通过后公开） |
| GET | `/reviews/mine` | 我的评价（含待审核与未通过） |
| GET | `/reviews/pending` | 待评价的订单行（已完成子单的商品行，90 天内；同款已评价的提交即更新原评价） |
| DELETE | `/reviews/{reviewId}` | 删除自己的评价（主评连同追评） |
| POST | `/reviews/{reviewId}/helpful` | 有帮助（每人每条一次） |
| POST | `/reviews/{reviewId}/report` | 举报评价（SPAM / OFFENSIVE / PERSONAL_INFO / NOT_ABOUT_PRODUCT / FAKE / OTHER） |

### GET /product-families/{familyId}/rating-summary

款级评分汇总（平均分保留一位小数、星级分布、评价数）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `familyId` | 路径 | string | 是 |  |

响应：

```ts
{
  average?: number
  count?: number
  familyId?: string
  mediaCount?: number
  starCounts?: { [key: string]: number }
}
```

### GET /product-families/{familyId}/reviews

款级评价列表（已发布主评；sort = NEWEST | MOST_HELPFUL；star 1–5；productId 为“只看此规格”）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `familyId` | 路径 | string | 是 |  |
| `productId` | 查询 | string | 否 |  |
| `star` | 查询 | number | 否 |  |
| `withMedia` | 查询 | boolean，缺省 false | 否 |  |
| `sort` | 查询 | string，缺省 "NEWEST" | 否 |  |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 10 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    authorRelation?: string
    content?: string
    edited?: boolean
    followUp?: ReviewItem（同上，递归）
    helpfulCount?: number
    images?: string[]
    incentivized?: boolean
    nickname?: string
    productId?: string
    publishedAt?: string（ISO-8601 时间）
    rating?: number
    reviewId?: string
    sellerRepliedAt?: string（ISO-8601 时间）
    sellerReply?: string
    variantText?: string
    verifiedPurchase?: boolean
  }[]
  page?: number
  size?: number
  total?: number
}
```

### POST /reviews

提交评价（同款已有主评时更新原评价，更新后重新审核）

请求体：

```ts
{
  content?: string
  imageKeys?: string[]
  itemId?: string
  rating?: number
}
```

响应：

```ts
{
  reviewId?: string
  status?: string
  updated?: boolean
}
```

### POST /reviews/follow-ups

追评（每条主评一次）

请求体：

```ts
{
  content?: string
  imageKeys?: string[]
  itemId?: string
}
```

响应：

```ts
{
  reviewId?: string
  status?: string
  updated?: boolean
}
```

### GET /reviews/invitations

邀评邮件设置

响应：

```ts
{
  optedOut?: boolean
}
```

### POST /reviews/invitations/opt-out

不再邀请评价

响应：

```ts
{
  optedOut?: boolean
}
```

### POST /reviews/invitations/opt-out-by-token

邀评邮件的一键退出（签名令牌，免登录）

请求体：

```ts
{
  token?: string
}
```

响应：

```ts
{
  optedOut?: boolean
}
```

### POST /reviews/media-uploads

评价图片上传：签发预签名 PUT（JPEG / PNG / WebP，≤ 10MB，私有，审核通过后公开）

请求体：

```ts
{
  contentLength?: number
  contentType?: string
}
```

响应：

```ts
{
  expiresAt?: string（ISO-8601 时间）
  headers?: { [key: string]: string }
  key?: string
  uploadUrl?: string
}
```

### GET /reviews/mine

我的评价（含待审核与未通过）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 20 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    content?: string
    createdAt?: string（ISO-8601 时间）
    familyId?: string
    followUp?: boolean
    images?: {
      key?: string
      status?: string
      url?: string
    }[]
    incentivized?: boolean
    itemId?: string
    productId?: string
    publishedAt?: string（ISO-8601 时间）
    rating?: number
    rejectReason?: string
    reviewId?: string
    status?: string
    title?: string
    variantText?: string
  }[]
  page?: number
  size?: number
  total?: number
}
```

### GET /reviews/pending

待评价的订单行（已完成子单的商品行，90 天内；同款已评价的提交即更新原评价）

响应：

```ts
{
  canFollowUp?: boolean
  expiresAt?: string（ISO-8601 时间）
  familyId?: string
  image?: string
  itemId?: string
  orderNo?: string
  productId?: string
  reviewedReviewId?: string
  title?: string
  variantText?: string
}[]
```

### DELETE /reviews/{reviewId}

删除自己的评价（主评连同追评）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `reviewId` | 路径 | string | 是 |  |

响应：无内容。

### POST /reviews/{reviewId}/helpful

有帮助（每人每条一次）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `reviewId` | 路径 | string | 是 |  |

响应：无内容。

### POST /reviews/{reviewId}/report

举报评价（SPAM / OFFENSIVE / PERSONAL_INFO / NOT_ABOUT_PRODUCT / FAKE / OTHER）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `reviewId` | 路径 | string | 是 |  |

请求体：

```ts
{
  reason?: string
}
```

响应：无内容。

## 站内信

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/inbox` | 站内信列表（新到旧，size ≤ 50；category 可选 TRANSACTIONAL / MARKETING） |
| POST | `/inbox/read` | 标记已读（ids 为空 = 全部已读；只影响自己的未读消息） |
| POST | `/inbox/read-all` | 全部已读（category 可选：只标该分类） |
| GET | `/inbox/unread-count` | 未读站内信数（顶栏角标；category 可选，按分类计） |
| GET | `/inbox/{id}` | 单条站内信（只能看自己的；不改已读状态） |

### GET /inbox

站内信列表（新到旧，size ≤ 50；category 可选 TRANSACTIONAL / MARKETING）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `unreadOnly` | 查询 | boolean，缺省 false | 否 |  |
| `category` | 查询 | string | 否 |  |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 20 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    body?: string
    category?: string
    createdAt?: string（ISO-8601 时间）
    id?: string
    link?: string
    read?: boolean
    title?: string
  }[]
  page?: number
  size?: number
  total?: number
}
```

### POST /inbox/read

标记已读（ids 为空 = 全部已读；只影响自己的未读消息）

请求体：

```ts
{
  ids?: string[]
}
```

响应：

```ts
{
  marked?: number
}
```

### POST /inbox/read-all

全部已读（category 可选：只标该分类）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `category` | 查询 | string | 否 |  |

响应：

```ts
{
  marked?: number
}
```

### GET /inbox/unread-count

未读站内信数（顶栏角标；category 可选，按分类计）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `category` | 查询 | string | 否 |  |

响应：

```ts
{
  unread?: number
}
```

### GET /inbox/{id}

单条站内信（只能看自己的；不改已读状态）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `id` | 路径 | string | 是 |  |

响应：

```ts
{
  body?: string
  category?: string
  createdAt?: string（ISO-8601 时间）
  id?: string
  link?: string
  read?: boolean
  title?: string
}
```

## 通知偏好

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/account/notification-preferences` | 通知偏好中心：全部偏好项 |
| PUT | `/account/notification-preferences/{key}` | 修改一项通知偏好（短信项暂时只能关闭） |
| GET | `/notifications/unsubscribe` | 退订落地页：令牌对应的退订项（不改变状态） |
| POST | `/notifications/unsubscribe` | 一键退订（RFC 8058，签名令牌，免登录，幂等） |

### GET /account/notification-preferences

通知偏好中心：全部偏好项

响应：

```ts
{
  items?: {
    available?: boolean
    channel?: string
    key?: string
    optedIn?: boolean
    updatedAt?: string（ISO-8601 时间）
  }[]
}
```

### PUT /account/notification-preferences/{key}

修改一项通知偏好（短信项暂时只能关闭）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `key` | 路径 | string | 是 |  |

请求体：

```ts
{
  optedIn?: boolean
}
```

响应：

```ts
{
  items?: {
    available?: boolean
    channel?: string
    key?: string
    optedIn?: boolean
    updatedAt?: string（ISO-8601 时间）
  }[]
}
```

### GET /notifications/unsubscribe

退订落地页：令牌对应的退订项（不改变状态）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `token` | 查询 | string | 是 |  |

响应：

```ts
{
  topic?: string
}
```

### POST /notifications/unsubscribe

一键退订（RFC 8058，签名令牌，免登录，幂等）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `token` | 查询 | string | 是 |  |

响应：

```ts
{
  topic?: string
}
```

## 收藏、足迹与买家资产

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/account/favorites` | 收藏列表（最近收藏的在前，size ≤ 50；失效商品 available = false） |
| DELETE | `/account/favorites/{productId}` | 取消收藏（幂等） |
| PUT | `/account/favorites/{productId}` | 收藏（重复收藏无害；最多 1000 件） |
| GET | `/account/product-asset-state` | 详情页：当前买家是否已收藏、是否在等到货 |
| DELETE | `/account/recent-views` | 清空最近浏览 |
| GET | `/account/recent-views` | 最近浏览（最近的在前，limit ≤ 50） |
| POST | `/account/recent-views` | 记录一次浏览（拒绝分析类同意时不写，recorded = false） |
| POST | `/account/recent-views/merge` | 合并游客本地的最近浏览（登录后调用一次） |
| GET | `/account/stock-alerts` | 我的到货通知（等待中与已通知，size ≤ 50） |
| POST | `/account/stock-alerts` | 订阅到货通知（只接受当前无货的实物商品；重复订阅无害） |
| DELETE | `/account/stock-alerts/{offerId}` | 取消到货通知（幂等） |

### GET /account/favorites

收藏列表（最近收藏的在前，size ≤ 50；失效商品 available = false）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 24 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    product?: {
      available?: boolean
      brandName?: string
      mainImage?: string
      offerId?: string
      outOfStock?: boolean
      price?: {
        amount?: string
        currency?: string
      }
      priceHidden?: boolean
      productId?: string
      strikePrice?: {
        amount?: string
        currency?: string
      }
      title?: string
      url?: string
    }
    savedAt?: string（ISO-8601 时间）
  }[]
  page?: number
  size?: number
  total?: number
}
```

### DELETE /account/favorites/{productId}

取消收藏（幂等）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `productId` | 路径 | number | 是 |  |

响应：无内容。

### PUT /account/favorites/{productId}

收藏（重复收藏无害；最多 1000 件）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `productId` | 路径 | number | 是 |  |

响应：无内容。

### GET /account/product-asset-state

详情页：当前买家是否已收藏、是否在等到货

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `productId` | 查询 | number | 是 |  |
| `offerId` | 查询 | number | 否 |  |

响应：

```ts
{
  favorited?: boolean
  stockAlertWaiting?: boolean
}
```

### DELETE /account/recent-views

清空最近浏览

响应：无内容。

### GET /account/recent-views

最近浏览（最近的在前，limit ≤ 50）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `limit` | 查询 | number，缺省 24 | 否 |  |

响应：

```ts
{
  items?: {
    product?: {
      available?: boolean
      brandName?: string
      mainImage?: string
      offerId?: string
      outOfStock?: boolean
      price?: {
        amount?: string
        currency?: string
      }
      priceHidden?: boolean
      productId?: string
      strikePrice?: {
        amount?: string
        currency?: string
      }
      title?: string
      url?: string
    }
    viewedAt?: string（ISO-8601 时间）
  }[]
}
```

### POST /account/recent-views

记录一次浏览（拒绝分析类同意时不写，recorded = false）

请求体：

```ts
{
  productId?: string
}
```

响应：

```ts
{
  recorded?: boolean
}
```

### POST /account/recent-views/merge

合并游客本地的最近浏览（登录后调用一次）

请求体：

```ts
{
  items?: {
    productId?: string
    viewedAt?: string（ISO-8601 时间）
  }[]
}
```

响应：

```ts
{
  merged?: number
}
```

### GET /account/stock-alerts

我的到货通知（等待中与已通知，size ≤ 50）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 24 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    expiresAt?: string（ISO-8601 时间）
    notifiedAt?: string（ISO-8601 时间）
    offerId?: string
    product?: {
      available?: boolean
      brandName?: string
      mainImage?: string
      offerId?: string
      outOfStock?: boolean
      price?: {
        amount?: string
        currency?: string
      }
      priceHidden?: boolean
      productId?: string
      strikePrice?: {
        amount?: string
        currency?: string
      }
      title?: string
      url?: string
    }
    status?: string
    subscribedAt?: string（ISO-8601 时间）
  }[]
  page?: number
  size?: number
  total?: number
}
```

### POST /account/stock-alerts

订阅到货通知（只接受当前无货的实物商品；重复订阅无害）

请求体：

```ts
{
  offerId?: string
  productId?: string
}
```

响应：无内容。

### DELETE /account/stock-alerts/{offerId}

取消到货通知（幂等）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `offerId` | 路径 | number | 是 |  |

响应：无内容。

## 客服

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/cs/cases` | 我的服务单 |
| POST | `/cs/cases` | 提交咨询（站内表单；orderNo 可选，须是本人订单；幂等键 requestId 或 Idempotency-Key） |
| GET | `/cs/cases/{caseNo}` | 服务单详情（只含对买家可见的记录） |
| POST | `/cs/cases/{caseNo}/rating` | 满意度评价（结案后 7 天内，1–5 分） |
| POST | `/cs/cases/{caseNo}/replies` | 补充说明（结案 7 天内回复即重开） |
| POST | `/cs/cases/{caseNo}/withdraw` | 撤回 |
| GET | `/cs/compensations` | 我的赔付 |
| POST | `/cs/compensations/{no}/switch-to-manual` | 未使用的赔付券改为人工打款（券已用、锁定或过期时 CS_COMPENSATION_SWITCH_DENIED） |
| POST | `/cs/complaints` | 发起投诉（订单须属于本人；同一订单同一原因已有未结投诉时返回已有工单；幂等键 requestId 或 Idempotency-Key） |
| POST | `/cs/complaints/evidence-uploads` | 投诉证据上传：签发对象存储预签名 PUT（照片或视频，≤ 20MB），发起投诉时提交返回的 fileKey |
| POST | `/cs/contact` | 游客联系表单：建客服工单并发送不含正文的受理回执；按 IP 与邮箱限频，启用人机验证时须带令牌；幂等键 requestId 或 Idempotency-Key |
| POST | `/cs/contact-token` | 联系客服令牌（打开外部客服工具时带上；只含买家与订单号，24 小时有效） |
| POST | `/cs/reports` | 举报违禁 / 仿冒商品或提交版权、商标侵权通知（免登录；按 IP 与邮箱限频，启用人机验证时须带令牌；幂等键 requestId 或 Idempotency-Key） |

### GET /cs/cases

我的服务单

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `statuses` | 查询 | string[] | 否 |  |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 20 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    caseNo?: string
    createdAt?: string（ISO-8601 时间）
    expectedReplyBy?: string（ISO-8601 时间）
    orderNo?: string
    status?: string
    subType?: string
    subject?: string
    type?: string
  }[]
  page?: number
  size?: number
  total?: number
}
```

### POST /cs/cases

提交咨询（站内表单；orderNo 可选，须是本人订单；幂等键 requestId 或 Idempotency-Key）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  content?: string
  orderNo?: string
  requestId?: string
  subType?: string
  subject?: string
}
```

响应：

```ts
{
  caseNo?: string
  createdAt?: string（ISO-8601 时间）
  expectedReplyBy?: string（ISO-8601 时间）
  orderNo?: string
  status?: string
  subType?: string
  subject?: string
  type?: string
}
```

### GET /cs/cases/{caseNo}

服务单详情（只含对买家可见的记录）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `caseNo` | 路径 | string | 是 |  |

响应：

```ts
{
  actions?: string[]
  compensations?: {
    amount?: {
      amount?: string
      currency?: string
    }
    compensationNo?: string
    paidAt?: string（ISO-8601 时间）
    payoutMethod?: string
    status?: string
    switchable?: boolean
  }[]
  complaint?: {
    description?: string
    evidenceUrls?: string[]
    offerId?: string
    reasonCode?: string
    ruledAt?: string（ISO-8601 时间）
    ruling?: string
    rulingReason?: string
    target?: string
  }
  messages?: {
    at?: string（ISO-8601 时间）
    content?: string
    eventType?: string
    fromSupport?: boolean
  }[]
  resolutionCode?: string
  resolutionSummary?: string
  summary?: {
    caseNo?: string
    createdAt?: string（ISO-8601 时间）
    expectedReplyBy?: string（ISO-8601 时间）
    orderNo?: string
    status?: string
    subType?: string
    subject?: string
    type?: string
  }
}
```

### POST /cs/cases/{caseNo}/rating

满意度评价（结案后 7 天内，1–5 分）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `caseNo` | 路径 | string | 是 |  |

请求体：

```ts
{
  comment?: string
  score?: number
}
```

响应：无内容。

### POST /cs/cases/{caseNo}/replies

补充说明（结案 7 天内回复即重开）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `caseNo` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  content?: string
  requestId?: string
}
```

响应：无内容。

### POST /cs/cases/{caseNo}/withdraw

撤回

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `caseNo` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  requestId?: string
}
```

响应：无内容。

### GET /cs/compensations

我的赔付

响应：

```ts
{
  amount?: {
    amount?: string
    currency?: string
  }
  compensationNo?: string
  paidAt?: string（ISO-8601 时间）
  payoutMethod?: string
  status?: string
  switchable?: boolean
}[]
```

### POST /cs/compensations/{no}/switch-to-manual

未使用的赔付券改为人工打款（券已用、锁定或过期时 CS_COMPENSATION_SWITCH_DENIED）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `no` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  requestId?: string
}
```

响应：无内容。

### POST /cs/complaints

发起投诉（订单须属于本人；同一订单同一原因已有未结投诉时返回已有工单；幂等键 requestId 或 Idempotency-Key）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  description?: string
  evidenceFileKeys?: string[]
  offerId?: string
  orderNo?: string
  reasonCode?: string
  requestId?: string
  target?: string
}
```

响应：

```ts
{
  caseNo?: string
  createdAt?: string（ISO-8601 时间）
  expectedReplyBy?: string（ISO-8601 时间）
  orderNo?: string
  status?: string
  subType?: string
  subject?: string
  type?: string
}
```

### POST /cs/complaints/evidence-uploads

投诉证据上传：签发对象存储预签名 PUT（照片或视频，≤ 20MB），发起投诉时提交返回的 fileKey

请求体：

```ts
{
  contentLength?: number
  contentType?: string
}
```

响应：

```ts
{
  expiresAt?: string（ISO-8601 时间）
  fileKey?: string
  uploadUrl?: string
}
```

### POST /cs/contact

游客联系表单：建客服工单并发送不含正文的受理回执；按 IP 与邮箱限频，启用人机验证时须带令牌；幂等键 requestId 或 Idempotency-Key

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  challengeToken?: string
  content?: string
  email?: string
  name?: string
  orderNo?: string
  requestId?: string
  subject?: string
  topic?: string
}
```

响应：

```ts
{
  caseNo?: string
  created?: boolean
}
```

### POST /cs/contact-token

联系客服令牌（打开外部客服工具时带上；只含买家与订单号，24 小时有效）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 查询 | string | 否 |  |

响应：

```ts
{
  expiresAt?: string（ISO-8601 时间）
  orderNo?: string
  token?: string
}
```

### POST /cs/reports

举报违禁 / 仿冒商品或提交版权、商标侵权通知（免登录；按 IP 与邮箱限频，启用人机验证时须带令牌；幂等键 requestId 或 Idempotency-Key）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  accuracyStatement?: boolean
  address?: string
  challengeToken?: string
  description?: string
  email?: string
  goodFaithStatement?: boolean
  infringingUrls?: string[]
  kind?: string
  name?: string
  offerIds?: string[]
  phone?: string
  requestId?: string
  signature?: string
  workDescription?: string
}
```

响应：

```ts
{
  caseNo?: string
  caseType?: string
  created?: boolean
}
```

## 帮助中心

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/help/articles` | 帮助中心目录 |
| GET | `/help/articles/{slug}` | 帮助文章（当前生效版本） |
| GET | `/policies/{slug}` | 政策页当前生效版本（取不到时 buyer-web 回退静态内容） |

### GET /help/articles

帮助中心目录

响应：

```ts
{
  category?: string
  slug?: string
  title?: string
  updatedAt?: string（ISO-8601 时间）
}[]
```

### GET /help/articles/{slug}

帮助文章（当前生效版本）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `slug` | 路径 | string | 是 |  |

响应：

```ts
{
  body?: string
  category?: string
  effectiveAt?: string（ISO-8601 时间）
  slug?: string
  title?: string
  versionNo?: number
}
```

### GET /policies/{slug}

政策页当前生效版本（取不到时 buyer-web 回退静态内容）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `slug` | 路径 | string | 是 |  |

响应：

```ts
{
  body?: string
  effectiveAt?: string（ISO-8601 时间）
  slug?: string
  title?: string
  versionNo?: number
}
```

## 服务券与凭证

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/credentials` | 我的数字凭证（全部订单，不含凭证内容） |
| POST | `/credentials/{deliveryNo}/view` | 查看凭证内容（须带二次验证令牌；首次查看后不再支持无理由退款） |
| GET | `/orders/{orderNo}/credentials` | 子单的数字凭证（不含凭证内容） |
| GET | `/orders/{orderNo}/vouchers` | 子单的服务券（订单详情） |
| GET | `/vouchers` | 我的服务券：ACTIVE（待使用）/ USED（已用完）/ CLOSED（已过期或已退款）/ ALL |
| GET | `/vouchers/{voucherNo}` | 服务券详情：适用门店与核销记录 |
| POST | `/vouchers/{voucherNo}/redeem-token` | 动态核销码（二维码内容，约 90 秒有效，页面每 60 秒刷新）与 8 位备用码 |

### GET /credentials

我的数字凭证（全部订单，不含凭证内容）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 20 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    deliveryNo?: string
    firstViewedAt?: string（ISO-8601 时间）
    itemId?: string
    orderNo?: string
    sentAt?: string（ISO-8601 时间）
    status?: string
    title?: string
    viewable?: boolean
  }[]
  page?: number
  size?: number
  total?: number
}
```

### POST /credentials/{deliveryNo}/view

查看凭证内容（须带二次验证令牌；首次查看后不再支持无理由退款）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `deliveryNo` | 路径 | string | 是 |  |

请求体：

```ts
{
  verificationToken?: string
}
```

响应：

```ts
{
  deliveryNo?: string
  firstViewedAt?: string（ISO-8601 时间）
  secret?: string
  title?: string
  viewCount?: number
}
```

### GET /orders/{orderNo}/credentials

子单的数字凭证（不含凭证内容）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  deliveryNo?: string
  firstViewedAt?: string（ISO-8601 时间）
  itemId?: string
  orderNo?: string
  sentAt?: string（ISO-8601 时间）
  status?: string
  title?: string
  viewable?: boolean
}[]
```

### GET /orders/{orderNo}/vouchers

子单的服务券（订单详情）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  allStores?: boolean
  createdAt?: string（ISO-8601 时间）
  expiredUses?: number
  frozenUses?: number
  itemId?: string
  orderNo?: string
  redeemable?: boolean
  refundPolicy?: string
  refundedUses?: number
  refunding?: boolean
  remainingUses?: number
  status?: string
  title?: string
  totalUses?: number
  usedUses?: number
  validFrom?: string（ISO-8601 时间）
  validTo?: string（ISO-8601 时间）
  voucherNo?: string
}[]
```

### GET /vouchers

我的服务券：ACTIVE（待使用）/ USED（已用完）/ CLOSED（已过期或已退款）/ ALL

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `tab` | 查询 | string，缺省 "ACTIVE" | 否 |  |
| `page` | 查询 | number，缺省 1 | 否 |  |
| `size` | 查询 | number，缺省 20 | 否 | Page size, at most 50; larger values are truncated to 50. |

响应：

```ts
{
  items?: {
    allStores?: boolean
    createdAt?: string（ISO-8601 时间）
    expiredUses?: number
    frozenUses?: number
    itemId?: string
    orderNo?: string
    redeemable?: boolean
    refundPolicy?: string
    refundedUses?: number
    refunding?: boolean
    remainingUses?: number
    status?: string
    title?: string
    totalUses?: number
    usedUses?: number
    validFrom?: string（ISO-8601 时间）
    validTo?: string（ISO-8601 时间）
    voucherNo?: string
  }[]
  page?: number
  size?: number
  total?: number
}
```

### GET /vouchers/{voucherNo}

服务券详情：适用门店与核销记录

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `voucherNo` | 路径 | string | 是 |  |

响应：

```ts
{
  redemptions?: {
    redeemedAt?: string（ISO-8601 时间）
    redemptionNo?: string
    reversedAt?: string（ISO-8601 时间）
    storeName?: string
    uses?: number
  }[]
  stores?: {
    address?: string
    id?: string
    name?: string
    timezone?: string
  }[]
  voucher?: {
    allStores?: boolean
    createdAt?: string（ISO-8601 时间）
    expiredUses?: number
    frozenUses?: number
    itemId?: string
    orderNo?: string
    redeemable?: boolean
    refundPolicy?: string
    refundedUses?: number
    refunding?: boolean
    remainingUses?: number
    status?: string
    title?: string
    totalUses?: number
    usedUses?: number
    validFrom?: string（ISO-8601 时间）
    validTo?: string（ISO-8601 时间）
    voucherNo?: string
  }
}
```

### POST /vouchers/{voucherNo}/redeem-token

动态核销码（二维码内容，约 90 秒有效，页面每 60 秒刷新）与 8 位备用码

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `voucherNo` | 路径 | string | 是 |  |

响应：

```ts
{
  backupCode?: string
  expiresAt?: string（ISO-8601 时间）
  refreshAfterSeconds?: number
  token?: string
  voucherNo?: string
}
```

## 服务单（送装）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/service-orders/{workOrderNo}` | 服务工单详情 |
| POST | `/service-orders/{workOrderNo}/schedule` | 预约或改约（Idempotency-Key 幂等） |
| GET | `/service-orders/{workOrderNo}/slots` | 可约时段 |

### GET /service-orders/{workOrderNo}

服务工单详情

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `workOrderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  addressLine?: string
  noShowCount?: number
  proofs?: {
    at?: string（ISO-8601 时间）
    proofType?: string
    url?: string
  }[]
  technicianMaskedPhone?: string
  timeline?: {
    action?: string
    at?: string（ISO-8601 时间）
    status?: string
  }[]
  workOrder?: {
    bookable?: boolean
    cancelReason?: string
    completedAt?: string（ISO-8601 时间）
    failReason?: string
    itemId?: string
    onHold?: boolean
    orderNo?: string
    providerName?: string
    redoOf?: string
    reschedulable?: boolean
    scheduledDate?: string
    serviceType?: string
    status?: string
    technicianName?: string
    timeZone?: string
    title?: string
    windowCode?: string
    windowEnd?: string
    windowStart?: string
    workOrderNo?: string
  }
}
```

### POST /service-orders/{workOrderNo}/schedule

预约或改约（Idempotency-Key 幂等）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `workOrderNo` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  slotId?: string
}
```

响应：

```ts
{
  bookable?: boolean
  cancelReason?: string
  completedAt?: string（ISO-8601 时间）
  failReason?: string
  itemId?: string
  onHold?: boolean
  orderNo?: string
  providerName?: string
  redoOf?: string
  reschedulable?: boolean
  scheduledDate?: string
  serviceType?: string
  status?: string
  technicianName?: string
  timeZone?: string
  title?: string
  windowCode?: string
  windowEnd?: string
  windowStart?: string
  workOrderNo?: string
}
```

### GET /service-orders/{workOrderNo}/slots

可约时段

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `workOrderNo` | 路径 | string | 是 |  |
| `from` | 查询 | string（日期） | 否 |  |
| `days` | 查询 | number，缺省 21 | 否 |  |

响应：

```ts
{
  available?: boolean
  date?: string
  end?: string
  slotId?: string
  start?: string
  timeZone?: string
  windowCode?: string
}[]
```

## 召回

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/account/recalls` | 我受召回影响的商品（含已系统退款与已领取的） |
| POST | `/account/recalls/claims` | 领取召回补救（退款免退货 / 换新 / 维修）；requestId 或 Idempotency-Key 幂等 |
| GET | `/recalls` | 召回公告列表（进行中在前） |
| GET | `/recalls/{recallNo}` | 召回公告详情 |

### GET /account/recalls

我受召回影响的商品（含已系统退款与已领取的）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `recallNo` | 查询 | string | 否 |  |

响应：

```ts
{
  aftersaleNo?: string
  aftersaleStatus?: "INTERCEPTING" | "WAIT_SELLER_AUDIT" | "WAIT_BUYER_RETURN" | "WAIT_SELLER_RECEIVE" | "REJECTED" | "INTERVENING" | "REFUNDING" | "REFUNDED" | "RESHIPPING" | "RESHIPPED" | "CLOSED"
  caseNo?: string
  claimable?: boolean
  claimedAt?: string（ISO-8601 时间）
  claimedRemedy?: string
  createdAt?: string（ISO-8601 时间）
  itemId?: string
  itemTitle?: string
  orderNo?: string
  recallNo?: string
  recallTitle?: string
  remedy?: string
  status?: "ELIGIBLE" | "AUTO_REFUND" | "CLAIMED" | "SKIPPED"
}[]
```

### POST /account/recalls/claims

领取召回补救（退款免退货 / 换新 / 维修）；requestId 或 Idempotency-Key 幂等

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  choice?: string
  itemId?: string
  recallNo?: string
  requestId?: string
}
```

响应：

```ts
{
  aftersaleNo?: string
  aftersaleStatus?: "INTERCEPTING" | "WAIT_SELLER_AUDIT" | "WAIT_BUYER_RETURN" | "WAIT_SELLER_RECEIVE" | "REJECTED" | "INTERVENING" | "REFUNDING" | "REFUNDED" | "RESHIPPING" | "RESHIPPED" | "CLOSED"
  caseNo?: string
  claimable?: boolean
  claimedAt?: string（ISO-8601 时间）
  claimedRemedy?: string
  createdAt?: string（ISO-8601 时间）
  itemId?: string
  itemTitle?: string
  orderNo?: string
  recallNo?: string
  recallTitle?: string
  remedy?: string
  status?: "ELIGIBLE" | "AUTO_REFUND" | "CLAIMED" | "SKIPPED"
}
```

### GET /recalls

召回公告列表（进行中在前）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `limit` | 查询 | number，缺省 20 | 否 |  |

响应：

```ts
{
  closedAt?: string（ISO-8601 时间）
  cpscRef?: string
  hazard?: string
  noticeText?: string
  noticeUrl?: string
  openedAt?: string（ISO-8601 时间）
  products?: {
    mainImage?: string
    productId?: string
    title?: string
  }[]
  recallNo?: string
  remedy?: "REFUND" | "REPLACE" | "REPAIR"
  status?: "OPEN" | "CLOSED"
  title?: string
}[]
```

### GET /recalls/{recallNo}

召回公告详情

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `recallNo` | 路径 | string | 是 |  |

响应：

```ts
{
  closedAt?: string（ISO-8601 时间）
  cpscRef?: string
  hazard?: string
  noticeText?: string
  noticeUrl?: string
  openedAt?: string（ISO-8601 时间）
  products?: {
    mainImage?: string
    productId?: string
    title?: string
  }[]
  recallNo?: string
  remedy?: "REFUND" | "REPLACE" | "REPAIR"
  status?: "OPEN" | "CLOSED"
  title?: string
}
```

## 隐私权利

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/privacy/consents` | 保存 Cookie 同意（分析 / 广告）；带 Sec-GPC: 1 时广告与出售共享记为拒绝（来源 GPC） |
| GET | `/privacy/requests` | 我的隐私请求（最近 50 条） |
| POST | `/privacy/requests` | 提交隐私权利请求：游客只能退出出售 / 共享（OPT_OUT_SALE），访问 / 删除 / 更正 / 导出须登录；幂等键 requestId |
| GET | `/privacy/requests/{requestNo}/export` | 下载访问 / 导出请求的数据（JSON，完成后 30 天内；只能下载自己的请求） |

### POST /privacy/consents

保存 Cookie 同意（分析 / 广告）；带 Sec-GPC: 1 时广告与出售共享记为拒绝（来源 GPC）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Sec-GPC` | 请求头 | string | 否 |  |

请求体：

```ts
{
  advertising?: boolean
  analytics?: boolean
  source?: string
  textVersion?: string
  visitorId?: string
}
```

响应：

```ts
{
  advertising?: boolean
  analytics?: boolean
  gpc?: boolean
}
```

### GET /privacy/requests

我的隐私请求（最近 50 条）

响应：

```ts
{
  completedAt?: string（ISO-8601 时间）
  downloadable?: boolean
  dueAt?: string（ISO-8601 时间）
  receivedAt?: string（ISO-8601 时间）
  requestNo?: string
  status?: string
  type?: string
  verificationStatus?: string
}[]
```

### POST /privacy/requests

提交隐私权利请求：游客只能退出出售 / 共享（OPT_OUT_SALE），访问 / 删除 / 更正 / 导出须登录；幂等键 requestId

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Sec-GPC` | 请求头 | string | 否 |  |

请求体：

```ts
{
  jurisdiction?: string
  requestId?: string
  type?: string
  visitorId?: string
}
```

响应：

```ts
{
  dueAt?: string（ISO-8601 时间）
  requestNo?: string
  status?: string
}
```

### GET /privacy/requests/{requestNo}/export

下载访问 / 导出请求的数据（JSON，完成后 30 天内；只能下载自己的请求）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `requestNo` | 路径 | string | 是 |  |

响应：

```ts
{
  account?: {
    addresses?: {
      city?: string
      country?: string
      isDefault?: boolean
      latitude?: string
      line1?: string
      line2?: string
      longitude?: string
      phone?: string
      postalCode?: string
      receiverName?: string
      region?: string
    }[]
    consents?: {
      createdAt?: string（ISO-8601 时间）
      purpose?: string
      source?: string
      status?: string
      textVersion?: string
    }[]
    generatedAt?: string（ISO-8601 时间）
    privacyRequests?: {
      completedAt?: string（ISO-8601 时间）
      dueAt?: string（ISO-8601 时间）
      receivedAt?: string（ISO-8601 时间）
      requestNo?: string
      status?: "RECEIVED" | "IN_PROGRESS" | "COMPLETED" | "REJECTED"
      type?: "ACCESS" | "DELETE" | "CORRECT" | "EXPORT" | "OPT_OUT_SALE"
      verificationStatus?: string
    }[]
    profile?: {
      createdAt?: string（ISO-8601 时间）
      email?: string
      lastLoginAt?: string（ISO-8601 时间）
      nickname?: string
      phone?: string
      registerSource?: string
      termsVersion?: string
      userId?: number
    }
    requestNo?: string
    sessions?: {
      createdAt?: string（ISO-8601 时间）
      deviceLabel?: string
      ipRegion?: string
      lastSeenAt?: string（ISO-8601 时间）
      revokedAt?: string（ISO-8601 时间）
    }[]
  }
  favorites?: {
    product?: string
    productId?: string
    savedAt?: string（ISO-8601 时间）
  }[]
  generatedAt?: string（ISO-8601 时间）
  messages?: {
    body?: string
    createdAt?: string（ISO-8601 时间）
    read?: boolean
    title?: string
  }[]
  notificationPreferences?: {
    category?: string
    channel?: string
    optedIn?: boolean
    source?: string
    updatedAt?: string（ISO-8601 时间）
  }[]
  orders?: {
    createdAt?: string（ISO-8601 时间）
    items?: string[]
    orderNo?: string
    parentOrderNo?: string
    payAmount?: string
    status?: string
  }[]
  recentlyViewed?: {
    product?: string
    productId?: string
    viewedAt?: string（ISO-8601 时间）
  }[]
  requestNo?: string
  returns?: {
    aftersaleNo?: string
    createdAt?: string（ISO-8601 时间）
    orderNo?: string
    refundTotal?: string
    status?: string
    type?: string
  }[]
  reviews?: {
    content?: string
    createdAt?: string（ISO-8601 时间）
    followUp?: boolean
    product?: string
    publishedAt?: string（ISO-8601 时间）
    rating?: number
    reviewId?: string
    status?: string
  }[]
  savedPaymentMethods?: {
    brand?: string
    expMonth?: number
    expYear?: number
    last4?: string
    method?: string
  }[]
  serviceProofs?: {
    at?: string（ISO-8601 时间）
    fileUrl?: string
    orderNo?: string
    proofType?: string
    workOrderNo?: string
  }[]
  stockAlerts?: {
    expiresAt?: string（ISO-8601 时间）
    notifiedAt?: string（ISO-8601 时间）
    offerId?: string
    product?: string
    productId?: string
    status?: string
    subscribedAt?: string（ISO-8601 时间）
  }[]
  supportRequests?: {
    caseNo?: string
    complaint?: {
      description?: string
      evidenceFiles?: string[]
      reason?: string
      ruledAt?: string（ISO-8601 时间）
      ruling?: string
      rulingReason?: string
      target?: string
    }
    createdAt?: string（ISO-8601 时间）
    orderNo?: string
    status?: string
    subject?: string
    type?: string
  }[]
}
```

## 埋点

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/analytics/aid` | 当前浏览器的匿名访客 id（yy_aid，只回显请求 Cookie；不缓存） |
| POST | `/analytics/touchpoints` | 记录落地触点（买家站服务端调用）：tracking = 开关打开且未退出追踪；站内跳转或 30 分钟内同源重复时 recorded = false |
| GET | `/orders/{orderNo}/source-survey` | 支付后来源问卷是否应展示（同一父单只问一次） |
| POST | `/orders/{orderNo}/source-survey` | 回答或跳过（SKIPPED）支付后来源问卷；答案写到父单下每个子单，再次提交 ANA_SURVEY_ANSWERED |

### GET /analytics/aid

当前浏览器的匿名访客 id（yy_aid，只回显请求 Cookie；不缓存）

响应：

```ts
{
  anonId?: string
}
```

### POST /analytics/touchpoints

记录落地触点（买家站服务端调用）：tracking = 开关打开且未退出追踪；站内跳转或 30 分钟内同源重复时 recorded = false

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `Sec-GPC` | 请求头 | string | 否 |  |

请求体：

```ts
{
  anonId?: string
  landingType?: string
  occurredAt?: string（ISO-8601 时间）
  referrerHost?: string
  utmCampaign?: string
  utmContent?: string
  utmId?: string
  utmMedium?: string
  utmSource?: string
}
```

响应：

```ts
{
  recorded?: boolean
  tracking?: boolean
}
```

### GET /orders/{orderNo}/source-survey

支付后来源问卷是否应展示（同一父单只问一次）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  answer?: string
  parentOrderNo?: string
  show?: boolean
}
```

### POST /orders/{orderNo}/source-survey

回答或跳过（SKIPPED）支付后来源问卷；答案写到父单下每个子单，再次提交 ANA_SURVEY_ANSWERED

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |
| `Idempotency-Key` | 请求头 | string | 否 |  |

请求体：

```ts
{
  answer?: string
  otherText?: string
}
```

响应：

```ts
{
  answer?: string
  parentOrderNo?: string
  show?: boolean
}
```

## 推广落地页

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/growth/bio` | 主页链接页（全部 Instagram / TikTok 账号） |
| GET | `/growth/bio/{handle}` | 主页链接页（按账号名，忽略大小写与 @） |

### GET /growth/bio

主页链接页（全部 Instagram / TikTok 账号）

响应：

```ts
{
  displayName?: string
  entries?: {
    endsAt?: string（ISO-8601 时间）
    entryId?: string
    imageUrl?: string
    title?: string
    url?: string
  }[]
  handle?: string
}
```

### GET /growth/bio/{handle}

主页链接页（按账号名，忽略大小写与 @）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `handle` | 路径 | string | 是 |  |

响应：

```ts
{
  displayName?: string
  entries?: {
    endsAt?: string（ISO-8601 时间）
    entryId?: string
    imageUrl?: string
    title?: string
    url?: string
  }[]
  handle?: string
}
```

## 浏览器安全上报

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/csp-reports` |  |

### POST /csp-reports

请求体：

```ts
string
```

响应：无内容。

## buyer-group-sale

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/group-sales/{code}` | 群选页（按分享码；价格为商品现价；码无效 GRW_GROUP_SALE_NOT_FOUND） |
| POST | `/group-sales/{code}/opens` | 记一次打开（进入页面时调一次，失败不用重试） |
| GET | `/group-sales/{code}/purchases` | 本群购买记录（已付款、没退完的订单，最新在前，最多 50 条；不含买家身份） |

### GET /group-sales/{code}

群选页（按分享码；价格为商品现价；码无效 GRW_GROUP_SALE_NOT_FOUND）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `code` | 路径 | string | 是 |  |

响应：

```ts
{
  cardImageUrl?: string
  code?: string
  deliveryModes?: string[]
  endsAt?: string（ISO-8601 时间）
  items?: {
    available?: boolean
    familyId?: string
    imageUrl?: string
    offerId?: string
    price?: {
      amount?: string
      currency?: string
    }
    priceVaries?: boolean
    productId?: string
    singleOffer?: boolean
    strikePrice?: {
      amount?: string
      currency?: string
    }
    title?: string
  }[]
  open?: boolean
  pickupStore?: {
    businessHours?: { [key: string]: string[] }
    city?: string
    district?: string
    latitude?: string
    line1?: string
    longitude?: string
    name?: string
    readyAt?: string（ISO-8601 时间）
    storeId?: string
  }
  title?: string
}
```

### POST /group-sales/{code}/opens

记一次打开（进入页面时调一次，失败不用重试）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `code` | 路径 | string | 是 |  |

响应：无内容。

### GET /group-sales/{code}/purchases

本群购买记录（已付款、没退完的订单，最新在前，最多 50 条；不含买家身份）

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `code` | 路径 | string | 是 |  |
| `limit` | 查询 | number，缺省 20 | 否 |  |

响应：

```ts
{
  records?: {
    items?: {
      quantity?: string
      title?: string
    }[]
    paidAt?: string（ISO-8601 时间）
    seq?: number
  }[]
  total?: number
}
```

## buyer-instant

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/orders/{orderNo}/rider` | 骑手姓名、电话与位置：骑手接单后到送达前有；没有时 found = false。买家点“联系骑手”时才调，不要轮询 |

### GET /orders/{orderNo}/rider

骑手姓名、电话与位置：骑手接单后到送达前有；没有时 found = false。买家点“联系骑手”时才调，不要轮询

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  found?: boolean
  latitude?: string
  longitude?: string
  name?: string
  phone?: string
}
```

## buyer-pickup

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/orders/{orderNo}/pickup-code` | 取货码：动态二维码内容（约 90 秒有效，页面每 60 秒刷新）与 8 位数字码；只在可取货时返回，否则 FUL_PICKUP_NOT_ALLOWED |
| GET | `/pickups/{token}` | 扫包裹标签后查看本人的包裹（不出库）；不是本人的 FUL_PICKUP_NOT_YOURS，标签无效 FUL_PICKUP_LABEL_INVALID。block 不为空表示现在不能自助取走 |
| POST | `/pickups/{token}/confirm` | 确认取走：出库并完成交货；重复确认返回同一结果；不能自助取走时 FUL_PICKUP_NOT_ALLOWED |

### GET /orders/{orderNo}/pickup-code

取货码：动态二维码内容（约 90 秒有效，页面每 60 秒刷新）与 8 位数字码；只在可取货时返回，否则 FUL_PICKUP_NOT_ALLOWED

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `orderNo` | 路径 | string | 是 |  |

响应：

```ts
{
  code?: string
  expiresAt?: string（ISO-8601 时间）
  pickupNo?: string
  refreshAfterSeconds?: number
  token?: string
}
```

### GET /pickups/{token}

扫包裹标签后查看本人的包裹（不出库）；不是本人的 FUL_PICKUP_NOT_YOURS，标签无效 FUL_PICKUP_LABEL_INVALID。block 不为空表示现在不能自助取走

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `token` | 路径 | string | 是 |  |

响应：

```ts
{
  block?: string
  businessHours?: { [key: string]: string[] }
  items?: {
    quantity?: string
    title?: string
  }[]
  orderNo?: string
  packageCount?: number
  payAmount?: {
    amount?: string
    currency?: string
  }
  pickedUpAt?: string（ISO-8601 时间）
  pickupNo?: string
  staffedHours?: { [key: string]: string[] }
  storeName?: string
  storePhone?: string
}
```

### POST /pickups/{token}/confirm

确认取走：出库并完成交货；重复确认返回同一结果；不能自助取走时 FUL_PICKUP_NOT_ALLOWED

| 参数 | 位置 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- | --- |
| `token` | 路径 | string | 是 |  |

响应：

```ts
{
  block?: string
  businessHours?: { [key: string]: string[] }
  items?: {
    quantity?: string
    title?: string
  }[]
  orderNo?: string
  packageCount?: number
  payAmount?: {
    amount?: string
    currency?: string
  }
  pickedUpAt?: string（ISO-8601 时间）
  pickupNo?: string
  staffedHours?: { [key: string]: string[] }
  storeName?: string
  storePhone?: string
}
```
