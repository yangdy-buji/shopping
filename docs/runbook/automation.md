# 研发 → 部署全流程自动化盘点（2026-12-19）

用户 2026-12-19 要求：整个研发部署生命周期能自动化的都自动化，尽量不用人工参与。本页按环节列出**现状、还剩哪些人工点、怎么自动化、状态**，
是这件事的进度入口；需要用户本人做的一次性动作同时记在 `docs/handoff.md` 第 24 条。

状态：✅ 已自动　🔧 本次（PR「发布流水线一键化」）自动化　👤 要用户一次性动作　❓ 要用户拍板（花钱或生产风险）　⏸ 暂不做（写明原因）

## 1. 开发、PR、合并

| 环节 | 现状 / 人工点 | 做法 | 状态 |
| --- | --- | --- | --- |
| 写代码、开 PR | Claude 线程完成 | — | ✅ |
| PR 门禁 | GitHub 托管 `ci` 在 PR 与 main 上自动跑（分层、5 片） | 新增汇总作业 **`ci-ok`**：全部作业通过或按范围跳过才绿，作为唯一的必需检查 | 🔧 |
| 合并 | 用户 12-17 授权“CI 通过就合并”，仍要线程自己盯着点合并；**main 没有分支保护**（工作流注释写着“main 受保护”，实际没有） | `ci-ok` 合入后给 main 开分支保护（必需检查 `ci-ok`）+ 仓库允许 auto-merge：线程开 PR 时直接开自动合并，绿了 GitHub 自己合 | 👤（`ci-ok` 已合入；Claude 的 GitHub 通道不允许改仓库设置，要你点一次） |
| 同步内部 Gogs（remote `origin`） | 靠合并的人手动推两边，云端会话推不到，常落后 | `deploy-dev` 工作流新增 `mirror-gogs` 作业：main 每次更新用开发机 runner 的 ssh 密钥推到 Gogs，失败不影响 dev 部署 | 🔧 |
| 依赖更新（Dependabot） | 积压 25 个 PR，没人合 | 小版本与补丁按生态合成一个 PR（`.github/dependabot.yml` groups），大版本单独提 | 🔧 |
| 依赖小版本自动合并 | — | CI 绿的补丁 / 小版本组 PR 自动合并（用户 2026-12-19 同意 D3，冻结结束后开） | ⏸ 冻结后 |
| 已合并分支、旧 worktree | 每小时清理已合并的本地分支与 worktree、每天清理远程分支（[branch-cleanup.md](branch-cleanup.md)） | 开发机 `.worktrees/` 里 prunable 的目录随分支清理一起 `git worktree prune` | ✅ / 后续顺手 |

## 2. 构建、发布、回滚

| 环节 | 现状 / 人工点 | 做法 | 状态 |
| --- | --- | --- | --- |
| 全量门禁、last-green | 开发机每晚 02:30 `nightly-full.sh` | — | ✅ |
| dev 部署 | 合并到 main 自动 | — | ✅ |
| staging 部署 | 原每周四 18:00 UTC | 每天美东 05:00 部署 last-green（用户 2026-12-19 定 D2；2026-12-24 起由开发机 launchd 触发，GitHub 定时常晚 5–12 小时，platform-spi #946；staging 承载官网 B2B，每次约 3 分钟中断放美国深夜） | 🔧 |
| 中国站 staging（m6） | 手动 | 中国站阿里云就绪后并入同一套流水线；现在 m6 与门禁抢资源，不自动 | ⏸ |
| **生产镜像构建 + 传输** | 在 vs 上手动两条命令（`build-prod-images.sh`、`ship-images.sh`） | 并入 `deploy-prod` 工作流的 `build-ship` 作业：开发机 runner 把提交推到 vs 的 `~/shop-deploy/prod-build`，在 vs 上构建并推 ECR（仓库变量 `PROD_REGISTRY`）或 SSH 直传（`PROD_SSH_TARGET`），与门禁共用锁，结束后把构建缓存压到 30 GB。脚本 `scripts/release/build-ship-remote.sh` / `build-ship.sh` | 🔧 |
| **生产部署** | 原来：vs 构建传输 → 再手动触发 `deploy-prod` 填 sha | 一次触发：sha 留空即发 last-green → 构建传输 → `production` 审批（镜像已就绪，批准后几分钟上线）→ 蓝绿切流 → 冒烟，冒烟失败自动切回 | 🔧（主机建好后首发验证） |
| 生产审批 | `production` 环境人工审批 | 上线初期保留一次点击审批（手机 GitHub 可批，用户 2026-12-19 定 D1） | ✅ 保留 |
| **生产回滚** | 登录主机敲 `deploy-prod.sh --rollback <标签>` | 新工作流 `rollback-prod`：手机上点一下，标签留空 = 上一个生产版本；蓝绿下排空期内几秒切回 | 🔧 |
| 生产 runner、环境审批人 | 未注册 / 未确认 | 主机建好后注册 runner（标签 `shop-prod`）；Settings → Environments → production 设审批人 | 👤 |
| 迁移前向兼容 | 预检自动比较上次生产部署 | — | ✅ |

