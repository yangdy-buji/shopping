# 美国站线上环境：资源清单与搭建顺序

> 写于 2026-12-12（main `30d2e30`）。本页只回答**要准备哪些资源、谁来办、按什么顺序**；每一步怎么做链接到对应 runbook，不在这里重复。
> 时间节点：代码冻结 2027-01-01，计划上线 2027-01-11（用户 2026-12-19 决定：冻结由 12-18 延后，上线顺延一周）。B2B 正式站在零售上线约 2 周后（A6），本页第 7 节单列。
> 必需项清单取自预检脚本的实际输出：在空的 secrets 目录上跑 `scripts/deploy-prod.sh --check`（零售档）与 `--profile b2b --check`（B2B 档），见第 4 节。

## 0. 结论

- **形态**：沿用已经就绪的“单台 Docker 主机 + Cloudflare”方案（[prod-docker.md](../runbook/prod-docker.md)），不改代码。设计文档的目标架构（ECS Fargate + RDS 等）等流量起来再迁，替换点见 prod-docker.md 第 8 节。
- **主机**：AWS EC2，4 vCPU / 16 GB，arm64（Graviton，如 `t4g.xlarge` 或 `m7g.xlarge`），gp3 100 GB，固定公网 IPv4。staging 跑在 vs（arm64）上，已经证明全套镜像在 arm64 上能构建和运行。
- **月费估算**：主机加存储、备份约 **110–135 美元/月**（1 年 Savings Plan 约 70–85 美元/月）。不含 Stripe、PayPal 手续费、EasyPost 运费和 3PL 费用，见第 6 节。
- **最长的路径不是机器**：SES 移出沙箱、Stripe 正式账号审核、PayPal Live 应用、EasyPost 生产 key 都要等对方审核，**现在就启动**。机器一天就能搭好。
- **域名先定**：源站证书、DNS、SES 发信身份，以及 Stripe、PayPal、EasyPost、Google 的回调地址，都绑在基础域名上。A3 决定另买品牌 .com 作主域名，但域名还没定。**这些外部登记要等域名定了再做**，否则要做两遍。机器、账号审核、SES 移出沙箱不受影响，可以先做。

## 1. 待你决定的 5 件事（定了才能下单）

| # | 事项 | 建议 | 影响 |
| --- | --- | --- | --- |
| U1 | 主机规格 | **4 vCPU / 16 GB**。`deploy/env/prod.env` 的内存上限按 16 GB 写（容器合计约 13.5 GB），而且镜像在主机上构建，还要另外约 3 GB。8 GB 方案（[preview-deployment.md](../plans/preview-deployment.md)，未采纳的草案）需要重写内存上限，并把镜像改为在别处构建。2026-12-17 镜像已改在 vs 构建，在 t4g.large（8 GB + 2 GB swap）验证机上实测：部署后已用约 6.4 GB、可用只剩约 1.3 GB，增量部署时 swap 用到约 1.8 GB（几乎无流量）；web、worker 各约 1.5 GB，OpenSearch 约 0.9 GB，lgtm 约 0.8 GB。结论仍用 16 GB（t4g.xlarge） | 月费差约 50 美元 |
| U2 | AWS 区域 | **us-east-1**（`infra/README.md` 的建议；价格最低、服务最全）。备选 us-west-2，离业务日时区洛杉矶近，但访客经 Cloudflare 边缘接入，源站在哪个区域对访客延迟影响很小 | SES 区域、备份桶区域随它定 |
| U3 | 基础域名 | 按 A3：**12-20 前 T-Mobile 申诉没有解决，就用品牌 .com**，vsmall.cc 跳转过去。请尽快买下并告诉我域名 | 第 3 节所有“绑域名”的项。`prod.env` 的 `SHOP_BASE_DOMAIN` 要改一行 |
| U4 | 生产是否依赖家里的机器 | **零售上线不依赖**：生产主机不调 vs 上的 Octopus、m2 上的 xs。AI 功能（`agent.ai`）上线时保持关闭，以后要开就直连 Claude API。B2B 发信直接走 SES SMTP（预检已经要求 `B2B_MAIL_HOST`），不经 xs。以后要接 Octopus 或 xs，再给生产主机装 Tailscale，ACL 只放行需要的端口 | 生产可用性不受家里断电、断网影响 |
| U5 | 运维入口 | **生产主机装 Tailscale**，SSH 只走 tailnet，安全组不开 22。公网只放行 Cloudflare 网段的 80 / 443。备选 AWS SSM Session Manager | 和 vs、m6 的运维方式一致，`ops.{base}`（Grafana）经隧道访问 |

## 2. 云资源（AWS）

