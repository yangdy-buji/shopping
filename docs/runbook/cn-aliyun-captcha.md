# 中国站阿里云验证码 2.0（人机验证，cn-#98）

开启后，中国站网页发短信验证码（注册、短信登录、忘记密码、微信首次绑定手机号）前必须先过人机验证；同一手机号密码连错 5 次后，每次再试也要先过。风控判定需要挑战的下单、领券等同样用它。默认关闭，关闭时行为与以前一样。小程序只用微信登录、不发短信，不受影响。

## 开通
2026-12-29 已开通，按量付费（每次验证 0.005 元）。不买包年包月和资源包；场景 3 个以内免费；“自定义策略”每天 30 元，保持关闭。

1. 身份标（prefix）在控制台“概览”页，全账号共用一个。
2. 场景 `vsshop_web`：接入方式 Web / H5，滑块验证，策略状态正式。不要选无痕（页面用弹出式）。
3. RAM 子账号 `shop-cn-captcha`，只用于接口调用，不能登录控制台。自定义策略 `shop-cn-captcha-verify` 只放行校验接口：
   ```json
   {"Version":"1","Statement":[{"Effect":"Allow","Action":["yundun-afs:VerifyIntelligentCaptcha","yundun-afs:VerifyCaptcha"],"Resource":"*"}]}
   ```
   校验返回 403 时先核对这个策略，再考虑系统策略 `AliyunYundunAFSFullAccess`（权限大得多）。AccessKey 由用户本人生成，写进部署机的 secrets 文件；正式站另生成一对。

## 配置
| 变量 | 放哪里 | 含义 |
| --- | --- | --- |
| `ALIYUN_CAPTCHA_ENABLED` | 站点专属配置（`SHOP_SITE_ENV_FILE`） | `true` 开启；下面几项缺任何一项都不会开启，启动日志有告警 |
| `ALIYUN_CAPTCHA_PREFIX`、`ALIYUN_CAPTCHA_SCENE_ID` | 同上 | 身份标、场景 ID（公开值，会下发给浏览器） |
| `ALIYUN_CAPTCHA_ACCESS_KEY_ID`、`ALIYUN_CAPTCHA_ACCESS_KEY_SECRET` | 仓库外的 secrets 文件 | RAM 子账号密钥 |
| `CHALLENGE_PROVIDER` | 部署环境文件 | 设 `aliyun`：结算与支付页的 CSP 改放行阿里云验证码 |

测试站实际生效的站点文件是 m6 的 `~/.config/yuanyuan/cn-staging.site-live.env`，仓库 `cn-staging.site.env` 里的这几项要同样写进去（见 `docs/runbook/cn-wechatpay.md`）。

## 首次开启后核对
代码只对本地桩服务验证过，没有对真实服务联调。拿到密钥后先在中国站 staging 逐项核对：
- `GET /api/buyer/v1/site/settings` 的 `challengeProvider` 为 `ALIYUN_CAPTCHA`；
- 注册页点一次“获取验证码”直接弹出滑块，拖过后自动发送、能收到短信；已注册的手机号不弹滑块，直接提示去登录（同一 IP 每小时前 10 次，cn-#155）；
- 故意输错密码 5 次，第 6 次要求验证；
- 结算页触发挑战时组件能加载：看浏览器控制台有没有 CSP 拦截，缺的域名补到 `frontend/buyer-web/src/proxy.ts` 的 `challengeCspSources`。

## 排查
- 日志 `aliyun captcha request refused: status=403`：服务没开通、欠费或 RAM 没授权。
- 日志 `aliyun captcha verification rejected: code=…`：F008 重复提交、F014 超过 20 分钟或没有初始化、F006 / F012 场景 ID 不对。
- 日志 `aliyun captcha unavailable`：网络或服务端错误，重试一次后按未通过处理，注册和短信登录会受影响。持续出现时把 `ALIYUN_CAPTCHA_ENABLED` 改为 `false` 并重启恢复，期间由短信条数上限兜底。
