# B2B 官网接口（/api/b2b）运行手册

规格：22 页 §8、§10；协议与防护见《API 与鉴权规范》§11、《非功能与安全基线》§11。站点与发布见 `b2b-site.md`，聊天见 `b2b-chat.md`。本文来自步 2–4 终审（`I2`、`M10`–`M13`）。

**状态（2026-11-26）：staging 已接通并完成预发验收**（用户 2026-11-26：上线前在预发跑通全部场景；验证期间预览站与官网都可以指向 staging）。实际做法与下面第 2 节原方案的差异见「2026-11-26 实际接通」；验收记录 `docs/uat/staging-acceptance-2026-11-26.md`。

## 1. 不接通时的表现

- staging 部署本身不需要新密钥：不配 `B2B_EDGE_KEYS` 也能部署，零售不受影响，启动只多一条 WARN。
- `B2B_EDGE_KEYS` 为空 → `/api/b2b/**` 一律 503；`B2B_ALLOWED_ORIGINS` 为空且 `SHOP_ENV=staging`（或 prod）→ B2B 写请求一律 403（只有 local / test / dev 放行）。
- 站点（静态页）照常打开；`/api/b2b/v1/config` 读不到按“全关”处理，站点隐藏询盘、账户、聊天入口。Function 遇到非 JSON / PDF / SSE 的上游页面换成 503 JSON。
- 开关（`b2b.inquiry`、`b2b.account`、`chat.enabled`、`chat.ai`）缺省全关，接口 404。

## 2. staging 与预览站接通

链路：Pages 预览站（`https://b2b.voyageseek.pages.dev`）→ Pages Function（带 `X-Edge-Key`）→ Cloudflare Tunnel → vs 上网关的 `b2b-api.staging.{base}` → 后端。

1. **staging 要用域名方式部署**：`SHOP_DOMAIN_MODE=1 DEPLOY_ENV=staging scripts/deploy-dev-local.sh`（`docs/runbook/domains.md`）。旧端口方式（9000 / 9001）的网关对 `/api/b2b/` 直接 404，Tunnel 不能回源到旧端口。`deploy/env/staging.env` 里 `SHOP_ENV_SUBDOMAIN=staging` 已有，证书目录 `GATEWAY_TLS_DIR` 在 `staging.secrets`。
2. **`~/.config/yuanyuan/staging.secrets` 加**（同机路径，不入仓库）：
   - `B2B_EDGE_KEYS=<k1>[,<k2>]`：每把至少 32 字符、最多两把（轮换用）。
   - `B2B_ALLOWED_ORIGINS=https://b2b.voyageseek.pages.dev`：逗号分隔的 https 来源。
   - `B2B_PUBLIC_URL=https://b2b.voyageseek.pages.dev`：邮件里登录链接与询盘链接的站点地址；不配则回落 `B2B_SITE_URL`。
   - **2026-12-05 官网切到平台站点后（后端仍是 staging，b2b-#46）**：这三项要跟着站点走——`B2B_SITE_URL=https://voyageseekllc.com`（发布后读它的 `/build-info.json` 确认上线，指着预览站会一直“等待上线”）、`B2B_PUBLIC_URL=https://voyageseekllc.com`、`B2B_ALLOWED_ORIGINS=https://voyageseekllc.com,https://www.voyageseekllc.com,https://b2b.voyageseek.pages.dev`（漏了官网，官网上提交询盘 / 登录 / 聊天一律 403 `COMMON_FORBIDDEN`）。改完要重新部署 staging（环境变量在容器创建时读入，`docker restart` 不生效）。
   - 可选 `TURNSTILE_ENABLED=true`、`TURNSTILE_SITE_KEY`、`TURNSTILE_SECRET_KEY`（见第 4 节）。
   - 官网邮件缺省走零售的 SMTP 连接（`smtp-b2b-shared`，staging 是 Mailpit）；要独立服务器才配 `B2B_MAIL_*` 并设 `B2B_MAIL_CONNECTION=smtp-b2b`（配一半启动失败）；经 xs 发信见第 8 节。
