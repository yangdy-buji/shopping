# 部署总览（给 Agent 的入口）

> 写于 2026-12-11（main `e36eeb6`）。本页讲清**有哪些应用、它们怎么连、各环境在哪台机器、怎么部署**，细节步骤以各专题 runbook 为准（文中链接）。
> 专题 runbook 与本页冲突时以专题 runbook 和脚本为准，并顺手修正本页。

先读三条红线（第 9 节有完整清单）：

1. **不要手动 `docker compose up` 起 `shop` / `shop-staging` / `shop-cn-staging`**，一律经部署脚本（脚本负责镜像标签、密钥注入、迁移、网关重建、冒烟与版本记录）。单个容器重启用 `docker restart <容器>`。
2. **staging 不是沙箱**：2026-12-05 起官网 voyageseekllc.com（B2B）的后端就是 staging（[b2b-api.md](b2b-api.md) 第 2 步、设计变更 b2b-#46），重置数据、`down -v`、长时间停机都会影响线上询盘。
3. **生产主机还没有**：`scripts/deploy-prod.sh` 与 `deploy-prod` 工作流已就绪，但生产服务器未购买；任何生产部署、Cloudflare 改动先问用户。

## 1. 一句话架构

一个后端镜像 `shop-app`（Spring Boot 模块化单体，按 `SPRING_PROFILES_ACTIVE` 分 **migrate / web / worker** 三种角色，中国站多一个一次性角色 **site-init**）+ 两个前端镜像（`shop-buyer-web` Next.js、`shop-admin-web` Vite 静态站）+ 一个 nginx **网关**，依赖 MySQL、Redis、OpenSearch、MinIO（对象存储）、Mailpit（非生产收信），全部由仓库根的 `compose.yaml` 编排。外部渠道（支付、物流、税、短信、AI 等）以**业务包**（`plugins/`、`scenes/`，随镜像放在 `/app/plugins`）接入，非生产环境用本仓库构建的**模拟服务**替身。

## 2. 应用拓扑

```mermaid
flowchart TB
  subgraph Callers[请求方]
    direction LR
    B1[买家<br/>浏览器 / 小程序]
    B2[运营<br/>管理后台]
    B3[外部回调<br/>Stripe·PayPal·微信等]
    B4[Agent<br/>发品协议 / MCP]
  end
  GW[gateway（nginx）<br/>端口方式 8000 / 8001，或域名方式 www · admin · open · hooks · static · b2b-api]
  subgraph Roles[应用角色]
    direction LR
    BW[buyer-web<br/>Next.js 买家站 :3000]
    AW[admin-web<br/>管理后台静态站 :8080]
    WEB[web<br/>shop-app 接口角色<br/>全部 HTTP 接口]
    WK[worker<br/>shop-app 定时任务<br/>事件发布登记补投]
  end
  subgraph Deps[依赖（同一 compose 项目，端口只绑 127.0.0.1）]
    direction LR
    MY[(MySQL 8.4)]
    RD[(Redis 7.4)]
    OS[(OpenSearch 2.19)]
    MN[(MinIO)]
    MP[Mailpit]
  end
  subgraph Extra[部署时一次性角色与可选组件]
    direction LR
    MG[migrate<br/>一次性：Flyway 迁移<br/>每次部署先跑]
    SI[site-init<br/>一次性：仅中国站<br/>在迁移之后跑]
    MK[模拟服务<br/>mocks / cn-mocks<br/>非生产时 web / worker 调用]
    LG[lgtm + alloy<br/>可观测性，OBS=1 启用<br/>web 上报 OTLP]
  end
  Callers --> GW
  GW -->|/| BW
  GW -->|admin| AW
  GW -->|/api /open /mcp /webhooks| WEB
  GW -.->|static / media| MN
  BW -->|服务端渲染调 http://web:8080| WEB
  WEB -->|读写| Deps
  WK -->|读写| Deps
  Deps ~~~ Extra
  MY <---|建表 / 迁移| MG
  MY <---|写站点参数| SI
  classDef core stroke-width:2px
  class WEB,WK core
```

外部请求只经网关；web 与 worker 是同一镜像的两种角色，共用依赖；migrate 与 site-init 只在部署时跑一次。网关另把 static / media 直接转给 MinIO，web 与 worker 在非生产环境调用模拟服务。四个 compose 项目（`shop` / `shop-staging` / `shop-cn-staging` / `shop-prod`）都是这一套结构。

