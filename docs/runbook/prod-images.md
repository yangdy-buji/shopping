# 生产镜像：构建机构建、推 ECR 或 SSH 直传、生产主机只运行（build → ship → run）

> **2026-12-18 起正式机走 Amazon ECR**（jack 同意）：12-17 验证时 vs 到 AWS 的 Tailscale 直连断开、走中继只有 200–300 KB/s，首次全量传了约 42 分钟；推 ECR 走公网 HTTPS、按层去重，主机在同区域拉取很快。SSH 直传（save / pussh）保留，给验证机和 ECR 不可用时用。ECR 的做法见 §7。

依据：2026-12-16 用户提出生产镜像按 build、ship、run 走，并提出用 SSH 直传、不建镜像库。在能解析内网 `repo.yangdy.com` 的构建机（vs）上构建，经 Tailscale 上的 SSH 把镜像直接装进 AWS 生产主机，主机只运行。生产主机因此不需要内部 Maven 仓库、Pandora SAR、镜像库令牌，也不用在 4 核主机上编译。

| 环节 | 在哪 | 命令 |
| --- | --- | --- |
| build | vs（arm64，能解析 `repo.yangdy.com`，有 `~/.pandora/mw.sar`） | `scripts/build-prod-images.sh --sha <40 位 sha>` |
| ship | vs → 生产主机（Tailscale SSH） | `scripts/ship-images.sh --sha <40 位 sha> <ssh 目标>` |
| run | 生产主机 | `NO_BUILD=1 scripts/deploy-prod.sh --sha <同一 sha>` |

## 1. 镜像与标签

| 镜像 | 正式 | 彩排（`PROD_REHEARSAL=1`，[prod-rehearsal.md](prod-rehearsal.md)） |
| --- | --- | --- |
| 后端（web / worker / migrate 共用） | `shop-app:<tag>` | 同左 |
| 买家站 | `shop-buyer-web-prod:<tag>` | `shop-buyer-web-rehearsal:<tag>` |
| 管理后台 | `shop-admin-web:<tag>` | `shop-admin-web-rehearsal:<tag>` |

- 标签 = `git rev-parse --short=12 <sha>`。`deploy-prod.sh` 也固定 12 位（各机器 git 缺省缩写长度可能不同，两边必须一致）。
- 平台缺省 `linux/arm64`（AWS t4g）。构建脚本构建后核对镜像架构，不对就失败；换 x86 主机时设 `IMAGE_PLATFORM=linux/amd64`，在同架构的机器上构建。
- 买家站镜像在构建期写入 Stripe 可发布密钥（`pk_…`，不是秘密）和站点语言，所以正式镜像与彩排镜像分开构建：正式只接受 `pk_live_`，彩排只接受 `pk_test_`（与 `deploy-prod.sh` 预检同一规则），不匹配退出码 3。
- 后端镜像：构建脚本先跑 `scripts/stage-pandora-sar.sh`（vs 有 `~/.pandora/mw.sar` 且与 `deploy/pandora/manifest.sha256` 一致时打进镜像；没有就不带，应用照常启动），内部 Maven 构件在 vs 上直连 `repo.yangdy.com`。
- vs 同时跑 staging：生产镜像标签是 12 位、staging 是 7 位，买家站仓库名也不同，互不覆盖。staging 部署时的镜像清理可能删掉较早构建的生产镜像，所以 build 之后紧接着 ship。

## 2. 一次性准备

**构建机（vs）**

- 构建参数：`~/.config/yuanyuan/prod.secrets` 里只需要 `STRIPE_PUBLISHABLE_KEY`（彩排时再加 `PROD_REHEARSAL=1`），或者在命令前用环境变量给。构建脚本只读这两项，不读入 secrets 文件的其他内容；vs 上不要放生产的其他密钥。
- 装 `zstd`（`brew install zstd` / `apt install zstd`）。

**生产主机**

- 加入 tailnet（用户本人操作）：在 Tailscale 后台生成一个**一次性** auth key，在主机上执行 `sudo tailscale up --auth-key=<key>`（或不带 key 执行后在浏览器里批准）。key 只由本人使用，不写进任何文件或聊天。主机安全组照旧只放 Cloudflare 的 80/443，**不开公网 22**，SSH 只在 tailnet 内可达。
- SSH：用 Tailscale SSH（`tailscale up --ssh`，按 tailnet ACL 授权），或主机自带的 sshd（只监听 tailnet 地址，放 vs 的公钥）。下文的 `<ssh 目标>` 是 `用户@Tailscale 机器名`，如 `ubuntu@shop-prod`。
- SSH 用户能直接执行 docker（`sudo usermod -aG docker ubuntu`，重新登录生效），主机装 `zstd`。

