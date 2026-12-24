# 生产环境（Docker 主机）

> B2B 先行上线用 `scripts/deploy-prod.sh --profile b2b`（环境文件 `deploy/env/prod-b2b.env`，不要求 Stripe / EasyPost 密钥，不启动模拟服务）：见 [b2b-site.md](b2b-site.md)“B2B 部署档”与“空密钥启动与空跑任务”。

依据：用户决定（2026-11-02）“环境先基于 docker 搭建，我正在申请 aws 资源”，告警渠道用邮箱 alert@voyageseekllc.com；迭代 4 用户决定 #1（与环境无关，生产目标定下后只补部署层）；工程与交付规范 §4 / §5；非功能与安全基线 §2（规格）、§9（备份恢复）、§10（安全基线）。

生产与 dev / staging 用同一份 `compose.yaml`，差异只在两处：`deploy/env/prod.env`（项目名、端口、内存、外部端点，不放密钥）与 `deploy/compose.prod.yaml`（结构差异：模拟服务不启动、网关只绑本机、binlog、内存上限、日志轮转、报表只读账号）。可以部署到任意一台装了 Docker 的 Linux 主机；迁 AWS 时只替换部署层（第 8 节）。

| 项 | 值 |
| --- | --- |
| compose 项目 | `shop-prod`（`COMPOSE_FILE=compose.yaml:deploy/compose.prod.yaml`，由 env 文件设置） |
| 部署 | `scripts/deploy-prod.sh`；GitHub 工作流 `deploy-prod`（只手动触发，`environment: production` 人工审批，在生产主机的自托管 runner `shop-prod` 上执行） |
| 密钥 | 生产主机 `~/.config/yuanyuan/prod.secrets`（权限 600，仓库外；第 4 节） |
| 版本记录 | `~/.config/yuanyuan/prod.releases`（每次成功部署的短 sha，回滚取 N−1） |
| 备份 | `scripts/ops/mysql-backup.sh full` 每日、`binlog` 每 5 分钟；恢复演练 `scripts/ops/restore-drill.sh`（第 6 节） |
| 告警 | Grafana（lgtm）邮件联系点 → `alert@voyageseekllc.com`，SMTP 从 secrets 读取（[alerting.md](alerting.md)） |
| 域名 | `www` / 裸域 / `admin` / `open` / `hooks` / `static` / `media` / `ops` `.vsmall.cc`，按 `SHOP_BASE_DOMAIN` 推导；DNS 在 Cloudflare（[domains.md](domains.md)） |

## 1. 主机要求

| 项 | 要求 | 说明 |
| --- | --- | --- |
| 系统 | Linux x86_64 或 arm64（Ubuntu 24.04 / Amazon Linux 2023 等），Docker Engine 27+ 与 Compose v2.24+（`!override` / `!reset`） | 镜像在主机上按提交构建，无需镜像仓库 |
| CPU / 内存 | 4 vCPU / 16 GB 起 | 容器上限合计约 13.5 GB：MySQL 3 GB（缓冲池 2 GB）、OpenSearch 2 GB、web 2 GB、worker 2 GB、lgtm 2 GB、buyer-web 1 GB、Redis / MinIO 各 512 MB、其余约 0.6 GB；构建镜像时另需约 3 GB |
| 磁盘 | SSD 100 GB 起（数据卷）+ 备份盘（或单独挂载）`/var/backups/shop-prod` | Docker 日志已限 50 MB × 5 / 容器；binlog 保留 15 天 |
| 内核参数 | `vm.max_map_count=262144`（OpenSearch） | `sysctl -w` 并写入 `/etc/sysctl.d/` |
| 网络 | 对外只开 443（与 80 跳转）与 SSH；出站可达 api.stripe.com、api.easypost.com、SES SMTP（587）、github.com | 除网关外所有端口只绑 127.0.0.1 |
| 其他 | git、curl、jq、python3、openssl、gzip、sha256sum（coreutils）或 shasum（perl） | 部署、冒烟、备份脚本依赖 |

TLS 与域名（[domains.md](domains.md)）：网关只渲染域名虚拟主机（`GATEWAY_LEGACY_PORTS=0`），直接作为 Cloudflare 源站监听 `0.0.0.0:80 / 443`（`deploy/compose.domains.yaml`），证书放在主机的 `GATEWAY_TLS_DIR`（缺省 `/etc/shop/tls`：`fullchain.pem` + `privkey.pem`，Cloudflare Origin 证书或 Let's Encrypt DNS-01），80 只做 301 跳转；Cloudflare SSL 模式 Full (strict)。网关信任 Cloudflare 网段的 X-Forwarded-For（`GATEWAY_REALIP_FROM`，`prod.env` 已列出），后端由此拿到真实客户端 IP。

若 TLS 改由主机上的反向代理或云负载均衡终止：`GATEWAY_TLS_DIR` 留空、设 `GATEWAY_TLS_OFFLOAD=1`、`GATEWAY_DOMAIN_BIND=127.0.0.1` 与非特权端口（如 `GATEWAY_HTTP_PORT=10080`），代理必须**保留 Host 头**（网关按 Host 选站点，对象存储预签名校验 Host）并**覆盖** `X-Forwarded-Proto: https`，`GATEWAY_REALIP_FROM` 改为代理的来源网段。

管理后台域名建议在 Cloudflare WAF 按办公 IP 放行或用 Cloudflare Access（安全基线 §10）。

## 2. 端口