3. **Cloudflare Pages 预览环境变量**（站点项目的 Preview 环境，加密）：`API_ORIGIN=https://b2b-api.staging.{base}`（Tunnel 的公开主机名，不带路径）、`EDGE_KEY=<k1>`（与 `B2B_EDGE_KEYS` 中的一把相同）。
4. **Tunnel**：新建一条回源到 vs 网关 `https://b2b-api.staging.{base}` 的 Tunnel 路由，**只放 `/api/b2b/**`**（其他路径在 Tunnel 或 Access 层拒绝；网关本身也只放 `/api/b2b/` 与 `/healthz`），Host 头为 b2b-api 主机（网关按主机名分流）。Tunnel 与 DNS 记录的建立先列清单给用户确认（Cloudflare 改动约定）。
5. **边缘密钥轮换**：后端先加第二把（`B2B_EDGE_KEYS=<旧>,<新>`，重新部署）→ Pages 的 `EDGE_KEY` 换成新的并重新部署站点 → 确认请求都带新密钥后，后端去掉旧的。顺序反了会出现短暂 404。
6. 验证：`curl -si https://b2b-api.staging.{base}/api/b2b/v1/config -H "X-Edge-Key: <k1>"` 应 200，不带密钥 404；预览站的询盘表单能提交，Mailpit 收到确认信。

### 2026-11-26 实际接通（与上面原方案的差异）

- **主机名用一级子域 `b2b-api-staging.vsmall.cc`**：`b2b-api.staging.vsmall.cc` 是二级子域，Universal SSL 不覆盖（`domains.md` #175），边缘握手失败。
- **Tunnel 直连后端容器，不经网关、不开 staging 域名方式**：开 `SHOP_DOMAIN_MODE=1` 会把 staging 零售的公开地址（买家站、图片、CSP、发件人）一起改成域名，而 staging 零售仍按端口访问。
  所以 Tunnel `shop-staging-b2b`（id `2fd987e5-…`）在 vs 上以容器 `shop-staging-b2b-tunnel` 运行（`--network shop-staging_default`、`--restart unless-stopped`，配置与凭证在 vs 的 `~/.cloudflared/shop-staging-b2b/`），
  ingress 只放 `^/api/b2b/` → `http://web:8080`，其余 `http_status:404`；边缘密钥仍由后端 `EdgeKeyFilter` 校验。生产仍按原方案（域名方式、经网关的 b2b-api 主机）。
  staging 重新部署不影响 Tunnel 容器（compose 网络不重建）；`docker compose down` 后要 `docker network connect shop-staging_default shop-staging-b2b-tunnel` 或重建容器。
- **cloudflared 登录证书只在 vs**（`~/.cloudflared/cert.pem`，用户浏览器授权一次）；Tunnel 令牌与凭证不经过对话、不入仓库。
- **vs 的 `staging.secrets` 加了**：`B2B_EDGE_KEYS`（vs 上 `openssl rand -hex 32` 生成，不打印）、`B2B_ALLOWED_ORIGINS=https://b2b.voyageseek.pages.dev,https://voyageseekllc.com,https://www.voyageseekllc.com`、
  `B2B_PUBLIC_URL=https://b2b.voyageseek.pages.dev`、`TURNSTILE_ENABLED=true` 与 Cloudflare 公开的**测试** key（总通过，脚本验收用；正式 widget 的状态见第 4 节）。原文件备份 `staging.secrets.bak.20261126`。
- **Pages 变量**（预览与生产两个环境都指向 staging）：`API_ORIGIN=https://b2b-api-staging.vsmall.cc`、`EDGE_KEY`（加密）；生产环境另加 `R2_ENDPOINT`、`R2_BUCKET=voyageseek-site`、`SNAPSHOT_PREFIX=staging/` 与 R2 令牌（加密）。
  写法：本机 `wrangler login` 后用它的 OAuth 令牌调 Pages API，值从本机 `b2b-site.staging.secrets` 与 vs 读入，不经过对话。上线前改回生产桶与生产后端（第 4 节、`b2b-site.md`）。
- **本机网络（T-Mobile 家庭宽带）会拦新建域名**：对 `b2b-api-staging.vsmall.cc` 直接 curl 会被转到运营商的安全警告页（http 302、https 握手失败），vs 同样。验证改走 Pages 站点（Function 在 Cloudflare 边缘回源，不经本地网络），或换网络。
- **客户端不能带 `CF-Connecting-IP`**：经 Cloudflare 的请求带了会被拒（错误 1000）。演示脚本 `b2b_flows.py` / `chat_walk.mjs` 加了 `--target staging`：后台须是 staging 后台（vs 9001），不伪造来源 IP（所有模拟买家共用本机出口 IP，按来源限频的用例记 SKIPPED，
  建会话每 IP 每 10 分钟 20 次 `web.rate.b2b-chat-open-ip` 要错开跑），HTTPS 的 SSE，Turnstile 测试令牌。