| 资源 | 规格 / 做法 | 谁办 | 估算月费 | 状态 |
| --- | --- | --- | --- | --- |
| AWS 账号 | 开 MFA；建只读和管理两个 IAM 身份；开账单告警（如 150 美元） | 你（付费，需你批准） | — | 11-02 时说过“正在申请”，**请确认是否已开通** |
| EC2 主机 | U1 / U2；Ubuntu 24.04 arm64；关闭“终止保护”以外的默认值；开启详细监控可选 | 你下单，我初始化 | 约 98 美元（t4g.xlarge 按需）或 约 119 美元（m7g.xlarge，性能稳定，不受 CPU 积分限制） | 待 U1、U2 |
| 系统盘 / 数据盘 | gp3 100 GB，开启 EBS 加密（安全基线“静态加密”） | 同上 | 约 8 美元 | — |
| 公网 IPv4 | 弹性 IP，绑定主机（DNS 指向它） | 同上 | 约 3.6 美元 | — |
| 安全组 | 入站只放行 Cloudflare 网段的 80 / 443（网段同 `prod.env` 的 `GATEWAY_REALIP_FROM`）；出站全开 | 我配置，你确认 | 0 | — |
| EBS 快照 | DLM 每日快照，保留 7 天（整机兜底，和下一行的数据库备份互补） | 我配置 | 约 3–5 美元 | — |
| 异地备份桶 | S3，**另一个区域**，开启版本控制，生命周期 ≥ 14 天。主机挂 IAM 角色（只允许写这个桶），`BACKUP_UPLOAD_CMD=aws s3 cp …`，凭证不进 secrets 文件。备选 Cloudflare R2（已在用，10 GB 内免费，但要在 secrets 里放静态令牌） | 你建桶或授权我建 | 约 1–3 美元 | — |
| SES | U2 同区域；验证发信域名（第 3 节）；**申请移出沙箱**（AWS 人工审核，通常 1–3 天，要写明退信与投诉处理）；建 SMTP 凭证 | 你提交申请，我写申请文案 | 按量 0.10 美元 / 千封，上线初期 < 1 美元 | **现在就申请** |

主机初始化（我来做，按 [prod-docker.md](../runbook/prod-docker.md) 第 1、3 节）：Docker 27+ 与 Compose v2.24+；`vm.max_map_count=262144`；2 GB swap；工具 git、jq、python3 等；`/var/backups/shop-prod`；克隆仓库；备份 cron（第 6 节）；Tailscale。

## 3. 域名、DNS 与证书（Cloudflare，全部等 U3）

| 资源 | 做法 | 谁办 |
| --- | --- | --- |
| 品牌 .com | 购买后把 NS 指到 Cloudflare（免费版即可） | 你（付费） |
| DNS 记录 | `@`、`www`、`admin`、`open`、`hooks`、`static`、`media`、`go` 指向弹性 IP，全部橙云；不加 AAAA；`ops` 不建公网记录（[domains.md](../runbook/domains.md) 第 5 节）。零售档不需要 `b2b-api`（B2B 正式上线时再加，第 7 节） | 我列清单，你确认后改（Cloudflare 改动都要你批准） |
| SSL / 安全设置 | Full (strict)、Always HTTPS、TLS 1.2、HTTPS 重写；**Bot Fight Mode 保持关闭**（会拦截支付和物流回调）；`www` 按 IP 限流 120 次 / 10 秒；`admin` 加 Cloudflare Access 或按办公 IP 放行 | 同上 |
| 源站证书 | Cloudflare Origin CA，`{base}` 与 `*.{base}`，15 年；放主机 `/etc/shop/tls/`（预检检查它覆盖全部主机名） | 你在 Cloudflare 生成，我放上主机 |
| 发信 DNS | SES Easy DKIM 三条 CNAME、`bounce` 的 MX 与 SPF、`_dmarc`（先 `p=none`），全部灰云（[domains.md](../runbook/domains.md) 第 8 节） | 同 DNS 记录 |
| vsmall.cc 跳转 | 改用 .com 后，vsmall.cc 整站 301 到 .com（Cloudflare Redirect Rule）；上线当天按 handoff 给 Forcepoint 等发重新分类通知 | 同 DNS 记录 |

## 4. 第三方生产账号与密钥

### 4.1 零售上线必需（缺了预检拒绝部署）

预检实际输出的 10 项缺失：