| 组件 | 镜像 / 来源 | 说明 |
| --- | --- | --- |
| `migrate` | `shop-app:<sha>`，`SPRING_PROFILES_ACTIVE=migrate` | 执行 Flyway 后退出；每次部署先跑，失败则不更新应用。迁移只前向（[release.md](release.md) 第 2 节） |
| `web` | 同上，`web`（中国站 `web,cn`） | 全部 HTTP 接口：`/api/buyer/v1`、`/api/admin/v1`、`/api/b2b/v1`、`/open/…`（含 MCP）、`/webhooks/…`；就绪探针 `:8081/actuator/health/readiness` |
| `worker` | 同上，`worker`（中国站 `worker,cn`） | Spring 调度 + ShedLock 的定时任务、Modulith 事件发布登记补投 |
| `site-init` | 同上，`cn,site-init`，`scripts/cn/init-site.sh` 用 `docker run` 起 | 中国站每次部署在迁移后跑（幂等）：启用 `vsshop.2c`、停用美国站与 B2B 身份、写站点参数 |
| `buyer-web` | `shop-buyer-web[-zh-cn]:<sha>`（`frontend/buyer-web/Dockerfile`） | 站点语言在**构建期**固定（`SHOP_SITE_LOCALE`），中国站镜像名带 `-zh-cn` 后缀；Stripe 可发布密钥也在构建期写入 |
| `admin-web` | `shop-admin-web:<sha>` | 非 root、监听 8080 |
| `gateway` | `nginx:1.30.6-alpine` + `deploy/docker/nginx/` 模板 | 启动时 `render-gateway.sh` 按环境变量渲染；端口方式（dev/staging 缺省）或域名方式（`SHOP_DOMAIN_MODE=1`，prod 必须，[domains.md](domains.md)）；限流、防洪也在这里 |
| 依赖 | `mysql`、`redis`、`opensearch`、`minio`、`mailpit` | 端口只绑 127.0.0.1（staging 的 MinIO / Mailpit 为了浏览器可达绑全部网卡） |
| 可观测性 | `lgtm`（Grafana + Tempo + Loki + Prometheus）、`alloy`，profile `obs` | `OBS=1` 部署时启动；之后普通部署不会停它。告警见 [alerting.md](alerting.md) |
| 模拟服务 | `deploy/docker/*-mock/`，profile `mocks`（美国站 9 个）/ `cn-mocks`（中国站 5 个） | 已切到真实测试环境的 Stripe / PayPal / EasyPost 不再构建与启动（`STRIPE_BASE_URL` 等为 `https://` 时自动跳过） |

业务包（支付、物流、税、发票、短信、AI、供应、发布、趋势、分析、客服桩）与场景包在镜像构建阶段由 `scripts/collect-plugins.sh` 收进 `/app/plugins`；本机调试叠加 `deploy/compose.plugins-local.yaml`（[spi-plugins.md](spi-plugins.md)）。业务包凭证走 `SHOP_SECRET_*`（第 5 节）。

## 3. 外部应用与依赖关系

本仓库之外、部署时会碰到的应用：