## 3. 构建、传输、部署

```bash
# vs 上
cd ~/works/shopping && git fetch origin && git checkout <40 位 sha>      # 已合并到 main 的提交，工作区干净
scripts/build-prod-images.sh --sha <40 位 sha>
scripts/ship-images.sh --sha <40 位 sha> ubuntu@shop-prod
# 彩排镜像：两条命令前都加 PROD_REHEARSAL=1（构建时可发布密钥用 pk_test_…）

# 生产主机上（或 deploy-prod 工作流：在 prod.secrets 写 NO_BUILD=1，部署脚本读入后就不构建）
git fetch && git checkout <40 位 sha>
NO_BUILD=1 scripts/deploy-prod.sh --sha <40 位 sha>
```

- `ship-images.sh` 缺省 `SHIP_MODE=auto`：构建机装了 `docker pussh` 就按层增量传（§5），否则退回 `save`。`SHIP_MODE=save` 是一条管道 `docker save … | zstd | ssh 主机 'zstd -d | docker load'`，不落地中间文件，结束时打印压缩后传了多少 MB 和耗时，作后备。
- 主机上已有同一镜像的跳过，传完逐个核对。“同一镜像”按各层内容哈希（`RootFS.Layers`）判断，不比镜像 id：主机开了 containerd 镜像存储时，同一镜像的 id 和构建机上不同。
- `deploy-prod.sh` 见到 `NO_BUILD=1` 就不构建：本机没有对应标签的镜像时报“本机没有镜像”并退出 1（先 ship）。之后照常迁移、重启、冒烟。

## 4. 回滚与保留

主机每次部署成功后清理旧镜像：每个镜像仓库保留最近 3 个标签，另外总保留最近两次部署记录（`prod.releases`）的标签（`scripts/lib/deploy-common.sh` 的 `cleanup_images`）。回滚到上一版不需要重新传：

```bash
NO_BUILD=1 scripts/deploy-prod.sh --rollback <上一版 12 位标签>     # tail -n 2 ~/.config/yuanyuan/prod.releases
```

更早的版本已被清理时，在 vs 上重新 build + ship 那个 sha 再回滚。

## 5. 体积与增量传输

原理和网盘“秒传”一样：镜像每层以内容哈希命名，主机已有的层不用再传。要让它真正省流量，需要两件事。