与 dev（8000 系）、staging（9000 系）不冲突，可与它们同机演练：

| 用途 | dev | staging | prod | 绑定 |
| --- | --- | --- | --- | --- |
| 买家站 / 管理后台（网关，旧端口方式） | 8000 / 8001 | 9000 / 9001 | 不开放（`GATEWAY_LEGACY_PORTS=0`） | 0.0.0.0 |
| 网关域名方式（可选 / prod 必须） | 8088 / 8443 | 9080 / 9443 | 80 / 443 | prod 为 `GATEWAY_DOMAIN_BIND`（0.0.0.0）；dev / staging 127.0.0.1 |
| MySQL | 3306 | 13306 | 23306 | 127.0.0.1 |
| Redis | 6379 | 16379 | 26379 | 127.0.0.1 |
| OpenSearch | 9200 | 19200 | 29200 | 127.0.0.1 |
| MinIO API / 控制台 | 9100 / 9101 | 19100 / 19101 | 29100 / 29101 | 127.0.0.1（对外经网关的 `static.{base}`（公开商品图）与 `media.{base}`（预签名）） |
| Grafana | 3001 | 13001 | 23001 | 127.0.0.1（运维经 SSH 隧道访问；或经网关 `ops.{base}`，只允许内网来源、不建公网 DNS） |
| Mailpit / stripe-mock / easypost-mock | 8025 / 12111 / 12112 | 18025 / 22111 / 22112 | 不启动 | — |

## 3. 首次部署