| 密钥 / 配置 | 来源 | 前置 | 谁办 | 状态 |
| --- | --- | --- | --- | --- |
| `GATEWAY_TLS_DIR` 证书 | 第 3 节源站证书 | U3 | 你 + 我 | 待域名 |
| `BOOTSTRAP_ADMIN_EMAIL` | 第一个管理员的真实邮箱 | — | 你告诉我 | 待定 |
| `STRIPE_API_KEY`（建议受限密钥 `rk_live_`）、`STRIPE_PUBLISHABLE_KEY` | Stripe **正式账号**：完成企业验证（VoyageSeek LLC、EIN、负责人身份），结算账户用 Airwallex（A5 已开户），设置账单描述符 | Stripe 审核 | 你 | 沙盒在用，正式账号待激活 |
| `STRIPE_WEBHOOK_SECRET` | Stripe Dashboard（live）建 webhook `https://hooks.{base}/webhooks/stripe`，事件清单见 prod-docker.md 第 3 节第 9 步 | 正式账号 + U3 | 你建，我给事件清单 | — |
| `EASYPOST_API_KEY` | EasyPost **Production key**（账户要绑定付款方式，运费从这里扣） | 付款方式 | 你 | 测试 key 在用 |
| `EASYPOST_WEBHOOK_SECRET` | 我方生成（`openssl rand -hex 32`），同时填到 EasyPost webhook `https://hooks.{base}/webhooks/logistics/easypost` 和 secrets | U3 | 我生成，你填到 EasyPost | — |
| `MAIL_HOST` / `MAIL_USERNAME` / `MAIL_PASSWORD` | SES SMTP 凭证（587 + STARTTLS） | SES 移出沙箱 + 发信域名验证 | 你在控制台生成，自己粘贴进 secrets | — |

密钥一律由你自己粘贴进主机的 `~/.config/yuanyuan/prod.secrets`，不经对话、不进仓库。内部随机密钥（`SHOP_DATA_KEY` 等 11 项）首次部署自动生成，**生成后立即离线备份 secrets 文件**（丢了 `SHOP_DATA_KEY`，加密的收货地址就解不开，数据库备份也没用）。

### 4.2 强烈建议上线前配好（预检只警告）

| 项 | 做法 | 谁办 | 备注 |
| --- | --- | --- | --- |
| 告警邮件 `GF_SMTP_*` | 复用 SES SMTP，发件人如 `alerts@{base}`，收件人 `alert@voyageseekllc.com` | 同 MAIL_* | 没配就收不到生产告警（[alerting.md](../runbook/alerting.md)） |
| PayPal Live：`PAYPAL_CLIENT_ID` / `PAYPAL_CLIENT_SECRET` / `PAYPAL_WEBHOOK_ID` | PayPal **企业账号**里建 Live REST 应用，订阅 11 个事件。webhook URL 按 staging 实测可用的形式 `https://hooks.{base}/webhooks/payment/paypal/<连接 id>` 登记，登记前我再核对一次路径（[paypal-test-mode.md](../runbook/paypal-test-mode.md) “切到生产”里写的是旧别名 `/webhooks/paypal`） | 你 | 不配，收银台就不显示 PayPal；$0.01–$0.49 的订单只能走 PayPal（5-#782） |
| Stripe Tax | 在 Stripe 开通；**各州销售税 nexus 登记**由财务做 | 你 / 财务 | 是否调用由开关 `tax.stripe` 控制；没开时用备用税率表 |
| 3PL | 签一家（A4：ShipMonk / ShipHero）。拿到仓库地址后，初始化运费模板与发货地址。一期没有 3PL 的 WMS 适配，发货交接方式要另定 | 你 | 影响首单能否发出 |
| 值班与 P1 通知 | 值班名单、`ALERT_WEBHOOK_URL`（如钉钉、Slack） | 你 | 外部条件 E9 |

### 4.3 可以上线后再接（缺了只是功能不显示）

Google / Apple 登录（BL-A07 已定为上线后再测；回调地址见 domains.md 第 6 节）、Apple Pay 域名验证、PostHog / GA4（开关缺省关闭，打开前要律师确认隐私政策披露）、Claude API（`agent.ai` 缺省关闭）、CJ（生产必须用和预发不同的 CJ 账号；首批自有 SKU 不需要）、外部客服工具（一期是通用桩）、发帖渠道（Ayrshare / Zernio）、YouTube 趋势。

## 5. 部署与运维资源

| 资源 | 做法 | 谁办 |
| --- | --- | --- |
| GitHub `production` 环境 | yangdy-buji/shopping → Settings → Environments 新建 `production`：Required reviewers 至少 1 人，Deployment branches 只允许 `main` | 你（仓库管理员） |
| 生产主机自托管 runner | 名称 `shop-prod-1`，标签只用 `shop-prod`（不加 `dev-local`），[self-hosted-runner.md](../runbook/self-hosted-runner.md) | 我（注册令牌要你在 GitHub 上生成） |
| secrets 离线备份 | 密码管理器或离线介质，和数据库备份分开存 | 你 |
| 管理后台账号 | 首次登录绑定 TOTP、改密码；运营、客服、财务按预置角色建号。员工登录先保持 `STAFF_AUTH_MODE=LOCAL`，Passport 切换另行演练 | 你 + 我 |