**按层传**：`SHIP_MODE=pussh scripts/ship-images.sh --sha <sha> <ssh 目标>` 用开源的 [unregistry](https://github.com/psviderski/unregistry)（`docker pussh`）。它经 SSH 在主机上临时起一个 registry 容器，只推主机缺的层，推完就停，不开放端口。传之前脚本打印“主机缺 x/y 层”。
- 构建机安装：`brew install psviderski/tap/docker-pussh`，再按 README 链接到 `~/.docker/cli-plugins/`。
- 主机第一次用时要能从 ghcr.io 拉 unregistry 镜像；建议主机开启 Docker 的 containerd 镜像存储，否则镜像会存两份。
- 2026-12-17 验证机实测 arm64 可用后改为缺省（`auto`）；`SHIP_MODE=save` 始终保留作后备。

**没改的层哈希不变（可复现构建）**：
- 根 pom 设了 `project.build.outputTimestamp`，jar 内条目时间固定，代码没变的模块两次构建字节相同。
- 后端层顺序：JRE、系统包、OTel agent、依赖 jar（含 bmf、atlas 等内部正式版）在稳定层；每次发版会变的是 snapshot-dependencies（我们自己的模块）、application、plugins。
- 核对：同一提交连续构建两次，`scripts/image-layers.sh shop-app:<旧标签> shop-app:<新标签>` 应为全部相同；改一行业务代码后再比，只有末尾几层不同。
- 买家站的 standalone 输出（含 node_modules）目前是一层，代码一改整层都要传。实测后若这一层太大，再把 node_modules 拆成单独一层。

vs 实测（2026-12-16）：首次全量三个镜像压缩后约 502 MB（后端 380、买家站 87、管理后台 35）；改一行后端代码、带缓存构建只传应用层约 14 MB，两个前端不用传。构建一次约 4 分钟。

注意：
- 带缓存构建会一直复用 apt 那一层，系统安全更新不会自动进镜像。每月或有重要 CVE 时做一次 `BUILD_NO_CACHE=1` 构建，那一次后端约多传 30 MB（缓存全丢时最多约 190 MB）。
- vs 的构建缓存会持续增长（两轮实测从 46 GB 涨到 64 GB）。定期执行 `docker builder prune -f --keep-storage 30GB`，保留最近的缓存。

AWS 验证机实测（2026-12-17，t4g.large，vs 经 Tailscale 直连，瓶颈是 vs 上行约 0.8 MB/s）：

| 步骤 | 结果 | 耗时 |
| --- | --- | --- |
| 首次全量传输（save） | 479 MB，三个镜像核对一致 | 632 秒 |
| 首次彩排部署 | 冒烟全过 | 439 秒 |
| 改一行后端代码，增量构建 | 只有后端 1 层变化 | 224 秒 |
| 增量传输（pussh） | 主机缺 1/37 层，约 14 MB | 112 秒（含首次拉 unregistry 镜像） |
| 部署增量版本 | 冒烟 16 项全过 | 388 秒 |
| 回滚到上一版 | 冒烟 16 项全过，不重传 | 187 秒 |

web 只有一个实例、后端启动约 150 秒，每次发版和回滚买家站会中断两三分钟（未实测中断时长）。内存实测见 `docs/launch/us-prod-resources.md` U1。

以后有多台主机、或改在 GitHub Actions 上构建时，再上镜像库（GHCR）。

## 7. 经 Amazon ECR（正式机缺省）

正式机模板 `deploy/aws/us-prod-host.json` 建了 5 个 ECR 仓库（`shop-app`、`shop-buyer-web-prod`、`shop-admin-web`、`shop-buyer-web-rehearsal`、`shop-admin-web-rehearsal`）：标签不可变、推送时扫描、只留最近 15 个镜像，删栈时保留仓库。栈输出 `Registry` 即仓库地址（`<账号>.dkr.ecr.us-east-1.amazonaws.com`，不是机密）。

| 谁 | 权限 | 凭证 |
| --- | --- | --- |
| vs（推） | IAM 用户 `shop-ecr-push`：只能对这 5 个仓库推、拉 | jack 在 IAM 控制台生成访问密钥，存 Roo 出海空间凭证库；vs 上 `aws configure --profile shop-ecr-push` |
| 正式机（拉） | 实例角色 `shop-prod-ec2` 的 `ecr-pull`：只读 | 实例角色，无需密钥 |

```bash
# vs 上（要 aws CLI：brew install awscli）
REGISTRY=<Registry> scripts/build-prod-images.sh --sha <40 位 sha>   # 构建不用 REGISTRY，写上无妨
REGISTRY=<Registry> scripts/ship-images.sh --sha <40 位 sha>         # 设了 REGISTRY 自动走 ecr；ECR 已有的标签跳过
# 正式机上
REGISTRY=<Registry> scripts/deploy-prod.sh --sha <40 位 sha>         # 缺镜像时用实例角色登录 ECR 再拉；设了 REGISTRY 就不构建
REGISTRY=<Registry> scripts/deploy-prod.sh --rollback <12 位标签>
```

- 可以把 `REGISTRY=…` 写进主机的 `~/.config/yuanyuan/prod.secrets`，部署脚本读入后就不必每次带。
- `docker push` 只传 ECR 没有的层（和 pussh 一样按层增量）；推完删掉本机的带仓库前缀的标签，不占 vs 的镜像存储。
- ECR 费用：存储 0.10 美元/GB·月，同区域拉到 EC2 免流量费；按 15 个镜像估计每月不到 1 美元。
- 主机上镜像名带仓库前缀，`cleanup_images` 同时清理带前缀与不带前缀的名字，规则不变（每个仓库最近 3 个标签 + 最近两次部署）。

## 6. 放到主流程验证之后

用户 2026-12-16 提出：先验证主流程（下单、支付、发货、售后），家里的 RPC 依赖之后再处理：经 Pandora RPC 的 B2B 发信（xs）、AI 模型（Octopus）。它们都不是零售主流程的依赖；生产主机上 `PANDORA_ENABLED` 保持缺省 false。
