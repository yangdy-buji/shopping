# 生产镜像：构建机构建、GHCR 分发、生产主机只拉取（build → ship → run）

依据：2026-12-16 用户提出生产镜像按 build、ship、run 走——在能解析内网 `repo.yangdy.com` 的构建机（vs）上构建，推到 GitHub 容器仓库（GHCR，私有），AWS 生产主机只拉镜像运行。这样生产主机不需要内部 Maven 仓库、不需要 Pandora SAR、也不用在 4 核主机上编译。部署脚本本来就支持只拉镜像（`REGISTRY`），本页补上构建推送一侧。

| 环节 | 在哪 | 命令 |
| --- | --- | --- |
| build + ship | vs（arm64，能解析 `repo.yangdy.com`，有 `~/.pandora/mw.sar`） | `scripts/build-push-images.sh --sha <40 位 sha>` |
| run | 生产主机 | `REGISTRY=ghcr.io/yangdy-buji` 写在 `prod.secrets`，`scripts/deploy-prod.sh --sha <同一 sha>`（或 deploy-prod 工作流） |

## 1. 镜像与标签

| 镜像 | 正式 | 彩排（`PROD_REHEARSAL=1`，[prod-rehearsal.md](prod-rehearsal.md)） |
| --- | --- | --- |
| 后端（web / worker / migrate 共用） | `ghcr.io/yangdy-buji/shop-app:<tag>` | 同左 |
| 买家站 | `ghcr.io/yangdy-buji/shop-buyer-web-prod:<tag>` | `…/shop-buyer-web-rehearsal:<tag>` |
| 管理后台 | `ghcr.io/yangdy-buji/shop-admin-web:<tag>` | `…/shop-admin-web-rehearsal:<tag>` |

- 标签 = `git rev-parse --short=12 <sha>`。`deploy-prod.sh` 拉取时用同样的 12 位（各机器 git 缺省缩写长度可能不同，所以两边都固定 12 位）。
- 平台缺省 `linux/arm64`（AWS t4g）。脚本构建后核对镜像架构，不对就失败；换 x86 主机时设 `IMAGE_PLATFORM=linux/amd64` 并在同架构的机器上构建。
- 买家站镜像在构建期写入 Stripe 可发布密钥（`pk_…`，不是秘密）和站点语言，所以正式镜像与彩排镜像分开构建：正式只接受 `pk_live_`，彩排只接受 `pk_test_`（与 `deploy-prod.sh` 预检同一规则），不匹配退出码 3。
- 后端镜像：脚本先跑 `scripts/stage-pandora-sar.sh`（vs 有 `~/.pandora/mw.sar` 且与 `deploy/pandora/manifest.sha256` 一致时打进镜像），内部 Maven 构件在 vs 上直连 `repo.yangdy.com`。

## 2. vs 上一次性准备

1. 建 GitHub 经典 PAT（yangdy-buji 账号，Settings → Developer settings → Personal access tokens (classic)），勾 `write:packages`（自动含读）。
2. 登录 GHCR（令牌从标准输入给，不进命令行历史）：
   ```bash
   docker login ghcr.io -u yangdy-buji --password-stdin   # 粘贴令牌后回车，再 Ctrl-D
   ```
3. 构建参数：`~/.config/yuanyuan/prod.secrets` 里只需要 `STRIPE_PUBLISHABLE_KEY`（彩排时再加 `PROD_REHEARSAL=1`）；也可以直接在命令前用环境变量给。脚本只读这两项，不读入 secrets 文件的其他内容。vs 上不要放生产的其他密钥。

## 3. 构建并推送

```bash
cd ~/works/shopping && git fetch origin && git checkout <40 位 sha>      # 必须是已合并到 main 的提交，工作区干净
scripts/build-push-images.sh --sha <40 位 sha>                           # 构建三个镜像并推送；--no-push 只构建核对
# 彩排镜像：
PROD_REHEARSAL=1 STRIPE_PUBLISHABLE_KEY=pk_test_… scripts/build-push-images.sh --sha <40 位 sha>
```

第一次推送后，GHCR 上的包缺省是私有的（在 GitHub → Packages 里能看到 `shop-app` 等三个包），保持私有。

## 4. 生产主机拉取并部署

1. 登录 GHCR（只读即可）：建议另建一个只勾 `read:packages` 的经典 PAT 给生产主机（一个 `write:packages` 的 PAT 两边共用也能用，但主机上留可写令牌没有必要）：
   ```bash
   docker login ghcr.io -u yangdy-buji --password-stdin
   ```
   凭证存在主机 `~/.docker/config.json`（运行部署的用户，含自托管 runner 的用户）。
2. `~/.config/yuanyuan/prod.secrets` 加 `REGISTRY=ghcr.io/yangdy-buji`。
3. 部署：检出同一个 sha，`scripts/deploy-prod.sh --sha <40 位 sha>`（或 deploy-prod 工作流）。脚本见到 `REGISTRY` 就不构建：本机没有对应标签的镜像时 `docker pull`，然后照常迁移、重启、冒烟。镜像没推上去时报“本机没有镜像”并退出 1。
4. 回滚同样只拉镜像：`scripts/deploy-prod.sh --rollback <12 位标签>`。

主机出站只需 `ghcr.io`（及其存储 `pkg-containers.githubusercontent.com`），不需要 `repo.yangdy.com`、`maven.pkg.github.com`、Maven 中央仓库。

## 5. 还没解决、放到主流程验证之后

用户 2026-12-16 提出：先验证主流程（下单、支付、发货、售后），家里的 RPC 依赖之后再处理——经 Pandora RPC 的 B2B 发信（xs）、AI 模型（Octopus）。这些都不是零售主流程的依赖；生产主机上 `PANDORA_ENABLED` 保持缺省 false。