| 应用 | 用途 | 怎么接 | 在哪 | 注意 |
| --- | --- | --- | --- | --- |
| **Octopus**（`~/works/octopus`） | AI 模型统一出口（变更 ao-#1–#8） | channel-ai 经 **Pandora RPC**（`mw.sar` + Nacos）调 `CompletionPort:1.0`；按业务身份选：`AI_PROVIDER_2B` / `AI_PROVIDER_2C`（`octopus` 或缺省 `claude` 直连） | us 节点 = vs（`~/apps/octopus`），cn / pre 节点 = m2 | dev、staging 的 2b 已切 Octopus（env 文件），2c 与生产未切。选了 octopus 时部署脚本自动打开 Pandora，并检查调用方密钥 `SHOP_SECRET_<环境>_OCTOPUS_COMPLETION_SECRET`。**Octopus 推送任何分支都会自动部署 pre，推送前先问用户**。方案 `docs/plans/ai-octopus-centralization.md` |
| **xs**（邮件服务） | B2B 发信（b2b-#40） | 同样经 Pandora RPC + Nacos；`B2B_MAIL_CONNECTION=xs-b2b` 时启用 | m2 | 凭证 `XS_NACOS_*` 在 secrets，部署时生成 `.credentials` 只读挂进容器（`export_xs_credentials`）；Octopus 复用同一 Nacos 命名空间 |
| **Pandora SAR** | 上面两者的 RPC 运行时 | `scripts/stage-pandora-sar.sh` 把 `~/.pandora/mw.sar` 暂存进镜像构建上下文，校验 `deploy/pandora/manifest.sha256` | 每台构建机的 `~/.pandora/mw.sar` | 只经 Pandora 引入 Nacos，不直接依赖 Nacos 客户端 |
| **Passport** | 员工身份与权限（5-#785） | web-admin 做 OIDC 登录，user 模块 `PassportServiceClient` 调目录登记与成员对账；`STAFF_AUTH_MODE`（缺省 `LOCAL`） | 独立部署 | 切换、回滚与应急账号见 [passport-staff-login.md](passport-staff-login.md) |
| **MTL 配置中心** | 保管并下发 staging 的 secrets | `scripts/lib/mtl-config.sh`，`MTL_CONFIG_MODE`（staging 当前 `shadow`：只比对不覆盖） | `https://mtl.yangdy.com` | [mtl-config.md](mtl-config.md) |
| **Cloudflare** | DNS、TLS 边缘、Tunnel、Pages、R2、Turnstile | 生产网关作为源站（Full strict）；staging 的 `/api/b2b` 经 Tunnel 容器 `shop-staging-b2b-tunnel`（vs 上，接在 `shop-staging_default` 网络，直连后端容器） | 用户的 Cloudflare 账号 | **任何 Cloudflare 改动先列清单给用户确认**。staging `docker compose down` 后要把 Tunnel 容器重新接到网络（[b2b-api.md](b2b-api.md)） |
| **VoyageSeek 官网**（仓库 `yangdy-buji/voyageseek`，Pages 项目 `voyageseek`） | B2B 贸易站前台 | Pages Function 带边缘密钥 → Tunnel → staging 后端；后台“站点发布”写 R2 快照（`staging/` 前缀）并触发 Pages deploy hook 重建 | `voyageseekllc.com`（master）、`b2b.voyageseek.pages.dev`（b2b 分支预览） | **推站点 master 先问用户**；Pages 免费档每月 500 次构建（[b2b-site.md](b2b-site.md)） |
| 支付 / 物流 / 税 | Stripe、PayPal、EasyPost、Stripe Tax | 业务包 + `/webhooks/…` 回调 | — | dev、staging 2026-12-05 起都接三家**真实测试环境**（[stripe-test-mode.md](stripe-test-mode.md)、[paypal-test-mode.md](paypal-test-mode.md)、[easypost-test-mode.md](easypost-test-mode.md)）；回调经 `hooks-dev` / `hooks-staging` 子域 |
| 中国渠道 | 阿里云短信、快递鸟、微信支付、支付宝、诺诺发票 | 业务包；中国站 staging 全部用模拟服务（`cn-mocks`） | — | 各自 runbook `cn-*.md`；真实环境等阿里云（C5-1e） |
| 其他 SaaS | Claude API、PostHog、CJ、YouTube、Ayrshare、Zernio、SES | 业务包；dev 用对应模拟服务 | — | 生产地址与 `*_REF` 见 `deploy/env/prod.env` |

## 4. 机器与环境

### 4.1 机器

跨机地址一律用 Tailscale MagicDNS 名 `*.lykoi-qilin.ts.net`，不写 IP（tailnet 后缀 2026-11-27 改过一次，再变时全局替换）。

| 机器 | 是什么 | 跑什么 | ssh |
| --- | --- | --- | --- |
| **开发机**（`nym6.lykoi-qilin.ts.net`，16G Mac，Colima） | 日常开发、GitHub 自托管 runner、本机门禁 | dev（compose 项目 `shop`）；runner `shopping-dev-mac`（标签 `dev-local`） | — |
| **vs**（`vs.lykoi-qilin.ts.net`，Mac mini M4 16G，无头） | 服务器 | staging 整套（`shop-staging`）、dev 的模拟服务（`shop-mocks`）、Octopus us 节点、B2B Tunnel 容器 | `ssh vs-ts`（非交互可用） |
| **m6**（`m6.lykoi-qilin.ts.net`，12 核 16G Mac） | 第二条门禁通道 | 中国站 staging（`shop-cn-staging`，临时，阿里云就绪后迁走） | `ssh m6` |
| **m2** | 内部服务机 | xs、Octopus cn / pre 节点 | `ssh m2` |
| **walle**（Ubuntu x86_64） | 第三条门禁通道 | 只跑门禁，不部署 | `ssh walle` |
| 生产主机 | **尚未购买** | 将来的 `shop-prod` | — |

