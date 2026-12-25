# 零售邮件服务商：Amazon SES（Resend 作备用，未启用）

美国站的零售邮件（验证码、订单与售后通知、营销）只经一个 SMTP 连接 `smtp-main`（接入包 `messaging-smtp`）发出。换服务商只换 secrets 文件里的
`MAIL_HOST` / `MAIL_USERNAME` / `MAIL_PASSWORD`，不改代码。退信与投诉回调由各家的接入包解析（消息契约 1.1 回调端口），写进抑制名单。

决定（2026-12-24）：jack 先定 SES 为主、Resend 过渡；当天改为**统一走 SES**，不用 Resend 过渡。Resend 的回调接入包（`messaging-resend`）与连接
`resend-main` 留在代码里、不启用（没有签名密钥时它的回调一律 400，不影响发信），SES 出问题时可按第 5 节改用。

现状（2026-12-24）：域名身份 `vsgoods.com` 已验证（Easy DKIM、MAIL FROM `bounce.vsgoods.com`）；账号级抑制名单已开（退信与投诉）；**出沙箱已批准**
（2026-12-24 12:46 UTC，工单 179785913500879）：us-east-1 每 24 小时 50,000 封、每秒 14 封，可以发给任意地址。

## 1. 连接参数

| | Amazon SES（主用） | Resend（备用，未启用） |
|---|---|---|
| `MAIL_HOST` | `email-smtp.us-east-1.amazonaws.com` | `smtp.resend.com` |
| `MAIL_PORT` / STARTTLS | 587 / 开 | 587 / 开 |
| `MAIL_USERNAME` / `MAIL_PASSWORD` | SES 的 SMTP 凭证（第 2 节，不是控制台登录名，也不是普通 AccessKey） | `resend` / 只有发信权限的 API Key |
| 回调地址 | `https://hooks.vsgoods.com/webhooks/messaging/ses/ses-main` | `https://hooks.vsgoods.com/webhooks/messaging/resend/resend-main` |
| 回调凭证 | 不需要（SNS 用 AWS 证书签名）；`prod.env` 的 `SES_FEEDBACK_TOPIC_ARN` 写主题 ARN | 签名密钥 `whsec_…` → `SHOP_SECRET_PROD_RESEND_WEBHOOK_SECRET` |
| 每日上限 | 50,000 封 / 天、14 封 / 秒（2026-12-24 出沙箱；以控制台“Account dashboard”为准） | 免费版 100 封 |

`MAIL_DAILY_VOLUME_WARN`（`prod.env`，传给 lgtm）是“当天发送量接近上限”告警的阈值，取“配额的 80%”与“预计峰值的 10 倍”中较小的：现在配额 50,000、首年预计峰值约 500 封 / 天，取 **5000**——既远低于配额，也能及早发现程序循环发信。业务量涨上来后按同样规则调。

## 2. jack：SES 批下来之后（约 15 分钟）

1. 告诉 Claude 审核结果，并在 SES → Account dashboard 看新配额（每日上限、每秒速率）。
2. SES → SMTP settings → Create SMTP credentials：IAM 用户名填 `shop-ses-smtp`，其余缺省。页面只显示一次 SMTP 用户名和密码，存进 Roo 出海空间凭证库
   （标题“SES SMTP shop-ses-smtp”，用户名 = SMTP 用户名，密码 = SMTP 密码），不发聊天。
3. CloudFormation（us-east-1）→ 创建堆栈 → 上传 `deploy/aws/ses-feedback.json`，堆栈名 `shop-ses-feedback`，参数保持缺省（`Subscribe=false`）。模板建 SNS 主题 `shop-ses-feedback`（不加密：jack 2026-12-24 定，访问策略只允许本账号的 SES 发布）、配置集 `shop-retail` 和退信、投诉事件目标。
   建好后“输出”页的 `TopicArn` 发给 Claude（不是机密）。