- 验证：预览站 `GET /api/b2b/v1/config` 200（开关已反映）；不带边缘密钥直接打 Tunnel 主机 404 / 503（Function 外的路径 404）。

### 开关打开顺序

后台“系统开关”（`feature_flag`）：

1. `b2b.inquiry` 与 `b2b.account` **一起开**（单开 inquiry 时确认信里的账户链接打不开）。
2. `chat.enabled`：聊天；“留联系方式”卡片依赖 `b2b.inquiry`，站点按 `/config` 的 `inquiryEnabled` 自动隐藏。
3. `chat.translate`。
4. `chat.ai` 最后，且须满足 `b2b-chat.md` 的前置：真实模型评测通过、按 IP 的 AI 轮数上限已加、用户确认。

## 3. 本机演示

`scripts/b2b/run_local_site.sh start`：起一个转发容器（连 dev 后端的 compose 网络）、用 fixtures 快照构建站点、`wrangler pages dev`，等站点可访问（`stop` 清理；变量与路径见脚本头部注释）。边缘密钥取 `~/.config/yuanyuan/dev.secrets` 的 `B2B_EDGE_KEYS` 第一把，dev 的 `B2B_ALLOWED_ORIGINS` 要含 `http://localhost:8788`。

## 4. Turnstile

**现状（2026-12-27，b2b-#52）**：staging 用正式 widget `voyageseek-b2b`（VoyageSeek LLC 账号，managed；域名 voyageseekllc.com、b2b.voyageseek.pages.dev、www-staging.vsmall.cc），密钥在 vs 的 `~/.config/yuanyuan/staging.secrets`，真人提交已通过。回退：只把 `TURNSTILE_SITE_KEY`、`TURNSTILE_SECRET_KEY` 两行换成 `staging.secrets.bak.20261226-turnstile-test` 里的测试值（不要整份覆盖）并重新部署。页面提示末尾的 `Ref:` 是 Cloudflare 错误码；300030 表示验证框没有响应，先换无痕窗口、关 VPN 再试。`b2b_flows.py`、`xs_mail_probe.py` 缺省发测试令牌，对 staging 跑时要人机验证的步骤会失败，要跑先临时换回测试 key。

站点与后端用同一对 Cloudflare Turnstile 密钥（站点 Key 给页面，Secret 给后端）。没配或 `TURNSTILE_ENABLED=false`：风控要求人机时后端按“稍后再试”拒绝，匿名上传与登录链接也受影响，所以接通 staging 联调时要么开 Turnstile，要么用 Cloudflare 提供的测试 Key。生产预检要求 `TURNSTILE_ENABLED=true`（`b2b-site.md` 的“B2B 部署档”）。

## 5. 回滚

回滚到 B2B 波 A 之前的版本、或滚动发布期间旧 worker 取到新的重发载荷（载荷里多了 `bizIdentity`、`locale`、`replyTo`）会按零售连接与发件人把 B2B 邮件发出去。所以：**回滚前先关 `b2b.inquiry`、`b2b.account`、`chat.enabled`，等 6 小时**（重发载荷过期），或清 `notification_retry_payload` 里 B2B 的行。

## 6. 域名与来源白名单

生产 `B2B_ALLOWED_ORIGINS` 只有 `https://voyageseekllc.com`（`deploy/env/prod-b2b.env`）。**www 必须 301 到根域**；如果 `www.voyageseekllc.com` 直接出站点，那边的写请求会全部 403。二选一：Cloudflare 规则把 www 301 到根域（步 5 检查表），或把 www 加进白名单。

## 7. 零售上线时并入

零售上线切回完整预检（去掉 `--profile b2b`、换 `prod.env`）时，把 B2B 项并进 `prod.env` 与完整预检，否则预检不会报错，但 B2B 写请求全部拒绝、邮件落到共享连接：`B2B_EDGE_KEYS`、`B2B_ALLOWED_ORIGINS`、`B2B_PUBLIC_URL`、`TURNSTILE_*`、`B2B_MAIL_*`，以及 `b2b-site.md` 里已列的 `B2B_SITE_*` 四行。该项也写在 `docs/launch/checklist-record.md` 第五节。

## 8. 发信经 xs（变更 b2b-#40）