注意 **nym6 ≠ m6**：nym6 是开发机，m6 是另一台机器。

### 4.2 环境总表

| 环境 | 机器 | compose 项目 | 入口 | 触发 | 命令 | env 文件 |
| --- | --- | --- | --- | --- | --- | --- |
| **dev** | 开发机（模拟服务在 vs） | `shop`（模拟服务 `shop-mocks`） | 买家站 http://localhost:8000、后台 :8001、Mailpit :8025 | 合并到 main 后 `deploy-dev` 工作流自动 | `scripts/deploy-dev-local.sh` | `deploy/env/dev.env` |
| **staging**（美国站 + B2B 后端） | vs | `shop-staging` | http://vs.lykoi-qilin.ts.net:9000 / :9001；B2B 经 `b2b-api-staging.vsmall.cc` | 每天美东 05:00 开发机 launchd（`deploy/launchd/install-staging-deploy.sh`）触发 `deploy-staging` 工作流部署 **last-green**；可手动触发并指定提交 | `DEPLOY_ENV=staging scripts/deploy-dev-local.sh` | `deploy/env/staging.env` |
| **cn-staging**（中国站） | m6 | `shop-cn-staging` | http://m6.lykoi-qilin.ts.net:9010 / :9011 | 手动 | `DEPLOY_ENV=cn-staging scripts/deploy-dev-local.sh` | `deploy/env/cn-staging.env` + `cn-staging.site.env` |
| **prod**（未上线） | 生产主机（未购买） | `shop-prod` | `www / admin / open / hooks / static / media.vsmall.cc` | `deploy-prod` 工作流手动 + `production` 环境人工审批 | `scripts/deploy-prod.sh --sha <40 位>`（B2B 先行档加 `--profile b2b`） | `deploy/env/prod.env` / `prod-b2b.env` |

端口规律：dev 8000 系、staging 9000 系 / 1xxxx、cn-staging 9010 系 / 2xxxx、prod 只开 80 / 443（完整端口表见 [prod-docker.md](prod-docker.md) 第 2 节，cn-staging 见 [cn-staging-m6.md](cn-staging-m6.md)）。

未使用：`.github/workflows/deploy-dev-remote.yml`（留给将来的远程 dev 主机）、`infra/`（Terraform，AWS 就绪后再补）。GitHub 托管的 `ci`、`e2e-nightly`、`semgrep` 工作流 2026-12-14 起在公开仓库上自动跑，`ci` 为 PR 主门禁，本机门禁为备用（[local-gate.md](local-gate.md) 第 4 节）。

## 5. 配置分层（从低到高，后加载的覆盖先加载的）

| 层 | 位置 | 放什么 | 入库 |
| --- | --- | --- | --- |
| 1. 编排 | `compose.yaml`（+ prod 的 `deploy/compose.prod.yaml`，域名方式自动追加 `deploy/compose.domains.yaml`） | 服务结构、缺省值 | 是 |
| 2. 环境差异 | `deploy/env/<环境>.env` | 项目名、端口、内存、外部端点、开关（如 `AI_PROVIDER_2B`、`MTL_CONFIG_MODE`、`DEPLOY_SSH_HOST`）。**不放密钥** | 是 |
| 3. 站点变量（仅中国站） | `deploy/env/cn-staging.site.env`（`SHOP_SITE_ENV_FILE`） | 主机白名单、中国渠道模拟服务地址，经 compose `env_file` 注入后端 | 是 |
| 4. 密钥 | 部署机的 `~/.config/yuanyuan/<环境>.secrets`（600） | 数据加密密钥、初始管理员、第三方 key、webhook 签名、Nacos 凭证等；首次部署自动生成内部随机密钥，缺项只追加不改已有值 | **否** |
| 5. 本机覆盖 | `~/.config/yuanyuan/<环境>.local.env` | 临时切换（如 `MOCKS_HOST=local`、`AI_PROVIDER_2B=claude` 回退） | 否 |
| 运行时 | `sys_config` 表（可热调参数）、`feature_flag` 表（功能开关） | 阈值、开关；管理后台“系统设置” | 迁移写缺省 |

