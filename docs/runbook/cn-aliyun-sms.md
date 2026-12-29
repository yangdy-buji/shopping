# 中国站阿里云短信（cn-#27）

中国站买家手机号验证码经接入包 `shop-plugin-messaging-aliyun-sms` 发出（连接 `aliyun-sms-main`，见 `app/src/main/resources/application-cn.yml`）。

## 开通（用户待办）
1. 阿里云账号开通短信服务；申请签名（如 `VS商城`，需营业执照）与验证码模板（变量 `${code}`，如“您的验证码为 ${code}，10 分钟内有效，请勿泄露。”），等审核通过。
2. 建 RAM 子账号，只授短信发送权限，生成 AccessKey。
3. 把 AccessKey 放进中国站的凭据管家（或部署环境的 Secrets）：`<env>/aliyun-sms/access-key-id`、`<env>/aliyun-sms/access-key-secret`（平台按 `secret:` 引用读取）。不要写进仓库、compose 文件或日志。

现状（2026-12-24，cn-#105）：签名“杭州共帆科技”与验证码模板 `SMS_341435017` 可用；RAM 子账号 `shop-cn-sms`，权限策略 `shop-cn-sms-send` 只含 `dysms:SendSms`。

中国站 staging 的密钥由本人存到 m6（输入不回显，不进仓库、不发到聊天里），存好后部署生效：

```bash
ssh -t m6 'bash -c "read -rp AccessKeyId: i; read -rsp AccessKeySecret: s; echo; { echo; echo SHOP_SECRET_STAGING_ALIYUN_SMS_LIVE_ACCESS_KEY_ID=\$i; echo SHOP_SECRET_STAGING_ALIYUN_SMS_LIVE_ACCESS_KEY_SECRET=\$s; } >> ~/.config/yuanyuan/cn-staging.secrets; echo 已保存"'
```

## 部署环境变量
| 变量 | 含义 | 缺省 |
| --- | --- | --- |
| `ALIYUN_SMS_SIGN_NAME` | 已审核的签名 | 空（未配置时发送终态失败） |
| `ALIYUN_SMS_TEMPLATES` | `AUTH_OTP:SMS_xxxxxxxx`（逗号分隔，通知模板编码到阿里云模板号） | 空 |
| `ALIYUN_SMS_ENDPOINT` | Dysmsapi 地址 | `https://dysmsapi.aliyuncs.com` |
| `ALIYUN_SMS_REGION` | 地域 | `cn-hangzhou` |
| `ALIYUN_SMS_TIMEOUT_MS` | 单次请求超时 | 5000 |
| `ALIYUN_SMS_ACCESS_KEY_ID_REF` / `ALIYUN_SMS_ACCESS_KEY_SECRET_REF` | 凭证引用（`secret:…` 或 `env:…`） | `secret:${shop.env}/aliyun-sms/…` |
| `SMS_PROVIDER` | 短信路由 | `aliyun-sms` |

## 发送上限（cn-#97，后台参数可调）
| 参数 | 含义 | 缺省 |
| --- | --- | --- |
| `user.sms.phone-hourly-limit` | 同一手机号每小时条数 | 5 |
| `user.sms.phone-daily-limit` | 同一手机号每天条数 | 10 |
| `user.sms.site-daily-limit` | 全站每天条数，到上限只停短信并告警 `shop-sms-daily-cap` | 2000 |
| `user.phone-precheck.ip-hourly-limit` | 同一 IP 每小时最多几次在人机验证前就告知手机号能不能用（cn-#155），超过后须先拖滑块；0 为关闭 | 10 |
| `user.phone-precheck.site-hourly-limit` | 同上，全站每小时合计 | 200 |

## 验证
- web / worker 启动日志有 `SPI package messaging-aliyun-sms … active`（包已加载；提供方 health 只检查凭证与签名是否配置，不发短信）。
- 用自己的手机号在中国站注册页（`/login/register`）收码；发送日志 provider 为 `aliyun-sms`、状态 SENT。
- 失败排查：发送日志的 `error_code` 为阿里云返回码（`isv.BUSINESS_LIMIT_CONTROL` 为同号频控，`isv.SMS_TEMPLATE_ILLEGAL` 为模板号或签名不匹配）。