**现状（2026-12-05，b2b-#48）**：staging 已开（vs `staging.local.env` 里 `B2B_MAIL_CONNECTION=xs-b2b`），官网真实询盘的邮件真实外发；dev 仍是 `smtp-b2b-shared`（Mailpit）。对 staging 跑验收脚本时收件人用 Resend 测试地址（`delivered@resend.dev`）或先切回。

规范来源：Roo 知识库 rpc/readme。`B2B_MAIL_CONNECTION=xs-b2b` 时，VoyageSeek 的邮件（询盘确认、登录链接、报价、聊天待办……）由 channel-messaging 经 Pandora RPC 调 xs 的 `EmailNotificationPort:1.0`，xs 用 Resend 发出；零售邮件不变。缺省仍是 `smtp-b2b-shared`。

**开启步骤**
1. secrets 文件（`~/.config/yuanyuan/<环境>.secrets`，同机路径，不入仓库）加四项：`XS_NACOS_SERVER_ADDR=<host:port>`、`XS_NACOS_USERNAME=…`、`XS_NACOS_PASSWORD=…`、`XS_NACOS_NAMESPACE=staging`（必填：xs 注册在命名空间 `staging`，2026-11-26 查到的实例 100.97.144.108:18868，Tailscale 地址；缺省命名空间找不到 xs，缺这一项时部署脚本告警且不打开 Pandora，生产预检拒绝）。
2. 环境里设 `B2B_MAIL_CONNECTION=xs-b2b`（`deploy/env/<环境>.env` 或 `<环境>.local.env`；生产在 `prod-b2b.env`，此时预检不再要 `B2B_MAIL_*`，改要 `XS_NACOS_*`）。可选：`XS_B2B_MAIL_FROM`（缺省 `VoyageSeek <noreply@voyageseekllc.com>`，须在 xs 的发信域名 voyageseekllc.com / vsmall.cc 下）、`XS_MAIL_APP_NAME`（缺省 shopping-b2b）。
3. 部署（`scripts/deploy-dev-local.sh` / `scripts/deploy-remote.sh staging` / `scripts/deploy-prod.sh`）。部署脚本：
   - 按 `XS_NACOS_*` 生成 `<SECRETS_DIR>/xs-credentials/<环境>.credentials`（`[nacos]` 组；目录 0700、文件 0644，容器里的 app 用户 uid 999 要能读），只读挂到 **web 与 worker** 的 `/app/.credentials`（compose 长写法，源文件不存在时报错，不会建成目录）；部署后 `docker compose exec web|worker test -r /app/.credentials` 核对，读不到就失败退出；
   - 凭证与命名空间齐全且选了 xs-b2b 时设 `PANDORA_ENABLED=true`（只给 web 与 worker，migrate 不加载 Pandora）；
   - `scripts/stage-pandora-sar.sh` 把本机 `~/.pandora/mw.sar`（可用 `PANDORA_SAR_SOURCE` 指定）放进镜像的 `/opt/pandora/mw.sar`，逐文件对照入库的 `deploy/pandora/manifest.sha256`，不一致就失败；选了 xs-b2b 时没有 SAR 也失败（`PANDORA_SAR_REQUIRED=1`，生产预检同样检查）。远端部署（vs）用 vs 自己的 `~/.pandora/mw.sar`（2026-11-26 与本机逐文件一致）。换 SAR 版本：重新生成清单（命令在脚本头部）并评审。镜像构建时 `scripts/patch-pandora-sar.sh` 把 SAR 自带的 httpclient5 5.6.1（CVE-2026-71290）与五个 Spring 7.0.8 jar（CVE-2026-59282）换成应用的版本，只改镜像里的副本，构建机上的 SAR 与清单不变；SAR 自身升级后删掉该脚本（platform-spi #947）。
4. 看 web 日志：`RPC auto-configuration initialized, provider: false, consumer: true`、`Pandora Context bean created, modules: [plugin-light-rpc]`；没有 `Pandora disabled:` 告警。SAR 自己的日志是带 `[pandora]` 的纯文本行（`/app/config/pandora-logback.xml`：root INFO，`com.yuanyuan.mw.nacos`、`cn.hutool.setting`、`com.alibaba.nacos` 为 WARN——mw SDK 在 INFO 打印 Nacos 口令前两位），应用日志仍是 JSON；命名空间那行在 WARN 以下不再输出，以第 5 步的真实发送为准。
5. 发一封测试信：`python3 -u scripts/b2b/xs_mail_probe.py --email <已登记的联系人邮箱> [--direct]`（官网登录链接流程；未登记的邮箱回 202 但不发）。收件箱收到「sign-in link」，后台「通知 → 发送日志」里这条 `B2B_LOGIN_LINK` 的 provider 是 `xs-email`、状态 SENT。