- secrets 里的 `SHOP_SECRET_*` 由 `export_spi_secrets` 过滤成 `~/.config/yuanyuan/<环境>.spi-secrets.env`，经 compose `env_file` 只给后端；业务包的连接配置写 `secret:<路径>` 引用它（[spi-plugins.md](spi-plugins.md)）。
- staging 的 secrets 在 **vs** 上、cn-staging 的在 **m6** 上，不在开发机（开发机同名文件已过时）。
- `SHOP_DATA_KEY` 丢了加密字段无法解密：生产的 secrets 由 `scripts/ops/config-backup.sh` 自动快照并加密异地备份，误删时部署拒绝重新生成（[config-backup.md](config-backup.md)）。
- 改了 env / secrets 后要**重新部署**才生效（容器创建时读入环境变量，`docker restart` 不生效）。

## 6. 部署流程

### 6.1 dev / staging / cn-staging：`scripts/deploy-dev-local.sh`

同一个脚本，按 `DEPLOY_ENV`（缺省 `dev`）读 `deploy/env/<环境>.env`。执行顺序：

1. **全量门禁核对**（仅 staging、cn-staging）：要部署的提交须等于或是 **last-green** 的祖先（每晚 02:30 `scripts/ci/nightly-full.sh` 在 main 上跑全量，结果在开发机 `~/.cache/shop-gate/nightly/`），否则拒绝，提示先 `scripts/ci/nightly-full.sh --now`。`SHOP_SKIP_FULL_GATE_CHECK=1` 显式跳过（记日志，只用于验证还没合并的部署改动）。
2. **转远端**：env 文件有 `DEPLOY_SSH_HOST`（staging → `vs-ts`，cn-staging → `m6`）时 `exec scripts/deploy-remote.sh <环境> deploy`：把当前提交 `git push` 到远端部署目录（`~/shop-deploy/<环境>`，推到 `refs/deploy/head` 后 `checkout -f`），再 ssh 到远端以 `SHOP_REMOTE_DEPLOY=1` 执行本脚本。本机必须是完整克隆（浅克隆拒绝）。之后的步骤都在远端机器上跑。
3. **门禁锁**：取与门禁相同的 mkdir 锁（缺省 `/tmp/shop-spi-gate.lock`；cn-staging 用 m6 的 `~/gate/lock`），避免镜像构建与门禁同时跑导致 Colima OOM。
4. **配置**：读 env 文件 → 本机覆盖 → MTL 下发（staging shadow）→ secrets（首次生成、缺项补齐）→ 业务包凭证、xs / Octopus 的 Nacos 凭证与 Pandora 开关 → 模拟服务位置（dev 的模拟服务在 vs）→ 告警 → 域名方式 → 公网主机名。
5. **构建**：标签 = `git rev-parse --short HEAD`（工作区脏则加 `-dirty`），构建 `shop-app`、`shop-buyer-web`、`shop-admin-web` 与自建模拟服务。部署 dev 时会**暂停开发机上运行中的 `shop-staging-*` 容器**（`PAUSE_STAGING_DURING_BUILD=0` 关闭），构建完恢复。
6. **依赖与迁移**：起 MySQL 等依赖与模拟服务 → `docker compose run --rm migrate` → 中国站跑 `scripts/cn/init-site.sh` → staging 建报表只读账号。
7. **应用**：`OBS=1` 时先起 lgtm / alloy → `up -d --no-build web worker buyer-web admin-web` → 网关（配置、上游端口或开关有变化才重建，cn-#100）。
8. **冒烟**：`/healthz`、买家站首页、后台首页、`/.well-known/agent-skills.json` 全部 200 → 追加 `~/.config/yuanyuan/<环境>.releases`（回滚取 N−1）→ 清理旧镜像（保留每个环境 N 与 N−1）。冒烟失败退出 1 并提示看日志。

常用变体：

```bash
scripts/deploy-dev-local.sh                                   # dev，部署当前检出的提交
OBS=1 scripts/deploy-dev-local.sh                             # 同时起可观测性
MOCKS_HOST=local scripts/deploy-dev-local.sh                  # vs 宕机时，dev 模拟服务临时改回本机
DEPLOY_ENV=staging scripts/deploy-dev-local.sh                # staging（转到 vs）
gh workflow run deploy-staging.yml --repo yangdy-buji/shopping -f ref=<40 位 sha>   # 经工作流部署指定提交（不填 ref 即 last-green）
DEPLOY_ENV=cn-staging scripts/deploy-dev-local.sh             # 中国站 staging（转到 m6）
```

