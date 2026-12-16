# 生产镜像：构建机构建、SSH 直传、生产主机只运行（build → ship → run）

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

- `ship-images.sh` 一条管道 `docker save … | zstd | ssh 主机 'zstd -d | docker load'`，不落地中间文件；主机上已有同一镜像（镜像 id 相同）的跳过，传完核对三个镜像的 id 与构建机一致。
- `deploy-prod.sh` 见到 `NO_BUILD=1` 就不构建：本机没有对应标签的镜像时报“本机没有镜像”并退出 1（先 ship）。之后照常迁移、重启、冒烟。

## 4. 回滚与保留

主机每次部署成功后清理旧镜像：每个镜像仓库保留最近 3 个标签，另外总保留最近两次部署记录（`prod.releases`）的标签（`scripts/lib/deploy-common.sh` 的 `cleanup_images`）。回滚到上一版不需要重新传：

```bash
NO_BUILD=1 scripts/deploy-prod.sh --rollback <上一版 12 位标签>     # tail -n 2 ~/.config/yuanyuan/prod.releases
```

更早的版本已被清理时，在 vs 上重新 build + ship 那个 sha 再回滚。

## 5. 体积与以后的增量传输

- 现在每次传三个镜像的全部层（`docker save` 不知道主机已有哪些层），压缩后估计几百 MB，以家里上行带宽为准。
- 以后改为只传主机缺的层：候选是开源的 unregistry（`docker pussh`，经 SSH 在主机上起临时 registry，只推主机缺的层）。等在验证机上实测 arm64 兼容性与实际传输字节数后再定，脚本接口（`--sha` + SSH 目标）不变。
- 后端镜像的层顺序已利于缓存：系统包更新与 OTel agent 那层在应用层之前，基础镜像不变时不会重建；没暂存 Pandora SAR 时 `/opt/pandora` 是空目录。按层增量上线后，日常发布基本只传应用层。
- 以后有多台主机、或改在 GitHub Actions 上构建时，再上镜像库（GHCR）。

## 6. 放到主流程验证之后

用户 2026-12-16 提出：先验证主流程（下单、支付、发货、售后），家里的 RPC 依赖之后再处理：经 Pandora RPC 的 B2B 发信（xs）、AI 模型（Octopus）。它们都不是零售主流程的依赖；生产主机上 `PANDORA_ENABLED` 保持缺省 false。
