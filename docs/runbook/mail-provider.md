# 零售邮件服务商：Resend 与 Amazon SES

美国站的零售邮件（验证码、订单与售后通知、营销）只经一个 SMTP 连接 `smtp-main`（接入包 `messaging-smtp`）发出。换服务商只换 secrets 文件里的
`MAIL_HOST` / `MAIL_USERNAME` / `MAIL_PASSWORD`，不改代码。退信与投诉回调由各家的接入包解析（消息契约 1.1 回调端口），写进抑制名单。

2026-12-24 的决定：SES 出沙箱后为主（有 AWS 抵扣金）；在那之前用 Resend 免费版（每天 100 封）过渡，之后 Resend 作备用。

## 1. 两家的连接参数

| | Resend | Amazon SES |
|---|---|---|
| `MAIL_HOST` | `smtp.resend.com` | `email-smtp.us-east-1.amazonaws.com` |
| `MAIL_PORT` / STARTTLS | 587 / 开 | 587 / 开 |
| `MAIL_USERNAME` | `resend` | SMTP 凭证的用户名（IAM 生成，不是控制台登录名） |
| `MAIL_PASSWORD` | 只有发信权限的 API Key（`re_…`） | SMTP 凭证的密码 |
| 发件域 | Resend 后台验证 `vsgoods.com` | 域名身份 `vsgoods.com` 已验证（DKIM、MAIL FROM `bounce.vsgoods.com`） |
| 回调地址 | `https://hooks.vsgoods.com/webhooks/messaging/resend/resend-main` | `https://hooks.vsgoods.com/webhooks/messaging/ses/ses-main` |
| 回调凭证 | 签名密钥 `whsec_…` → `SHOP_SECRET_PROD_RESEND_WEBHOOK_SECRET` | 不需要（SNS 用 AWS 证书签名）；`SES_FEEDBACK_TOPIC_ARN` 写主题 ARN |
| 每日上限 | 免费版 100 封（每月 3,000） | 沙箱 200 封；出沙箱后按账号配额 |

`MAIL_DAILY_VOLUME_WARN`（compose 传给 lgtm，缺省 80）是“接近上限”告警的阈值：用 Resend 免费版时保持 80，换 SES 后改成配额的 80%。

密钥只存 Roo 凭证库，部署时由 jack 写进正式机 secrets 文件，不进仓库与对话。

## 2. Resend 回调

1. Resend 后台 → Webhooks → Add endpoint：地址见上表，事件只勾 `email.bounced`、`email.complained`。
2. 复制签名密钥（`whsec_` 开头）存 Roo，部署时写 `SHOP_SECRET_PROD_RESEND_WEBHOOK_SECRET`（dev / staging 同理为 `SHOP_SECRET_<环境>_RESEND_WEBHOOK_SECRET`），重启 web。
3. 验签：Svix 规则（`svix-id`、`svix-timestamp`、`svix-signature`，5 分钟时间窗）。验签失败回 400，指标 `shop_messaging_feedback_total{type="invalid"}`。
4. 只把永久退信（`bounce.type = Permanent`）与投诉写进抑制名单；软退信、送达等回 200 并忽略。

## 3. SES 回调（经 SNS）

1. SNS 建标准主题（如 `shop-ses-feedback`，us-east-1），把 ARN 写进 `prod.env` 的 `SES_FEEDBACK_TOPIC_ARN`，部署。
2. SES → Configuration sets 建 `shop-retail`，Event destinations 加 SNS：事件选 Hard bounces（Bounce）与 Complaints，目标为上面的主题；或在域名身份的 Notifications 里把 Bounce、Complaint 发到同一主题。用配置集时 SMTP 发信要带头 `X-SES-CONFIGURATION-SET: shop-retail`，或在身份上设为默认配置集（推荐，不改代码）。
3. 主题建 HTTPS 订阅，地址见上表。SNS 先推一条 SubscriptionConfirmation：接入包验签后自动访问 SubscribeURL 完成确认，控制台里订阅状态变为 Confirmed。
4. 验签：按 SignatureVersion 1 / 2 用 SigningCertURL 的证书验，证书地址只接受 `https://sns.<区域>.amazonaws.com/….pem`；主题不是 `SES_FEEDBACK_TOPIC_ARN` 的消息一律拒绝。
5. 账号级抑制名单（2026-12-24 已开，退信与投诉）是 SES 自己的第二道保护，和平台的抑制名单并存。

## 4. 切换

- **Resend → SES**（SES 出沙箱后）：换 `MAIL_HOST` / `MAIL_USERNAME` / `MAIL_PASSWORD` 为 SES SMTP 凭证，`MAIL_DAILY_VOLUME_WARN` 改为配额的 80%，重启 web 与 worker、重建 lgtm。Resend 的回调保留（切换前发出的邮件还会有退信）。
- **SES → Resend**（SES 被暂停或故障时的备用）：反过来换三个 `MAIL_*`，阈值改回 80。
- 切换后发一封验证码邮件到自己的邮箱确认，并看 `shop_messaging_send_total{channel="email"}` 的 sent 增长。

## 5. 额度用满与告警

见 `docs/runbook/incidents.md`“邮件额度与退信投诉”。要点：额度类拒绝按临时故障处理（不当地址错误），事件邮件次日补发；验证码只试一次但会告警，不会静默丢弃。