各环境特有的坑：vs 见 [vs-server.md](vs-server.md)（Colima、DNS、端口转发、回退）；m6 见 [cn-staging-m6.md](cn-staging-m6.md)（外网慢用国内镜像源、与 m6 门禁互斥、门禁期间停中国站 staging 约 25 分钟、ssh 断开即中断可重跑）；runner 见 [self-hosted-runner.md](self-hosted-runner.md)。

### 6.2 生产：`scripts/deploy-prod.sh`

只手动：GitHub Actions → `deploy-prod` → 填完整 sha（留空 = last-green）与确认词 `shop-prod` → 开发机 runner 在 vs 上构建并推 ECR（`build-ship` 作业）→ `production` 环境审批人批准 → 在生产主机的自托管 runner（标签 `shop-prod`）上执行；回滚用 `rollback-prod` 工作流。全流程自动化盘点见 [automation.md](automation.md)。流程：预检（缺 live 密钥、证书、配置不合规 → 退出码 3 并列缺项）→ 迁移相对上次生产部署的前向兼容检查 → 构建 → 依赖 → 迁移 → 可观测性 → 应用 → 网关 → 只读冒烟 → 记录版本；失败时输出回滚命令。

```bash
scripts/deploy-prod.sh --check                  # 预检，任意机器可跑，不改任何东西
scripts/deploy-prod.sh --sha <40 位 sha>         # 部署（须检出该提交且工作区干净）
scripts/deploy-prod.sh --rollback <N−1 标签>     # 只换镜像，不跑迁移、不回滚数据库
scripts/deploy-prod.sh --profile b2b --check    # B2B 先行档（deploy/env/prod-b2b.env）
```

首次部署（主机要求、DNS 与证书、密钥清单、外部回调、备份）完整按 [prod-docker.md](prod-docker.md)；B2B 先行档按 [b2b-site.md](b2b-site.md)“B2B 部署档”；数据初始化 [data-init.md](data-init.md)；发布检查清单 [release.md](release.md) 第 3 节。

### 6.3 部署前提：代码进 main 的流程

部署的是 main 上（staging 是 last-green）的提交。代码进 main：分支 → PR（`gh … --repo yangdy-buji/shopping`）→ 本机门禁 `scripts/ci/local-ci.sh`（分层模式，纯文档 / 仅前端 / 相关 / 仅后端 / 全量）→ `scripts/ci/merge-check.sh` 核对 `target/local-ci/summary.md` 全部通过 → 合并 → 同时推 `github` 与 `origin`（内部 Gogs）。门禁模式与通道见 [local-gate.md](local-gate.md)。

## 7. 回滚与日常运维

| 要做什么 | 命令 / 入口 |
| --- | --- |
| 最快止血 | 管理后台“系统设置 / 参数与功能开关”关掉对应 `feature_flag`（其他实例最迟 30 秒生效） |
| 回滚 dev / staging 应用 | 按 [release.md](release.md) 第 5 节，N−1 取 `~/.config/yuanyuan/<环境>.releases` 倒数第二行；演练 `scripts/ops/rollback-drill.sh` |
| 回滚生产 | `scripts/deploy-prod.sh --rollback <N−1>` |
| 冒烟 | `scripts/ops/smoke.sh --buyer <买家站> --admin <后台> [--open <开放平台>]` |
| 在 staging / cn-staging 上执行命令 | `scripts/deploy-remote.sh <环境> run <命令…>`（先同步当前提交）或 `exec <命令…>`（不同步）；例：`scripts/deploy-remote.sh staging exec env COMPOSE_PROJECT_NAME=shop-staging docker compose --profile app logs --tail=200 web` |
| 看 dev 日志 | `docker compose --profile app logs --tail=200 web worker buyer-web gateway` |
| 重置 dev 数据 | `scripts/dev-reset.sh` |
| 备份恢复（生产） | `scripts/ops/mysql-backup.sh`、`scripts/ops/restore-drill.sh`（[prod-docker.md](prod-docker.md) 第 6 节） |
| 告警、值班、故障 | [alerting.md](alerting.md)、[oncall.md](oncall.md)、[incidents.md](incidents.md) |