4. SES → Identities → `vsgoods.com` → Configuration set 页签 → Edit → 勾选“Assign a default configuration set”，选 `shop-retail`，保存。
   这样 SMTP 发出的邮件不用带额外的头也会产生退信、投诉事件。

第 3、4 步不依赖审核结果，正式机建好前也可以先做（主题与配置集不收费，没有邮件时没有费用）。

## 3. Claude：接上回调（正式机彩排或切正式时）

1. `prod.env`：`SES_FEEDBACK_TOPIC_ARN=<TopicArn>`（`MAIL_DAILY_VOLUME_WARN` 已是 5000，见第 1 节）。
2. 正式机 `prod.secrets`：`MAIL_HOST=email-smtp.us-east-1.amazonaws.com`、`MAIL_USERNAME` / `MAIL_PASSWORD` 用第 2 节的 SMTP 凭证（由 jack 从 Roo 填，或同意后由 Claude 从 Roo 取）。
3. 部署，确认 `https://hooks.vsgoods.com/webhooks/messaging/ses/ses-main` 从公网可达（`hooks` 子域不经 Cloudflare Access）。
4. 请 jack 把堆栈 `shop-ses-feedback` 的参数 `Subscribe` 改成 `true`（更新堆栈）。SNS 推一条 SubscriptionConfirmation，接入包验签后自动访问 SubscribeURL，
   SNS → Subscriptions 里状态变为 Confirmed。没变时看 web 日志 `ses webhook`，修好后在控制台点“Request confirmation”。
5. 发一封验证码邮件到自己的邮箱；再用 SES 的邮箱模拟器 `bounce@simulator.amazonses.com` 发一封，确认 `shop_messaging_feedback_total{provider="ses",type="HARD_BOUNCE"}` 加 1、抑制名单多一行。

验签规则：按 SignatureVersion 1 / 2 用 SigningCertURL 的证书验，证书地址只接受 `https://sns.<区域>.amazonaws.com/….pem`；主题不是 `SES_FEEDBACK_TOPIC_ARN` 的消息一律拒绝。
只把永久退信（`bounceType = Permanent`）与投诉写进平台抑制名单；软退信、送达等回 200 并忽略。SES 账号级抑制名单是第二道保护，两者并存。

## 4. 沙箱期间（已不适用：2026-12-24 已出沙箱，留作参考）

- 只能发给已验证的地址：彩排时在 SES → Identities 加几个测试邮箱（每个要点一次验证链接），否则验证码邮件会被 SES 拒绝（554，按地址错误记终态）。
- 每天 200 封：彩排够用；正式上线前必须出沙箱，否则陌生买家收不到验证码。

## 5. 备用：改用 Resend（SES 被暂停或长时间故障时）

1. Resend 后台验证发件域 `vsgoods.com`（按提示在 Cloudflare 加记录），建只有发信权限的 API Key 存 Roo。
2. 正式机换三个 `MAIL_*`（见第 1 节），`MAIL_DAILY_VOLUME_WARN` 改为 80（免费版）或付费档的 80%，重启 web 与 worker、重建 lgtm。
3. Resend → Webhooks 加回调地址（见第 1 节），只勾 `email.bounced`、`email.complained`；签名密钥写 `SHOP_SECRET_PROD_RESEND_WEBHOOK_SECRET`，重启 web。验签按 Svix 规则（5 分钟时间窗）。
4. 切回 SES 时反过来换 `MAIL_*`，Resend 的回调保留到切换前的邮件不再有退信为止。

## 6. 额度用满与告警

见 `docs/runbook/incidents.md`“邮件额度与退信投诉”。要点：额度类拒绝（每日上限、限流，含 SES 的 554 额度）按临时故障处理、不当地址错误，事件邮件次日补发；验证码只试一次但会告警，不会静默丢弃。告警邮件走 Grafana 的 `GF_SMTP_*`，不要和零售邮件共用同一个有上限的账号。