## 3. 监控、告警、备份

| 环节 | 现状 / 人工点 | 做法 | 状态 |
| --- | --- | --- | --- |
| 主机内告警 | Grafana 规则 36 条，生产要 SMTP（`GF_SMTP_*`）才能发出 | 生产用 SES SMTP：SES 验证发件域 vsgoods.com、建 SMTP 凭证写 `prod.secrets` | 👤（已在 handoff 第 19 条④） |
| **外部可用性探测** | 没有：主机整台挂、网络或 Cloudflare 出问题时 Grafana 自己也发不出告警 | 新工作流 `prod-uptime`：GitHub 托管 runner 每 10 分钟探测 `PROD_UPTIME_URLS`，连续两次失败开 `prod-down` issue（邮件 / 手机推送），恢复自动关闭；0 成本 | 🔧（上线、撤掉 Access 后设变量启用） |
| 配置备份 | 脚本就绪，等 S3 桶（每月 < 1 美元） | handoff 第 18 条：确认后 Claude 建桶 | 👤 已列 |
| staging 合成流量 | 每日 15:30 UTC（变量开关） | — | ✅ |

## 4. 临时验证环境（验证机、DNS、隧道、Access）

| 环节 | 现状 / 人工点 | 做法 | 状态 |
| --- | --- | --- | --- |
| AWS 验证机建删 | 程序账号 `shop-verify-bot` + CLI，线程自己建删；栈带最长寿命自动终止 | — | ✅ |
| 阿里云验证机建删 | 程序账号 + 自签 RPC 脚本 | — | ✅ |
| Cloudflare DNS / 隧道 / Access 建删 | 靠内置浏览器里用户登录态调 API，登出就卡住（12-18 收尾就卡在这） | 用 Cloudflare API Token（只限 vsgoods.com 的 DNS、Tunnel、Access）走 API；**蓝绿发布线程正在建，本线程不重复** | 进行中（另一线程） |
| Tailscale 入网 key | 每开一台机器都要用户生成 auth key | 用户建一个 Tailscale **OAuth 客户端**（只给 `auth_keys` 写权限、tag `aws`），存 Roo；之后线程按需签发一次性、ephemeral key 写进 `/shop/verify/tailscale-authkey` | 👤 一次性 |
| 测试 webhook（Stripe / EasyPost） | 每次手工建删 | Stripe / EasyPost 测试模式 API 用测试密钥即可建删 webhook，下次开验证机时写进验证机脚本 | 后续 |
| 闲置机器 | 规则：遇阻塞先删机、机器存在就要在干活 | 栈带 `MaxLifetime` 自动终止；线程收尾清单 | ✅ |

## 5. 凭证

| 环节 | 现状 | 做法 | 状态 |
| --- | --- | --- | --- |
| Agent 取凭证 | Roo 凭证库，已开自动审批 | — | ✅ |
| 生产 live 密钥 | 用户在主机 `prod.secrets` 里粘贴 | 上线后迁 SSM Parameter Store，部署时由实例角色读取（不再登录主机粘贴）；分步计划已在 [mtl-config.md](mtl-config.md)“生产迁移计划” | ⏸ 上线后 |
| ECR 推送密钥 | 待用户生成 `shop-ecr-push` 密钥、同意 vs 装 awscli | handoff 第 19 条⑦ | 👤 已列 |

## 6. 用户拍板（2026-12-19 全部按建议）

- **D1 生产发布要不要自动**：建议上线初期保留“一键发布 + 一次审批”；跑稳一个月后再考虑 staging 稳定 N 天自动发生产。
- **D2 staging 改每天部署**：建议每天 10:00 UTC（美国太平洋时间凌晨 2 点）部署 last-green；代价是官网 B2B 每天约 3 分钟不可用。
- **D3 Dependabot 补丁 / 小版本自动合并**：建议冻结结束（美国站上线并稳定）后开启，大版本仍逐个评估。