数据问题不直接覆盖库：恢复到临时实例后人工修数（[rollback.md](rollback.md)）。

## 8. 排障速查

| 现象 | 先看 |
| --- | --- |
| 部署卡在“等待门禁锁” | 有门禁或另一部署在跑：`cat /tmp/shop-spi-gate.lock/pid`（m6 为 `~/gate/lock/pid`）；不要手动删别人持有的锁 |
| 构建或迁移 exit 137 | Colima VM OOM：确认没有门禁并行；dev 部署会暂停开发机上的 staging，其他大容器手动停 |
| staging 部署被拒“不是 last-green 的祖先” | 等每晚全量或跑 `scripts/ci/nightly-full.sh --now`；确属部署脚本改动验证才用 `SHOP_SKIP_FULL_GATE_CHECK=1` |
| dev 后端连不上模拟服务 | vs 是否在线、`deploy/launchd/install-mocks-tunnel.sh --status`；临时 `MOCKS_HOST=local` |
| 改了 secrets 不生效 | 需要重新部署，不是 `docker restart` |
| 官网写接口 403 / 发布一直“等待上线” | staging 的 `B2B_ALLOWED_ORIGINS`、`B2B_SITE_URL`（[b2b-api.md](b2b-api.md) 第 2 步） |
| AI 调用 `AGT_AI_UNAVAILABLE` | Octopus 节点（vs `~/apps/octopus/logs/`）、调用方密钥、Pandora 是否打开；回退：secrets 写 `AI_PROVIDER_2B=claude` 后重新部署 |
| m6 构建卡在下载依赖 / 拉镜像 | [cn-staging-m6.md](cn-staging-m6.md) 第 2 节（国内镜像源、先 `docker pull`） |

## 9. 需要用户批准的操作

以下操作 Agent 不能自行决定，先说明影响再问：

- 任何**生产**部署、回滚，以及购买服务器、账号或付费服务；
- 任何 **Cloudflare** 改动（DNS、Tunnel、Pages 变量与 hook、R2 令牌、Turnstile）；
- 推送 **Octopus** 的任何分支（会自动部署 pre）；推送官网仓库 **voyageseek 的 master**（会重建线上官网）；
- `docker compose down -v` 或任何删数据卷、重置 staging / cn-staging 数据的操作（staging 承载官网 B2B 流量）；
- 改 secrets 里的第三方真实凭证（key 让用户自己粘贴，不经对话、不入仓库、不写日志）；
- 切换 `STAFF_AUTH_MODE`、`MTL_CONFIG_MODE=enforce` 等影响登录或密钥来源的开关。

## 10. 相关文档索引

| 主题 | 文档 |
| --- | --- |
| 发布、迁移兼容、回滚 | [release.md](release.md)、[rollback.md](rollback.md) |
| 生产 Docker 主机 | [prod-docker.md](prod-docker.md) |
| 美国站线上环境资源清单与搭建顺序 | [../launch/us-prod-resources.md](../launch/us-prod-resources.md) |
| 域名、证书、网关模板 | [domains.md](domains.md) |
| vs（staging、dev 模拟服务） | [vs-server.md](vs-server.md) |
| 中国站 staging（m6） | [cn-staging-m6.md](cn-staging-m6.md) |
| 自托管 runner | [self-hosted-runner.md](self-hosted-runner.md) |
| 门禁 | [local-gate.md](local-gate.md) |
| 业务包 | [spi-plugins.md](spi-plugins.md) |
| B2B 官网与接口 | [b2b-site.md](b2b-site.md)、[b2b-api.md](b2b-api.md)、[b2b-chat.md](b2b-chat.md) |
| 员工登录 | [passport-staff-login.md](passport-staff-login.md) |
| MTL 下发 secrets | [mtl-config.md](mtl-config.md) |
| 外部测试环境 | [stripe-test-mode.md](stripe-test-mode.md)、[paypal-test-mode.md](paypal-test-mode.md)、[easypost-test-mode.md](easypost-test-mode.md)、`cn-*.md` |
| 数据初始化 | [data-init.md](data-init.md) |
| 架构与约束（设计） | `CLAUDE.md`、`docs/design/01-总纲/00-总纲.md`、`docs/design/01-总纲/16-工程与规范/` |
