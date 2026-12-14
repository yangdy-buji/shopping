# shop-plugin-messaging-aliyun-sms — 阿里云短信

| 项 | 值 |
|---|---|
| 包 code | `messaging-aliyun-sms` |
| 提供方 | `aliyun-sms`（也是短信路由键） |
| 契约 | `shop-spi-messaging` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
中国站短信：调用阿里云 Dysmsapi `SendSms` 发模板短信，主要用于手机号验证码登录（登录方式 `phone-otp`）。按通知模板编码查阿里云模板号，参数作为 `TemplateParam` 发出。只有短信端口。

## 启用条件
| 条件 | 说明 |
|---|---|
| Profile | `cn`。美国站与 B2B 站不绑定（美国站短信路由缺省为空，没有短信供应商） |
| 站点 / 身份 | `vsshop.2c` 的 `messaging.providers: [smtp, aliyun-sms]`，连接 `aliyun-sms-main` |
| 路由 | `shop.messaging.routes.sms` ← `SMS_PROVIDER`（profile `cn` 缺省 `aliyun-sms`） |
| 凭证（secrets 文件） | `accessKeyId` → `SHOP_SECRET_<环境>_ALIYUN_SMS_ACCESS_KEY_ID`；`accessKeySecret` → `SHOP_SECRET_<环境>_ALIYUN_SMS_ACCESS_KEY_SECRET`（RAM 子账号，只授发短信权限；可用 `ALIYUN_SMS_*_REF` 改引用） |
| 必填参数 | `ALIYUN_SMS_SIGN_NAME`（已审核的签名）、`ALIYUN_SMS_TEMPLATES`（`通知模板编码:阿里云模板号`，逗号分隔，如 `AUTH_OTP:SMS_xxxxxxxx`） |
| 可选参数 | `ALIYUN_SMS_ENDPOINT`（缺省 `https://dysmsapi.aliyuncs.com`）、`ALIYUN_SMS_REGION`（`cn-hangzhou`）、`ALIYUN_SMS_TIMEOUT_MS`（5000）、`ALIYUN_SMS_ENVIRONMENT`（缺省 `SANDBOX`） |
| 外部前提 | 阿里云账号、短信签名与模板审核通过（依赖中国主体与 ICP 备案，C5-1e） |

## 未启用或不可用时
- 凭证或签名不齐：health 为 DOWN。没有模板映射的消息直接被拒，不发出。
- 包加载失败：应用照常启动，短信发不出，手机号验证码登录不可用。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 运维：[`docs/runbook/cn-aliyun-sms.md`](../../docs/runbook/cn-aliyun-sms.md)