1. **主机准备**：安装 Docker 与上表工具；`git clone` 仓库到部署用户目录；设置 `vm.max_map_count`；建备份目录 `sudo install -d -o $USER -m 700 /var/backups/shop-prod`。
2. **自托管 runner**：按 [self-hosted-runner.md](self-hosted-runner.md) 的注册步骤在生产主机安装 runner，名称 `shop-prod-1`，`--labels shop-prod`（不要加 `dev-local`）；仓库 Settings → Environments 新建 `production`，配置 Required reviewers（至少 1 人），Deployment branches 选 `main`。
3. **DNS 与证书**：按 [domains.md](domains.md) 第 5 节在 Cloudflare 建 `@`、`www`、`admin`、`open`、`hooks`、`static`、`media` 记录（橙云）并设 Full (strict)；源站证书放到 `/etc/shop/tls/`（`GATEWAY_TLS_DIR`）。基础域名不是 `vsmall.cc` 时改 `prod.env` 的 `SHOP_BASE_DOMAIN`。
4. **填写 secrets**：按第 4 节在 `~/.config/yuanyuan/prod.secrets` 写入第三方密钥与主机配置（`chmod 600`）。内部随机密钥不用填，首次部署自动生成。
5. **预检**：`scripts/deploy-prod.sh --check`。缺项会全部列出并以退出码 3 拒绝；Grafana SMTP 未配置只警告。
6. **部署**：GitHub Actions → `deploy-prod` → Run workflow，填完整 sha（`git rev-parse origin/main`）与确认词 `shop-prod`，审批人批准后执行。也可在主机上手动：`git switch --detach <sha> && scripts/deploy-prod.sh --sha <sha>`。
7. **确认 secrets 已有异地备份**（含 `SHOP_DATA_KEY`：丢失则加密字段（收货地址等）无法解密，数据库备份也无法恢复出可用数据）：部署脚本已自动拍快照并加密上传，执行 `scripts/ops/config-backup.sh status --env prod` 应显示“最新快照已上传”；按 [config-backup.md](config-backup.md) 第 4 节做一次恢复演练。
8. **初始化**：管理后台用 `BOOTSTRAP_ADMIN_EMAIL` 与 secrets 中的 `BOOTSTRAP_ADMIN_PASSWORD` 首次登录并绑定 TOTP、改密码；按 [data-init.md](data-init.md) 初始化类目、运费模板等。
9. **外部回调**（地址清单见 [domains.md](domains.md) 第 6 节，含 Google OAuth 回调）：Stripe Dashboard（live）添加 webhook 端点 `https://hooks.{base}/webhooks/stripe`，事件：`payment_intent.succeeded / payment_failed / processing / requires_action / canceled`、`charge.refund.updated`、`refund.created / updated / failed`、`charge.dispute.created / updated / closed / funds_withdrawn / funds_reinstated`、`radar.early_fraud_warning.created`，把签名密钥 `whsec_…` 写入 secrets 后重新部署；EasyPost（production key）创建 webhook `https://hooks.{base}/webhooks/logistics/easypost`，`webhook_secret` 用 secrets 中的 `EASYPOST_WEBHOOK_SECRET`（见第 4 节）。
10. **备份定时任务**（第 6 节）与**告警可达验证**（[alerting.md](alerting.md#告警可达外部条件)）。
11. 公网只读冒烟：`scripts/ops/smoke.sh --buyer https://www.{base} --admin https://admin.{base} --open https://open.{base}`。

之后每次发布按 [release.md](release.md) 第 3–4 节；回滚 `scripts/deploy-prod.sh --rollback <N−1>`（第 5 节）。

## 4. 密钥清单（`~/.config/yuanyuan/prod.secrets`）

格式：每行 `KEY=值`（文件由 bash 读取：值含空格、`$`、反斜杠、引号等字符时整体加单引号，例如 Gmail 应用专用密码 `'abcd efgh ijkl mnop'`，否则会被截断或改写）。部署脚本在 `prod.env` 之后读取，可覆盖其中的值。下表“必需”项缺失或格式不对时 `deploy-prod.sh` 拒绝部署并列出缺项。

**用户提供（第三方 / 主机）**

| 键 | 必需 | 说明 |
| --- | --- | --- |
| `PUBLIC_BUYER_URL` / `PUBLIC_ADMIN_URL` / `PUBLIC_OPEN_URL`、`S3_PUBLIC_BASE_URL` / `S3_PUBLIC_ENDPOINT` | 否（推导） | 按 `SHOP_BASE_DOMAIN` 推导为 `https://www / admin / open / static / media.{base}`（[domains.md](domains.md)）；只在需要覆盖时填写，须为 `https://…` |
| 证书目录 `GATEWAY_TLS_DIR` | 是 | 主机上的目录（`prod.env` 缺省 `/etc/shop/tls`），`fullchain.pem` + `privkey.pem`；预检检查覆盖全部主机名与 30 天内过期。TLS 在网关前终止时改设 `GATEWAY_TLS_OFFLOAD=1` |
| `BOOTSTRAP_ADMIN_EMAIL` | 是 | 第一个管理员的真实邮箱（不能是 example 域名） |
| `STRIPE_API_KEY` | 是 | `sk_live_…` 或受限密钥 `rk_live_…`（推荐受限密钥，只开 PaymentIntents、Refunds、Disputes、Tax 读写） |
| `STRIPE_PUBLISHABLE_KEY` | 是 | `pk_live_…`，构建买家站镜像时写入（因此生产买家站镜像名为 `shop-buyer-web-prod`） |
| `STRIPE_WEBHOOK_SECRET` | 是 | Dashboard 生产 webhook 端点的 `whsec_…` |
| `EASYPOST_API_KEY` | 是 | EasyPost Production key（拒绝测试 key `EZTK…` 与模拟占位值；不以 `EZAK` 开头时警告请人工确认） |
| `EASYPOST_WEBHOOK_SECRET` | 是 | 创建 EasyPost webhook 时设置的 `webhook_secret`（由我方生成：`openssl rand -hex 32`，同时填到 EasyPost 与这里） |
| `MAIL_HOST` / `MAIL_USERNAME` / `MAIL_PASSWORD` | 是 | 业务邮件（验证码、订单通知）SMTP，587 + STARTTLS（`prod.env`）：Amazon SES `email-smtp.us-east-1.amazonaws.com` 的 SMTP 凭证（备用 Resend 见 [mail-provider.md](mail-provider.md) 第 5 节）；没有它买家无法用验证码登录 |
| `SHOP_SECRET_PROD_RESEND_WEBHOOK_SECRET` | 改用备用 Resend 时 | Resend 退信与投诉回调的签名密钥（`whsec_…`）；没有它回调一律 400，硬退信地址不会进抑制名单 |
| `MAIL_FROM` | 否（推导） | 缺省 `VoyageSeek <system@{base}>`（SES 须已验证该域名，DNS 记录见 [domains.md](domains.md) 第 8 节）；覆盖时写成 `'Shop <no-reply@example.com>'` |
| `GF_SMTP_HOST` / `GF_SMTP_USER` / `GF_SMTP_PASSWORD` / `GF_SMTP_FROM` | 强烈建议 | 告警邮件 SMTP（`host:port`）；可与业务邮件共用 SES 凭证。缺失时部署警告不阻断，生产告警邮件无法投递 |
| `GF_SMTP_STARTTLS` | 否 | `MandatoryStartTLS`（587 推荐）/ `OpportunisticStartTLS`（缺省）/ `NoStartTLS` |
| `ALERT_WEBHOOK_URL` | 否 | 通用 webhook，配置后告警同时发邮件与 webhook |
| `ALERT_HEARTBEAT_URL` | 否（预检警告） | 外部心跳 ping 地址（healthchecks.io 等），常开告警每 5 分钟打一次，主机挂了由心跳服务报警（docs/runbook/alerting.md“外部心跳”） |
| `ALERT_EMAIL_TO` | 否 | 覆盖告警收件人（缺省 `alert@voyageseekllc.com`） |
| `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET`、`APPLE_*` | 否 | 第三方登录；未配置时只有邮箱验证码 |
| `STRIPE_TAX_API_KEY` | 否 | 缺省复用 `STRIPE_API_KEY`；是否调用另受功能开关 `tax.stripe` 控制 |
| `B2B_SITE_S3_ENDPOINT` / `B2B_SITE_S3_PREFIX`（`prod/`） / `B2B_SITE_S3_ACCESS_KEY` / `B2B_SITE_S3_SECRET_KEY`、`B2B_SITE_URL`、`SITE_DEPLOY_HOOK_VOYAGESEEK` | 否 | B2B 站点发布（`docs/runbook/b2b-site.md`）；端点为空 = 发布不可用；配了端点而前缀或密钥为空启动失败 |
| `BACKUP_UPLOAD_CMD` | 建议 | 备份上传钩子（含凭证时放这里），见第 6 节 |

**部署脚本首次部署时自动生成（内部随机密钥，只追加不覆盖）**

| 键 | 用途 |
| --- | --- |
| `SHOP_DATA_KEY` | 应用层字段加密（收货地址等）。**必须离线备份**；不可轮换为新值（旧数据将无法解密） |
| `SHOP_HMAC_KEY` | 签名与令牌 HMAC |
| `DB_PASSWORD` / `DB_ROOT_PASSWORD` | MySQL 应用账号 / root（只在数据卷首次创建前生成；卷已存在而缺少时拒绝部署，须从离线备份恢复 secrets） |
| `REPORT_DB_PASSWORD` | 报表只读账号 `shop_report`（`GRANT SELECT ON shop.*`，部署脚本每次幂等创建并同步密码；迭代 4 #20）。staging 同样使用该账号：`DEPLOY_ENV=staging scripts/deploy-dev-local.sh` 迁移后幂等创建，密码首次部署自动生成到 `staging.secrets`（#389）；dev 不设，复用主数据源的只读连接 |
| `MINIO_ROOT_USER` / `MINIO_ROOT_PASSWORD` | 对象存储 |
| `SUPPORT_TOOL_STUB_SECRET` | 客服工具通用桩共享密钥（选定 Gorgias / Zendesk 后改为对应工具的密钥） |
| `BUYER_REVALIDATE_SECRET` | 后端调用买家站 `/api/internal/revalidate` 的共享密钥（帮助页、政策页发布即失效，变更 iteration-5 #526）；为空时不调用、买家站靠 60 秒过期。网关对公网屏蔽 `/api/internal/`；buyer-web 多实例时只有一个实例被失效 |
| `GROWTH_RENDER_KEY` | 帖子模板出图签名密钥（平台 SPI G2）：后端签名、买家站 `/api/internal/post-template/` 验签后用 next/og 渲染；脚本自动生成，后端与 buyer-web 共用；为空时出图不可用。网关对公网屏蔽 `/api/internal/` |
| `BOOTSTRAP_ADMIN_PASSWORD` | 初始管理员密码（首次登录后修改并绑定 TOTP） |

**不适用于生产的 dev / staging 做法**：dev / staging 部署脚本会自动生成 `STRIPE_WEBHOOK_SECRET`（供演示脚本给 stripe-mock 场景自签）与 `EASYPOST_WEBHOOK_SECRET`（easypost-mock 自签轨迹 webhook）。生产不自动生成这两项：Stripe 的签名密钥只能来自 Dashboard 的生产端点；EasyPost 的 `webhook_secret` 虽由我方生成，但必须与 EasyPost 侧创建 webhook 时填写的值一致，自动生成会造成两边不一致、所有轨迹回调验签失败。会话不需要单独密钥（服务端会话存 Redis，Cookie 只有随机会话 id）。

## 5. 部署、回滚与校验命令

```bash
scripts/deploy-prod.sh --check                     # 预检（不写 secrets、不起容器；可在任意机器上用演练 secrets 目录跑：SHOP_SECRETS_DIR=…）
scripts/deploy-prod.sh --sha <40 位 sha>            # 部署（检出的提交必须就是该 sha 且工作区干净）
scripts/deploy-prod.sh --rollback <N−1 短 sha>      # 回滚应用（只换镜像，不迁移、不回滚数据库）；N−1：tail -n 2 ~/.config/yuanyuan/prod.releases
PROD_REHEARSAL=1 scripts/deploy-prod.sh --sha <40 位 sha>   # 生产彩排：只收测试凭证、页面带“非正式环境”横幅，只在主机上手动执行（prod-rehearsal.md）
# 镜像在构建机（vs）上构建、经 Tailscale SSH 直传、主机只运行：scripts/build-prod-images.sh → scripts/ship-images.sh → NO_BUILD=1 deploy-prod.sh（prod-images.md）；标签为 12 位短 sha
set -a; . deploy/env/prod.env; set +a; docker compose --profile app --profile obs ps    # 手动 compose 操作先读 env 文件（带上 COMPOSE_FILE）
```

部署脚本流程：内部密钥补齐 → 预检（拒绝 / 警告）→ `docker compose config -q` → 迁移前向兼容检查（`scripts/ops/check-migrations.py`，相对 `prod.releases` 中上次部署的提交；首次部署跳过）→ 构建镜像（标签 = 短 sha；买家站为 `shop-buyer-web-prod`）→ 起 MySQL / Redis / OpenSearch / MinIO（模拟服务不启动）→ 建报表只读账号 → 迁移 → lgtm / alloy（强制重建以加载告警配置）→ web / worker / 前端 → 网关（按 admin-web / buyer-web 镜像的 ExposedPorts 设置上游端口，强制重建）→ 本机网关只读冒烟（`curl --connect-to` 直连本机 443，按 `www` / `admin` / `open` 主机名走虚拟主机） → 记录版本、清理旧镜像。冒烟失败时退出码 1，并打印 `scripts/deploy-prod.sh --rollback <上一版本>`。

预检规则（拒绝部署）：`SHOP_DOMAIN_MODE` 不是 1 或 `GATEWAY_LEGACY_PORTS` 不是 0；证书目录缺失 / 证书不覆盖全部主机名（未设 `GATEWAY_TLS_OFFLOAD=1` 时）；上节必需项为空或格式不符；`STRIPE_*` 不是 live 前缀；EasyPost 测试 key / 占位值；`MAIL_HOST=mailpit` 或本地默认发件人；并强制 `EASYPOST_ACCEPT_TEST_EVENTS=false`、`SECURE_COOKIES=true`、`ADDRESS_VERIFIER=easypost`、`STRIPE_BASE_URL` / `EASYPOST_BASE_URL` 为真实端点、`OPENSEARCH_REPLICAS=0`、`SWAGGER_UI_ENABLED` 未开启。警告（不阻断）：Grafana SMTP 未配置（醒目框）、无 webhook、无 Google 登录、数据卷已存在但 24 小时内没有全量备份。彩排模式（`PROD_REHEARSAL=1`）下支付与物流凭证的要求反过来（只收测试凭证），切正式前要清空彩排数据，见 [prod-rehearsal.md](prod-rehearsal.md)。

### JVM 内存（变更 iteration-5 #301）

web / worker 上限 2048MB，堆 55%（`JAVA_HEAP_PERCENT`）、元空间上限 320MB、代码缓存上限 128MB；预期占用约 1.7GB，最坏约 1.9GB。容器被 OOM 杀掉（`shop-restart-loop`）或压测时用 NativeMemoryTracking 复核：`JAVA_EXTRA_OPTS` 由部署时的 shell 环境传入（compose 插值，优先于 env 文件），例如 `JAVA_EXTRA_OPTS=-XX:NativeMemoryTracking=summary scripts/deploy-prod.sh ...`，然后 `docker exec <容器> jcmd 1 VM.native_memory summary`。NMT 本身多占约 5–10% 内存，查完去掉重新部署。

### 防洪：浏览桶与交易桶（平台 SPI C2，设计变更 platform-spi #111）

AWS 就绪前生产是单台主机、一个 web 实例，没有扩容手段。帖子爆了时，网关把买家站的动态请求分成两个**全站合计**的限流桶（`deploy/docker/nginx/templates/gateway.conf.template`），浏览流量打满自己的桶后返回 429，下单与支付仍走自己的桶：

| 桶 | 包含的请求 | 超限应答 |
| --- | --- | --- |
| 浏览 `shop_browse` | 页面：首页 `/`、商品 `/p/*`、类目 `/c/*`、搜索 `/search`；接口：`/api/buyer/v1/` 下的 `catalog`、`product-families`、`offers`、`site`、`promotions` | 页面返回静态的稍后重试页（英文，按 `Retry-After` 自动刷新，`noindex`）；接口返回 JSON `{"code":"COMMON_RATE_LIMITED",…}`，与后端错误体同构，买家站照常显示 message。都带 `Retry-After` |
| 交易 `shop_trade` | 页面：`/cart`、`/checkout*`、`/pay`、`/orders*`；接口：`cart`、`purchase-limits`、`checkout`、`orders`、`payment-methods` | 同上 |
| 不进桶 | 登录与账户、售后、客服、隐私、静态资源 `/_next/static/`、`/healthz` 等其余请求 | 与之前相同 |

- 键是常量，不按 IP：洪峰来自大量不同 IP，按 IP 限流挡不住；单个 IP 的抓取与滥用交给 Cloudflare WAF 的按 IP 限流与机器人控制（引流页「机器人与链接预览爬虫」）。旧端口 8000 与 `www` 共用同一对桶。
- 只拦网关自己产生的 429：后端返回的 429（OTP 频率、风控）原样透传。

| 环境变量（`compose.yaml` gateway，写进 `deploy/env/prod.env` 即覆盖） | 缺省 | 含义 |
| --- | --- | --- |
| `GATEWAY_BROWSE_RATE` / `GATEWAY_BROWSE_BURST` | `100r/s` / `200` | 浏览桶每秒放行的平均请求数与瞬时突发（突发内不排队，直接放行；超出立刻 429） |
| `GATEWAY_TRADE_RATE` / `GATEWAY_TRADE_BURST` | `200r/s` / `400` | 交易桶；应高于浏览桶（低于时网关启动日志告警） |
| `GATEWAY_BUSY_RETRY_AFTER` | `10` | 429 的 `Retry-After` 秒数，稍后重试页按它自动刷新 |

**缺省值怎么来的**：本机压测（`docs/perf/iteration-4.md`）2 核 web 的拐点约 300–350 后端请求/秒。生产单 web 实例取保守值：一次浏览请求平均带出约 2–3 次后端调用（服务端渲染的商品页调详情、价格、评价摘要等；增量静态化命中时为 0），浏览桶 100 次/秒 ≈ 200–300 后端请求/秒，正好在拐点以下；交易请求平时只占约 10–30%，交易桶 200 次/秒只是防失控的上限，保证浏览打满时下单与支付不被挤掉。列表页 `Link` 进入视口会预取商品页，也算浏览请求，超限时预取静默失败、不影响点击。

**调整方法**：

1. 判断：Grafana 的网关日志（`limit_req` 告警级日志 `limiting requests, excess … zone "shop_browse"`）与买家站 429 比例；后端 p95 与 CPU 同时看。
2. 改 `deploy/env/prod.env`（如 `GATEWAY_BROWSE_RATE=150r/s`），然后只重建网关：`set -a; . deploy/env/prod.env; set +a; docker compose up -d --no-deps --force-recreate gateway`（或下次 `deploy-prod.sh` 自动带上）。网关启动日志 `40-shop-gateway: 已生成 …防洪浏览桶 … 交易桶 …` 显示生效值；格式不对（只允许 `数字r/s`、`数字r/m`）时网关拒绝启动、旧容器不受影响。
3. 方向：后端 CPU 与 p95 有余量而 429 多 → 调高浏览桶；后端已经吃紧 → 调低浏览桶、交易桶不动。类生产压测（目标 600 请求/秒、10 单/秒）完成后按实测拐点的 60–70% 重定两个值。
4. 预知的大流量（定时发帖）：提前预热商品页缓存；只在后端确有余量时临时调高浏览桶，结束后改回。

本机验证（2026-11-16）：`scripts/ops/gateway-domain-check.sh --certs ~/.config/yuanyuan/certs/vsmall.cc --prefix gwc2` 的 F 节（浏览桶 `1r/m`、突发 1，交易桶 `1r/m`、突发 8）：第 3 个浏览请求起接口 429 JSON（`application/json`、`Retry-After: 7`）、`/p/`、`/c/`、`/search`、`/` 返回稍后重试页（带 HSTS），旧端口 8000 同一桶也 429；此时购物车、加购、建结算会话、支付、支付方式接口与 `/cart`、`/checkout`、`/pay` 页面仍 200；登录、账户页、静态资源不进桶；交易桶第 10 个请求才 429；admin 不受影响。全脚本 124 / 124 通过。

## 6. 备份与恢复

设计（非功能与安全基线 §9）：MySQL RPO ≤ 5 分钟、RTO ≤ 2 小时，备份保留 14 天，上线前演练一次、之后每季度一次。Docker 阶段的对应做法：

| 数据 | 做法 | RPO / RTO |
| --- | --- | --- |
| MySQL 全量 | `scripts/ops/mysql-backup.sh full --env prod` 每日一次：`mysqldump --single-transaction --source-data=2 --routines --triggers --events --hex-blob`，gzip，`.sha256`，保留 `BACKUP_RETENTION_DAYS`（14）天 | — |
| MySQL binlog | MySQL 显式开 binlog（ROW），保留 15 天（`MYSQL_BINLOG_EXPIRE_SECONDS`，≥ 全量保留 + 1 天）；`mysql-backup.sh binlog --env prod` 每 5 分钟 `FLUSH BINARY LOGS` 并复制已关闭的 binlog 到 `{BACKUP_DIR}/binlog/` | 有异地上传时 RPO ≤ 5 分钟（主机整体损坏也可恢复）；只有本机副本时只防误操作 / 单卷损坏 |
| 异地 | `BACKUP_UPLOAD_CMD`（secrets 文件）对每个新文件调用一次：如 `aws s3 cp --only-show-errors --sse AES256 {} s3://<桶>/shop-prod/`（S3 兼容存储加 `--endpoint-url`），或 `rclone copy {} remote:shop-prod/`；桶开版本控制与生命周期（≥ 14 天） | 钩子失败时脚本退出 1（cron 邮件 / 日志可见），本地副本保留 |
| 恢复 | `scripts/ops/restore-drill.sh --backup <全量> [--binlog-dir <binlog 目录>] [--until "UTC 时间"]`：恢复到临时容器、逐表核对行数；真实恢复在核对后把数据导回（或切换到恢复出的实例） | 本地演练数据量下 10 秒级；生产数据量的耗时待生产主机演练（RTO 主要取决于下载与导入时间） |
| Redis | 不备份：只存会话、结算会话、限流与风控计数等可重建数据；丢失的影响是用户重新登录、重新进入结算（设计 §9 原文）。生产开 RDB 快照（5 分钟内有写就落盘，数据卷 `redis-data`）只为 Redis 或主机重启后会话不丢，并设 `maxmemory 384mb` + `volatile-lru`（`REDIS_MAXMEMORY`，deploy/compose.prod.yaml；稳定性评估 2026-12-19） | — |
| OpenSearch | 不备份：worker 每日全量重建，丢失后启动即自动重建索引 | ≤ 1 小时 |
| MinIO（商品图片、售后凭证、面单、发品上传、发券名单） | `scripts/ops/minio-backup.sh mirror --env prod` 每日增量镜像到 `{BACKUP_DIR}/minio/shop-media`（只复制新增与变化的对象，源端删除的对象在备份中保留，防误删），写 `last-mirror.json`；本次新写入的每个文件调用一次 `BACKUP_UPLOAD_CMD`（`{rel}` = 对象 key，保持目录结构，如 `aws s3 cp --only-show-errors --sse AES256 {} s3://<桶>/shop-prod/minio/{rel}`）；或设 `MINIO_BACKUP_TARGET` 为 rclone 远端直接复制到 S3 兼容存储。`minio-backup.sh check` 逐对象比对源桶与备份。工具为 rclone（镜像 `rclone/rclone:1.71.2`）：MinIO 已停止发布 mc 二进制与镜像（dl.min.io 返回 410），rclone `copy` 与 `mc mirror --overwrite` 同义（变更 #155、#390） | RPO ≤ 1 天（每日镜像；新上传的商品图片在当天内可从商家 / 发品协议重新上传）；恢复耗时取决于对象量，演练见下 |
| secrets 文件、releases、网关证书 | `scripts/ops/config-backup.sh push --env prod`：部署时和每小时有变化就拍本机快照，age 公钥加密后上传到开了版本控制与防删的桶；正式部署未配置或上传失败即拒绝；误删内部密钥时部署拒绝重新生成。见 [config-backup.md](config-backup.md)。**数据库备份没有它无法使用**（加密字段），恢复时先恢复配置 | 误删 1 分钟内（本机快照）；主机丢失约 15 分钟（需要用户的私钥） |

定时任务（生产主机部署用户的 crontab；时间为 UTC，避开业务高峰 = 太平洋时间凌晨）：

```cron
30 10 * * *  cd ~/shopping && scripts/ops/mysql-backup.sh full   --env prod >> /var/backups/shop-prod/backup.log 2>&1
*/5 * * * *  cd ~/shopping && scripts/ops/mysql-backup.sh binlog --env prod >> /var/backups/shop-prod/backup.log 2>&1
10 11 * * *  cd ~/shopping && scripts/ops/minio-backup.sh mirror --env prod >> /var/backups/shop-prod/backup.log 2>&1
40 11 * * 1  cd ~/shopping && scripts/ops/minio-backup.sh check  --env prod >> /var/backups/shop-prod/backup.log 2>&1
17 * * * *   cd ~/shopping && scripts/ops/config-backup.sh push   --env prod >> /var/backups/shop-prod/backup.log 2>&1
47 11 * * *  cd ~/shopping && scripts/ops/config-backup.sh status --env prod >> /var/backups/shop-prod/backup.log 2>&1
```

MinIO 临时前缀（不必长期保留，可在备份桶 / 本机目录按前缀清理）：`listing-upload/`（发品协议上传图片，提交通过后已转存到 `product/listing/`）、`promotion/issue-list/`（发券名单 CSV，发券时已解析入批次）。MinIO 桶本身一期不设生命周期规则（单节点社区版），清理随 AWS S3 生命周期规则落地。

MinIO 恢复：先用 `scripts/ops/minio-restore-drill.sh --backup /var/backups/shop-prod/minio [--compare-live shop-prod]` 恢复到临时 MinIO 并核对；再把备份复制回线上桶（只补缺失与不同的对象，不删除线上多出的对象）：

```bash
# 凭证只经环境变量传入；目标为线上项目的 MinIO（compose 网络内地址 minio:9000）
set -a; . ~/.config/yuanyuan/prod.secrets; set +a
docker run --rm --network shop-prod_default -v /var/backups/shop-prod/minio:/backup:ro \
  -e RCLONE_CONFIG_DST_TYPE=s3 -e RCLONE_CONFIG_DST_PROVIDER=Minio -e RCLONE_CONFIG_DST_ENDPOINT=http://minio:9000 \
  -e RCLONE_CONFIG_DST_FORCE_PATH_STYLE=true -e RCLONE_CONFIG_DST_ACCESS_KEY_ID="$MINIO_ROOT_USER" \
  -e RCLONE_CONFIG_DST_SECRET_ACCESS_KEY="$MINIO_ROOT_PASSWORD" rclone/rclone:1.71.2 --config /dev/null \
  copy /backup/shop-media dst:shop-media --checksum
```

开发机（macOS + Colima）上演练时，备份目录须在用户主目录下（Colima 只把 `$HOME` 挂进虚拟机，`/tmp` 下的目录在容器里是空的）。

恢复步骤（数据事故）：先止血（功能开关 / 维护）→ 用 `restore-drill.sh --keep --until "<事故前 UTC 时间>"` 恢复到临时容器并核对 → 按影响范围选择：人工修数（从临时容器导出受影响表 / 行，推荐）或整库替换（停 web / worker → 用临时容器的 `mysqldump` 导入生产库 → 起应用 → 冒烟）。不直接在生产库上重放 binlog。

时间点恢复需要 `mysqlbinlog`，官方 `mysql:8.4.13` 镜像是 minimal 版不含它：恢复演练脚本使用 `deploy/docker/mysql-tools`（同版本镜像，只从官方签名的 `mysql-community-client` RPM 取出 `mysqlbinlog`），缺失时自动构建（需要访问 repo.mysql.com）。

### 本地备份 + 恢复演练记录（2026-11-02）

源库：临时 compose 项目 `i4drill-gw` 的 MySQL（主分支镜像 `ab4ff20` 迁移到 `202612216001`，174 张表、7,284 行，含为演练加的 `drill_restore_check` 5,003 行，值含引号、括号、反斜杠、中文与二进制）。

| 步骤 | 命令 | 结果 |
| --- | --- | --- |
| 全量备份 | `mysql-backup.sh full --project i4drill-gw --dir target/i4prod/backups` | 92 KB，1 秒；记录 binlog 位置 `binlog.000002:484234`；`.sha256` 生成 |
| 备份后写入 | 新增 2 行、更新 1 行、删除 1 行、新建表 `drill_after_backup` 并写 3 行 | — |
| binlog 复制 | `mysql-backup.sh binlog …`（`BACKUP_UPLOAD_CMD='cp {} target/i4prod/upload/'` 模拟上传） | 复制并“上传”2 个已关闭 binlog，当前写入 `binlog.000003` |
| 恢复（只全量） | `restore-drill.sh --backup … --name i4prod-restore-full` | sha256 通过；174 张表逐表 `COUNT(*)` 与转储一致（7,284 行），Flyway `202612216001`；总耗时 13 秒 |
| 时间点恢复（全量 + binlog） | `restore-drill.sh --backup … --binlog-dir … --compare-live i4drill-gw` | 从 `binlog.000002:484234` 重放；175 张表（新增 `drill_after_backup`），7,288 行；与源库逐表行数完全一致、Flyway 一致；9 秒 |
| 截止时间恢复 | 同上加 `--until "2026-11-02 12:36:10"`（备份后写入发生在 12:36:20） | 恢复结果与全量一致（7,284 行），截止时间生效 |

临时容器与 compose 项目已删除。生产主机上的首次演练（真实数据量、异地副本下载）在上线前由协调人执行并补记录。

### MinIO 备份 + 恢复演练记录（2026-11-03，一期收尾切片 O）

源：临时 compose 项目 `odrill` 的 MinIO（`alpine/minio:RELEASE.2025-10-15T17-29-55Z`，桶 `shop-media`，对象含多级目录与带空格的 key）。

| 步骤 | 命令 | 结果 |
| --- | --- | --- |
| 首次镜像 | `minio-backup.sh mirror --project odrill --target <目录>`（`BACKUP_UPLOAD_CMD='mkdir -p <上传>/$(dirname {rel}) && cp {} <上传>/{rel}'` 模拟上传） | 3 个对象、2,064 字节，1 秒；钩子按对象 key 上传 3 个文件；`last-mirror.json` 写入 |
| 增量镜像 | 源端改 1 个、加 1 个、删 1 个后再执行 | 只复制并上传 2 个（改、加）；源端删除的对象在备份中保留 |
| 比对 | `minio-backup.sh check …` | 一致；篡改备份中的一个文件后 `check` 退出 1（sizes differ） |
| 钩子失败 | `BACKUP_UPLOAD_CMD=false` | 每个文件报“上传失败（本地副本保留）”，退出 1 |
| 恢复演练 | `minio-restore-drill.sh --backup <目录> --compare-live odrill` | 临时 MinIO（独立网络、随机凭证）恢复 4 个对象，备份 ↔ 恢复逐对象一致，线上桶每个对象都在恢复结果中；2–3 秒 |

临时容器与网络已删除。生产主机上的首次演练在上线前由协调人执行并补记录。

## 7. 安全基线对照（Docker 阶段）

| 基线（§10） | Docker 阶段 | 差距 |
| --- | --- | --- |
| 传输 TLS 1.2+ | Cloudflare 边缘 + 网关（TLS 1.2 / 1.3，Full (strict)）；容器间走 Docker 内部网络（明文） | 同主机内可接受；AWS 阶段 RDS / OpenSearch 走 TLS |
| 密钥不进代码与镜像 | secrets 文件 600、仓库外；买家站镜像只含可发布密钥 `pk_live_`（公开值） | 无 Secrets Manager 与自动轮换 |
| 数据库不暴露公网 | MySQL / Redis / OpenSearch / MinIO 控制台只绑 127.0.0.1，运维经 SSH 隧道 | OpenSearch 关闭安全插件（仅本机可达） |
| 静态加密 | 应用层加密敏感字段（`SHOP_DATA_KEY`）；磁盘加密取决于主机（建议云盘加密 / LUKS） | 待主机确定 |
| 管理后台 MFA、IP 白名单 | 应用强制 TOTP；IP 白名单在 Cloudflare WAF / Access（`admin.{base}`） | — |
| WAF、Bot Control | Cloudflare（免费版托管规则与 Bot Fight Mode；`hooks.{base}` 须豁免 Bot 拦截） | AWS 阶段 WAF |
| 人工访问 SSO + MFA | SSH 密钥 + 主机账号 | AWS 阶段 SSM |

## 8. 迁 AWS 时的替换点

脚本、告警规则、冒烟、回滚演练、数据初始化与环境无关，保留；替换的只有部署层：

| Docker 阶段 | AWS | 改动 |
| --- | --- | --- |
| `deploy/compose.prod.yaml` + `deploy/env/prod.env` | ECS 任务定义（web / worker / buyer-web / migrate）、ALB、CloudFront | 环境变量按 prod.env 搬到任务定义；`OPENSEARCH_REPLICAS=1`（多节点） |
| MySQL 容器 + `mysql-backup.sh` + binlog 复制 | RDS Multi-AZ，自动备份 14 天 + PITR，每周快照跨区复制 | 去掉备份 cron；恢复演练改为 RDS PITR 到新实例（`restore-drill.sh` 的逐表校验 SQL 可复用：`--compare-live` 换成连接新实例） |
| Redis 容器 | ElastiCache | `REDIS_HOST`；**参数组必须设 `notify-keyspace-events=Egx`**（托管 Redis 禁用 CONFIG，应用不再设置；不开启时会话能用，但过期后主体索引不清理，会话列表与远程登出读到已过期会话；变更 iteration-5 #300） |
| OpenSearch 容器 | OpenSearch Service（TLS + 认证） | `OPENSEARCH_URL` |
| MinIO | S3 + CloudFront | `S3_ENDPOINT` 留空、任务角色凭证、`S3_PUBLIC_BASE_URL` |
| SES SMTP 凭证（secrets） | SES（任务角色或 SMTP 凭证存 Secrets Manager） | — |
| `prod.secrets` | Secrets Manager / Parameter Store（总纲约定） | 部署脚本的预检逻辑改为检查参数存在 |
| `deploy-prod.sh` + 自托管 runner `shop-prod` | CI 构建推 ECR + `aws ecs run-task`（migrate）+ `update-service` | 工作流 `deploy-prod.yml` 换步骤，保留输入校验、environment 审批、迁移检查与冒烟 |
| lgtm + alloy（Grafana 告警邮件） | Amazon Managed Prometheus / Grafana（规则原样）或 CloudWatch | 联系点与 SMTP 配置迁到托管 Grafana |
| 网关域名虚拟主机 + Cloudflare 源站证书 | CloudFront（www / static）+ ALB（admin / open / hooks 按 Host 与路径规则）+ ACM 证书；DNS 可留在 Cloudflare（CNAME 到 CloudFront / ALB） | 网关 nginx 由 ALB / CloudFront 规则取代，路径隔离照 `domains.conf.template` 搬过去；`media.{base}` 下线（预签名直接指向 S3）；`S3_PUBLIC_BASE_URL` 改为 CloudFront 域名 |
