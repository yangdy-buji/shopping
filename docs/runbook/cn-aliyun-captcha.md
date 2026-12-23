# 中国站阿里云验证码 2.0（人机验证，cn-#98）

开启后，中国站网页发短信验证码（注册、短信登录、忘记密码、微信首次绑定手机号）前必须先过人机验证；同一手机号密码连错 5 次后，每次再试也要先过。风控判定需要挑战的下单、领券等同样用它。默认关闭，关闭时行为与以前一样。小程序只用微信登录、不发短信，不受影响。

## 开通（用户待办）
1. 阿里云账号开通“验证码 2.0”，在控制台“概览”页记下**身份标**（prefix）。
2. 新建场景：接入方式选 Web / H5，架构选 V3，验证形态建议滑块或一点即过，不要选无痕（页面用弹出式）。记下**场景 ID**。
3. 建 RAM 子账号并授权 `AliyunYundunAFSFullAccess`，生成 AccessKey，存 Roo 凭证库。

## 配置
| 变量 | 放哪里 | 含义 |
| --- | --- | --- |
| `ALIYUN_CAPTCHA_ENABLED` | 站点专属配置（`SHOP_SITE_ENV_FILE`） | `true` 开启；下面几项缺任何一项都不会开启，启动日志有告警 |
| `ALIYUN_CAPTCHA_PREFIX`、`ALIYUN_CAPTCHA_SCENE_ID` | 同上 | 身份标、场景 ID（公开值，会下发给浏览器） |
| `ALIYUN_CAPTCHA_ACCESS_KEY_ID`、`ALIYUN_CAPTCHA_ACCESS_KEY_SECRET` | 仓库外的 secrets 文件 | RAM 子账号密钥 |
| `CHALLENGE_PROVIDER` | 部署环境文件 | 设 `aliyun`：结算与支付页的 CSP 改放行阿里云验证码 |

## 首次开启后核对
代码只对本地桩服务验证过，没有对真实服务联调。拿到密钥后先在中国站 staging 逐项核对：
- `GET /api/buyer/v1/site/settings` 的 `challengeProvider` 为 `ALIYUN_CAPTCHA`；
- 注册页点“获取验证码”出现“点击完成安全验证”，通过后再点能收到短信；
- 故意输错密码 5 次，第 6 次要求验证；
- 结算页触发挑战时组件能加载：看浏览器控制台有没有 CSP 拦截，缺的域名补到 `frontend/buyer-web/src/proxy.ts` 的 `challengeCspSources`。

## 排查
- 日志 `aliyun captcha request refused: status=403`：服务没开通、欠费或 RAM 没授权。
- 日志 `aliyun captcha verification rejected: code=…`：F008 重复提交、F014 超过 20 分钟或没有初始化、F006 / F012 场景 ID 不对。
- 日志 `aliyun captcha unavailable`：网络或服务端错误，重试一次后按未通过处理，注册和短信登录会受影响。持续出现时把 `ALIYUN_CAPTCHA_ENABLED` 改为 `false` 并重启恢复，期间由短信条数上限兜底。