**资源**（评审 M5，开启前在 dev 用 NMT 测 RSS 再定内存上限）：开了 Pandora 的 web / worker，Nacos 不可达时启动多约 37 秒；元空间约 +28MB（`MaxMetaspaceSize=320m` 的余量要够）、线程约 +40（Netty、Nacos 客户端）。

**Spring profile**：Pandora Starter 的 `ProfileEnvironmentPostProcessor` 不看 `pandora.enabled`、总会运行，在读 `SPRING_PROFILES_ACTIVE` 之前判断“没有 profile”，把 mw 的 envSign（缺省 `default`）加成激活的 profile（实测 `SPRING_PROFILES_ACTIVE=migrate` 时激活了 `default, migrate`）。channel-messaging 的 `PandoraProfileGuard` 在配置读完后把它去掉并打 WARN（`Removed Spring profile 'default' auto-activated by the Pandora starter`），所以**必须显式设 profile**（compose 的 web / worker / migrate 都设了）；看到这条 WARN 是正常的。已反馈 mw 维护方：Starter 应在 `pandora.enabled=false` 时不加 profile，并在读完配置后判断。

**一个进程只能加载一次 Pandora**（SAR 的 `shared.classloader.lifetime=process`）：同一 JVM 里再起一个开了 Pandora 的 Spring 上下文会失败（`A process shared realm has already been claimed`）。生产只有一个上下文，不受影响；测试里两个 live 用例分开跑。

**降级**：SAR、Nacos 或 xs 不可用都不影响应用启动与零售发信。B2B 邮件记临时失败（`CHANNEL_EMAIL_UNAVAILABLE`），事件类邮件按通知的重投补发（重投用同一个幂等键 `shopping-b2b:<消息号>`，xs 透传给 Resend，不会重复发信），持续失败由现有告警 `shop-event-backlog`、`shop-notification-send-failed` 报出；同步发送的登录链接不重投，直接记 FAILED（买家再要一次）。xs 明确拒绝（`INVALID_ARGUMENT` 地址不对、`DOMAIN_NOT_FOUND` 发件域名不在 xs、`APP_FORBIDDEN` appName 未授权）记终态，不重投。

**排查**（web 日志里的临时失败原因，只有错误码与异常类型，没有地址）
| 现象 | 处理 |
|---|---|
| `Pandora RPC is not enabled` / 启动时 `Pandora disabled: …` | `PANDORA_ENABLED` 没开（secrets 缺 `XS_NACOS_*`，部署脚本会告警），或 SAR 不是解压目录（镜像构建时本机没有 `~/.pandora/mw.sar`） |
| `no xs provider registered for EmailNotificationPort:1.0` | 命名空间不对（`XS_NACOS_NAMESPACE`）、xs 没在跑或没注册；用 Nacos 控制台看 `staging` 命名空间的实例 |
| `RPC timed out` / `RPC failed (type=…)` | 容器到 xs 注册地址（Tailscale 100.x:18868）不通、Nacos 连不上（`Client not connected`）；在容器所在主机 `nc -z <地址> 18868` |
| `errorCode=DOMAIN_NOT_CONFIGURED` / `DELIVERY_FAILED` / `DELIVERY_TIMEOUT` | xs 侧 Resend 密钥或下游问题，找 xs 维护方 |
| `errorCode=DOMAIN_NOT_CONFIGURED`（xs 配置里有密钥） | xs 进程没加载 `config/secrets.sh`（手工启动漏了）：在 m2 用 `~/apps/xs/.ci/bin/appctl.sh restart` 重启，核对进程环境里有 `RESEND_*`（2026-12-06 遇到） |
| `errorCode=DELIVERY_FAILED`、Resend 直连正常 | 多为建连超时：m2 出网经代理、TLS 握手约 3 秒；xs 0e916b1 起建连超时缺省 10 秒（`XS_EMAIL_CONNECT_TIMEOUT_MS`），整次 20 秒（`XS_EMAIL_TIMEOUT_MS`） |

**回退**：`B2B_MAIL_CONNECTION` 改回 `smtp-b2b-shared`（或 `smtp-b2b`）重新部署；`PANDORA_ENABLED` 随之不再打开。

