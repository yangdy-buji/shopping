# shop-plugin-messaging-aliyun-sms — 阿里云短信接入包

> 规格：中国站 23 页 §5.9 第 1 条；设计变更 `docs/design-changes/cn-site.md` cn-#12、cn-#27；如何建包见 `plugins/CLAUDE.md`；运维 `docs/runbook/cn-aliyun-sms.md`。

## 职责
实现 `shop-spi-messaging` 的 `MessagingProvider`（包 code `messaging-aliyun-sms`，提供方 code `aliyun-sms` = 路由键 `shop.messaging.routes.sms` 与发送日志 provider，`critical=false`）。只有短信端口（`SMS`）。调阿里云 Dysmsapi `SendSms`（模板短信）：按 `SmsMessage.templateKey` 查阿里云模板号，`params` 作为 `TemplateParam` JSON；`textBody` 不发出。只绑在中国站 `vsshop.2c`（`application-cn.yml`）。

## 连接
- 参数：`sign-name`（必填，已审核的签名）、`templates`（必填，`通知模板编码:阿里云模板号`，逗号分隔，如 `AUTH_OTP:SMS_xxxxxxxx`）、`endpoint`（缺省 `https://dysmsapi.aliyuncs.com`）、`region-id`（缺省 `cn-hangzhou`）、`timeout-ms`（缺省 5000）。
- 凭证：`accessKeyId`、`accessKeySecret`（RAM 子账号，只授 `AliyunDysmsFullAccess` 或更窄）。
- health 只看凭证与签名是否齐全，不访问阿里云。

## 行为要点
- `AliyunRpcSigner`：POP RPC 签名 v1（HMAC-SHA1，`percentEncode` 按 RFC 3986，`StringToSign = METHOD&%2F&编码后的规范查询串`），有文档样例向量测试。
- 号码：`+86` 号码去前缀为 11 位，其他去掉 `+`。
- 分类：`OK` → Accepted；`Throttling*` → RATE_LIMITED；AccessKey / 签名错误 → AUTH_FAILED；`isv.AMOUNT_NOT_ENOUGH` → QUOTA_EXHAUSTED；`isv.ACCOUNT_ABNORMAL` → 停用；`isp.*`、5xx、超时、连接失败 → RETRYABLE；其余 `isv.*` 与 4xx → `Rejected`；没有模板映射 → `Rejected`。
- 日志与异常消息只有阿里云返回码与请求号，不含手机号与验证码。

## 依赖
provided：shop-spi-messaging、bmf、slf4j-api。私有：Jackson 3（`tools.jackson.core`）。不引阿里云 SDK。

## 测试
- `AliyunSmsMessagingProviderTckTest`（消息 TCK，录制服务器 `TaxStubServer`）、`AliyunSmsProviderTest`、`AliyunRpcSignerTest`
- 从 zip 加载、经运行时调用：app `cnsite.CnSiteIntegrationTest`（本地阿里云桩，手机号注册登录全链路）
