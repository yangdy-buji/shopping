# shop-plugin-messaging-smtp — SMTP 邮件

| 项 | 值 |
|---|---|
| 包 code | `messaging-smtp` |
| 提供方 | `smtp`（也是邮件路由键与发送日志里的 provider） |
| 契约 | `shop-spi-messaging` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
所有站点的邮件发送（事务类与营销类，纯文本 / HTML / 附加邮件头）。本地与 dev 指 Mailpit，生产指 SES 的 SMTP 端点。没有短信端口。JavaMail（Angus Mail）只在本包里，平台不再有 Spring 的邮件自动配置。

## 启用条件
三个站点**都绑定**，基本是“常开”的包：

| 站点 / 身份 | 绑定 | 连接 |
|---|---|---|
| 美国站 `vsmall.2c` | `messaging.providers: [smtp]` | `smtp-main` |
| 中国站 `vsshop.2c`（profile `cn`） | `messaging.providers: [smtp, aliyun-sms]` | `smtp-main`（Amazon SES，只发员工收的内部通知，不得含买家个人信息，cn-#106） |
| B2B 站 `self.voyageseek.2b` | `messaging.providers: [smtp]` | `B2B_MAIL_CONNECTION` 选：`smtp-b2b-shared`（缺省，与零售同一服务器，只换发件人）/ `smtp-b2b`（独立服务器，只读 `B2B_MAIL_*`）/ `xs-b2b`（经 Pandora RPC 交给 xs 发，**不经本包**） |

| 条件 | 说明 |
|---|---|
| 路由 | `shop.messaging.routes.email` ← `MAIL_PROVIDER`（缺省 `smtp`） |
| 参数（`smtp-main`） | `MAIL_HOST`（缺省 localhost）、`MAIL_PORT`（缺省 1025）、`MAIL_USERNAME`、`MAIL_SMTP_AUTH`（缺省 false）、`MAIL_STARTTLS`（缺省 false）、`MAIL_FROM`、`MAIL_MARKETING_FROM`（空则同 from）、`MAIL_ENVIRONMENT`（缺省 `SANDBOX`） |
| 凭证（`smtp-main`） | `password` ← `MAIL_PASSWORD`（`env:spring.mail.password`；只在 `MAIL_SMTP_AUTH=true` 时读取，缺失为鉴权失败）。也可改成 `secret:<路径>` |
| 参数 / 凭证（`smtp-b2b`） | `B2B_MAIL_HOST`、`B2B_MAIL_PORT`（587）、`B2B_MAIL_USERNAME`、`B2B_MAIL_SMTP_AUTH`、`B2B_MAIL_STARTTLS`、`B2B_MAIL_FROM`、`B2B_MAIL_PASSWORD`；绝不回落到 `MAIL_*` |
| 功能开关 | 无 |

## 未启用或不可用时
- 包被停用或加载失败：应用照常启动，发信抛临时故障，按通知的重投等包恢复（邮件可降级）。
- 邮件路由指向未注册的供应商时启动失败。
- health 只看参数与凭证是否齐全，不连接服务器。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