## 6. 月费估算（以官网当前价格为准）

| 项 | 月费（美元） |
| --- | --- |
| EC2 4 vCPU / 16 GB arm64 | 98–119（1 年 Savings Plan 约 60–75） |
| gp3 100 GB + EBS 快照 | 11–13 |
| 弹性 IP | 3.6 |
| S3 异地备份、SES、出站流量 | 2–5 |
| Cloudflare 免费版（DNS、代理、Origin 证书、Access ≤ 50 人、R2 10 GB 内） | 0 |
| **合计** | **约 115–140；Savings Plan 约 75–95** |
| 一次性 / 年费 | 品牌 .com 约 10–20 美元/年 |
| 按量（不在上表） | Stripe 2.9% + 30¢、PayPal 约 3.49% + 49¢、Stripe Tax 0.5% / 笔、EasyPost 面单费与运费、3PL 仓储与出库费 |

建议先按需付费跑 1–2 个月，规格确认后再买 Savings Plan。

## 7. B2B 正式站（零售上线约 2 周后，A6）

现在官网 voyageseekllc.com 的后端是 staging。正式站切到生产时还需要：

- 预检 B2B 档多出的 10 项：R2 站点桶的读写令牌（`B2B_SITE_S3_*`，前缀 `prod/`）、Pages 生产分支 deploy hook（`SITE_DEPLOY_HOOK_VOYAGESEEK`）、边缘密钥 `B2B_EDGE_KEYS`、Turnstile **正式** site key / secret（现在用的是测试 key）、`B2B_MAIL_*`（SES SMTP，可与零售共用凭证）。
- DNS 加 `b2b-api.{base}`，Pages Function 改指向生产；Tunnel 是否保留另定。
- B2B T/T 单独银行账户（A7，你办）；`chat.ai` 先“只建议、人工确认”两周。
- 和零售合并为一份完整预检：launch/checklist-record.md 第五节第 3 条。

步骤见 [b2b-site.md](../runbook/b2b-site.md)“B2B 部署档”与 [b2b-api.md](../runbook/b2b-api.md)。

## 8. 搭建顺序

| 阶段 | 时间 | 内容 | 谁 |
| --- | --- | --- | --- |
| A. 立即启动 | 12-12 起 | 定 U1–U5；确认 AWS 账号；**提交 SES 移出沙箱申请**；**Stripe 正式账号企业验证**；PayPal 企业账号与 Live 应用；EasyPost 绑定付款方式、拿 Production key；3PL 询价；买 .com（U3） | 你；我写 SES 申请文案、整理 Stripe 资料清单 |
| B. 主机 | 下单后 1 天 | 开 EC2、安全组、弹性 IP、EBS 快照、备份桶；初始化主机、Tailscale、runner；`deploy-prod.sh --check` 只剩“待域名、待密钥”几项 | 你下单，我做其余 |
| C. 域名 | 域名定下后 1 天 | Cloudflare DNS 与安全设置、Origin 证书、SES 域名验证（DKIM 生效通常几十分钟到 72 小时） | 我列清单，你确认后执行 |
| D. 密钥与回调 | 账号审核通过后 | 粘贴 live 密钥；登记 Stripe、PayPal、EasyPost webhook；预检全部通过 | 你粘贴，我核对 |
| E. 首次部署与验证 | 12-28 前 | `deploy-prod` 工作流部署；离线备份 secrets；数据初始化（[data-init.md](../runbook/data-init.md)）；生产主机上做一次备份恢复演练；告警可达验证；**数据初始化前在这台机器上做类生产压测**（外部条件 E2）；公网只读冒烟 | 我；部署与压测要你批准 |
| F. 上线 | 2027-01-11 | 关闭 Cloudflare Access 对 `www` 的保护（如果预演期开了）；真实小额订单走一遍（卡、PayPal、发货、退款）；通知各安全厂商重新分类 | 你 + 我 |

**会卡住上线的外部条件**（任何一项没到位就不能对外开放）：SES 移出沙箱（否则买家收不到验证码，无法登录）、Stripe 正式账号、EasyPost Production key、3PL 仓库地址、首批 SKU 到仓（A2），以及律师审阅（E3）。

## 9. 相关文档

- 部署总览与红线：[deployment-overview.md](../runbook/deployment-overview.md)
- 生产主机、密钥清单、备份恢复、迁 AWS 替换点：[prod-docker.md](../runbook/prod-docker.md)
- 域名、Cloudflare、SES DNS、外部回调地址：[domains.md](../runbook/domains.md)
- 告警：[alerting.md](../runbook/alerting.md)；发布与回滚：[release.md](../runbook/release.md)
- 上线检查表与外部条件：[checklist-record.md](checklist-record.md)；待你决定的事项：[handoff.md](../handoff.md)
