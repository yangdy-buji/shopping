# 服务器 vs：dev 模拟服务与 staging（2026-11-22 起）

> 2026-11-27：tailnet 的 MagicDNS 后缀从 `tail49dd3b` 变为 `lykoi-qilin`，旧名解析不到（ssh、模拟服务转发、dev 的 `MOCKS_HOST` 全部失效）。仓库与 `~/.ssh/config` 已改为 `*.lykoi-qilin.ts.net`；再变时同样全局替换，并 `launchctl kickstart -k gui/$(id -u)/com.yuanyuan.shop-mocks-tunnel`、重新部署 dev。

用户决定（2026-11-22，设计变更 platform-spi #920）：开发机（16G Mac，Colima 12G）内存紧，把 **dev 的九个模拟服务** 和 **staging 整套** 迁到无头 Mac mini M4 `vs`（16G、10 核）。dev 的 MySQL、Redis、OpenSearch、MinIO、Mailpit、后端与前端仍在开发机；门禁仍在开发机；别的项目的容器（zc-*、doujin-* 等）不在本方案内。

## 1. 架构与地址

| 机器 | compose 项目 | 容器 | 访问 |
| --- | --- | --- | --- |
| 开发机（Tailscale 名 `nym6.lykoi-qilin.ts.net`） | `shop`（dev） | mysql、redis、opensearch、minio、mailpit、web、worker、buyer-web、admin-web、gateway | 买家站 http://localhost:8000、后台 http://localhost:8001（局域网 / Tailscale 同样可达 8000 / 8001） |
| vs（`vs.lykoi-qilin.ts.net`） | `shop-mocks`（dev 的模拟服务） | stripe-mock、easypost-mock、paypal-mock、claude-mock、posthog-mock、trend-mock、cj-mock、ayrshare-mock、zernio-mock | vs 上发布 12111–12119（全部网卡） |
| vs | `shop-staging` | staging 全套（含 staging 自己的模拟服务 22111–22119，lgtm / alloy；2026-12-05 起 Stripe、PayPal、EasyPost 接真实测试环境，这三个模拟服务不再启动，见各自 runbook） | 买家站 http://vs.lykoi-qilin.ts.net:9000、后台 :9001、商品图 :19100、Mailpit :18025 |

地址怎么走（跨机一律用 Tailscale MagicDNS 名，不写 IP：局域网地址是 DHCP 分配的；vs 上的容器经局域网访问开发机会被拒，Tailscale 可以）：

- dev 后端（开发机容器）→ 模拟服务：`http://vs.lykoi-qilin.ts.net:121xx`（`deploy/env/dev.env` 的 `MOCKS_HOST`，`scripts/lib/deploy-common.sh` 的 `derive_mocks` 推导 `STRIPE_BASE_URL` 等十个地址）。
- 模拟服务 webhook（easypost / paypal / cj）→ dev 网关：`http://nym6.lykoi-qilin.ts.net:8000/webhooks/…`（`MOCKS_CALLBACK_URL`）。
- 开发机的浏览器、演示脚本、`./mvnw` 启动的后端 → `localhost:12111–12119`：launchd 常驻 ssh 端口转发到 vs（第 3 节）。PayPal 批准页、面单、Ayrshare / Zernio 假授权页、posthog 浏览器直发的地址都还是 `localhost`，runbook 与脚本里的 `localhost:121xx` 不用改。
- staging：浏览器可达的地址（`PUBLIC_BUYER_URL`、`PUBLIC_ADMIN_URL`、`S3_PUBLIC_ENDPOINT` 与两个前端的 CSP、模拟服务的批准页 / 面单 / 授权页、`POSTHOG_BROWSER_HOST`）由 `deploy/env/staging.env` 的 `SHOP_PUBLIC_HOST=vs.lykoi-qilin.ts.net` 推导（`derive_public_host`），对应端口（MinIO、Mailpit、模拟服务）在 vs 上监听全部网卡。staging 的运维脚本在 vs 上执行，脚本里的 `localhost:9000` 等原样成立。

## 2. vs 的准备（已做，重装时照做）

- Homebrew：`colima`、`docker`、`docker-compose`、`docker-buildx`、`git`、`python3`，`~/.zshenv` 把 `/opt/homebrew/bin` 加进 PATH（非交互 ssh 也读它：部署脚本与 `git push` 的 `git-receive-pack` 依赖）。
- docker CLI 插件目录：`~/.docker/config.json` 加 `"cliPluginsExtraDirs": ["/opt/homebrew/lib/docker/cli-plugins"]`，否则 `docker compose` 报 unknown command（2026-11-22 加，原文件备份为 `config.json.bak-20261122`）。
- Colima：8 CPU / 12G / 120G 磁盘，端口转发 grpc，`brew services start colima` 开机自启。查看：`ssh vs-ts colima list`。
- 内部 Maven 仓库解析：vs 的 `/etc/hosts` 顶部加了 `100.77.23.119 repo.yangdy.com`（Tailscale 地址，与开发机一致），并从下方“synced from local dev machine”的旧条目（192.168.31.25，vs 不可达）里删掉了这个名字；原文件备份 `/etc/hosts.bak-20261122`。这一行只管 vs 的 macOS；镜像构建（容器内 mvn package 取 com.yuanyuan:bmf）另要在 Colima 虚拟机的 dnsmasq 里加一条（2026-11-24，platform-spi #928；`colima delete` 重建虚拟机后要重加）：`ssh -F ~/.colima/_lima/colima/ssh.config lima-colima`，在虚拟机里执行 `echo 'address=/repo.yangdy.com/100.77.23.119' | sudo tee /etc/dnsmasq.d/02-shop-repo.conf && sudo dnsmasq --test && sudo systemctl restart dnsmasq`，容器不用重启。原因：虚拟机的上游解析器 192.168.5.2 只对 IPv4 查询读 macOS 的 hosts，IPv6 查询转给上游 DNS；上游回 NXDOMAIN 后，dnsmasq（192.168.5.1）把整个名字缓存成不存在，IPv4 也查不到。在 macOS 的 hosts 加 IPv6 地址没有用（实测）。验证：容器里依次 `nslookup -type=a`、`-type=aaaa`、`-type=a` 都不报 NXDOMAIN。不要改用 Colima 的 `dnsHosts`：实测设了之后容器内 google.com、Docker Hub 的 CDN 都解析失败（NXDOMAIN），镜像拉不下来。
- 不要在虚拟机里对挂载的主目录 `/Users/admin` 列目录（如 `colima ssh -- python3 -` 会扫当前目录）：会触发 macOS 的隐私授权弹窗（访问「桌面」等文件夹），弹窗没人点之前虚拟机访问 `/Users/admin` 全部卡住，`colima ssh` 与部署也卡住，运行中的容器不受影响（2026-11-24 遇到）。处理：在 vs 屏幕上点「不允许」。要执行命令又不碰主目录时，用上一条的 `ssh -F …` 加 `-o ControlPath=none -o ControlMaster=no`。
- `colima stop` 会清掉 docker 的当前上下文：之后执行一次 `docker context use colima`，否则 `docker` 与 `DOCKER_HOST=ssh://vs-ts` 都连不上（报 /var/run/docker.sock 不存在）。正常重启不清。
- 禁止睡眠（`pmset`），默认走 Wi-Fi；Tailscale 登录同一 tailnet。
- 仓库外的 staging 配置在 vs 的 `~/.config/yuanyuan/`（目录 700，secrets 与 TOTP 600）：`staging.secrets`、`staging.releases`、`staging-admin-totp`、`staging-synthetic.json`（2026-11-22 从开发机复制，内容未改）。`staging.spi-secrets.env` 由部署脚本每次重写。域名方式的自签证书（`~/.config/yuanyuan/certs/`）没有复制，staging 要开域名方式时再生成。
- 开发机的 ssh：别名 `vs-ts`（HostName 为 Tailscale 名，密钥 `~/.ssh/id_ed25519_vs`，无口令，launchd 与 runner 的非交互环境可用）。别名 `vs` 指向局域网 IP，只适合临时手动操作。

## 3. 开发机的端口转发（launchd）

```bash
deploy/launchd/install-mocks-tunnel.sh            # 安装并启动：127.0.0.1:12111–12119 → vs-ts 的同号端口
deploy/launchd/install-mocks-tunnel.sh --status   # 状态与监听进程（应是 ssh）
deploy/launchd/install-mocks-tunnel.sh --remove   # 停止并卸载
tail -f ~/Library/Logs/shop-mocks-tunnel.log
```

服务名 `com.yuanyuan.shop-mocks-tunnel`（`~/Library/LaunchAgents/`，模板在 `deploy/launchd/`），登录后自动启动、断开后 15 秒内由 launchd 拉起（`KeepAlive`、`ExitOnForwardFailure`）。本机还有在跑的 `shop-*-mock-1` 容器占着这些端口时转发起不来：先 `docker stop` 它们。

## 4. 部署

- **dev**（合并到 main 后 runner 自动执行，或手动 `scripts/deploy-dev-local.sh`）：本机构建应用镜像；模拟服务经 `MOCKS_DOCKER_HOST=ssh://vs-ts` 在 vs 上构建、`up -d`（项目 `shop-mocks`，只用 `compose.yaml`，模拟服务没有绑定挂载，build context 从本机发送）。vs 不可达时部署在这一步失败并提示回退命令。
- **staging**（每天 10:00 UTC `deploy-staging` 工作流，或手动 `DEPLOY_ENV=staging scripts/deploy-dev-local.sh`）：自动转到 `scripts/deploy-remote.sh staging deploy`——把当前提交 `git push` 到 vs 的 `~/shop-deploy/staging`（普通 git 仓库，推到 `refs/deploy/head` 后 `checkout -f`），再经 ssh 在 vs 上执行 `DEPLOY_ENV=staging SHOP_REMOTE_DEPLOY=1 scripts/deploy-dev-local.sh`：用 vs 自己的门禁锁（`/tmp/shop-spi-gate.lock`，vs 上没有门禁，立即取到）、secrets、镜像与数据卷，结束时在 vs 上冒烟 `localhost:9000 / 9001`。远端构建不占开发机内存，所以不取开发机的门禁锁。透传 `OBS`、`SHOP_DOMAIN_MODE`。
  只推完整历史：本机是浅克隆时拒绝部署（工作流检出用 `fetch-depth: 0`）；vs 上的部署仓库若是浅仓库，脚本会在这次推送时补全（platform-spi #929）。
- 在 vs 上手动部署（已登录 vs）：`cd ~/shop-deploy/staging && DEPLOY_ENV=staging SHOP_REMOTE_DEPLOY=1 bash scripts/deploy-dev-local.sh`（不带 `SHOP_REMOTE_DEPLOY=1` 会再转去 ssh vs-ts）。
- staging 的运维脚本：`scripts/deploy-remote.sh staging run <命令…>`（先同步当前提交）或 `… exec <命令…>`（不同步），例如
  `scripts/deploy-remote.sh staging run scripts/ops/smoke.sh --buyer http://localhost:9000 --admin http://localhost:9001`、
  `scripts/deploy-remote.sh staging run scripts/ops/rollback-drill.sh --env staging --to <N> --confirm shop-staging`、
  `scripts/deploy-remote.sh staging exec env COMPOSE_PROJECT_NAME=shop-staging docker compose --profile app logs --tail=200 web`。
  合成流量工作流（`staging-synthetic.yml`）同样经它在 vs 上跑。
- 版本记录：staging 看 vs 的 `~/.config/yuanyuan/staging.releases`（`ssh vs-ts tail -n 2 .config/yuanyuan/staging.releases`）；开发机上的同名文件停在迁移前（4f83eecd）。

## 5. 日常检查

```bash
ssh vs-ts 'docker ps --format "{{.Names}}\t{{.Status}}"'            # shop-mocks-* 与 shop-staging-*
DOCKER_HOST=ssh://vs-ts docker compose -f compose.yaml -p shop-mocks --profile mocks ps
curl -s -o /dev/null -w '%{http_code}\n' http://localhost:12113/       # 经端口转发到 vs 的 paypal-mock（404 = 通）
curl -fs http://vs.lykoi-qilin.ts.net:9000/healthz                     # staging
ssh vs-ts 'colima ssh -- free -m'                                     # vs 的 VM 内存
```

vs 重启后：Colima 随 `brew services` 自启，容器 `restart: unless-stopped` 自动恢复；开发机的端口转发会自动重连。

## 6. 回退

**vs 宕机，dev 的模拟服务切回开发机**（一行切换，不需要 PR）：

```bash
deploy/launchd/install-mocks-tunnel.sh --remove                       # 先停端口转发，释放 127.0.0.1:121xx
echo 'MOCKS_HOST=local' >> ~/.config/yuanyuan/dev.local.env           # 长期切回（runner 自动部署也生效）；临时一次：MOCKS_HOST=local scripts/deploy-dev-local.sh
scripts/deploy-dev-local.sh                                           # 本机按旧方式构建、启动 shop-*-mock-1，后端经容器名访问
```

切回后 paypal-mock 用本机旧卷 `shop_paypal-mock-data`（停在 2026-11-22 迁移时的状态），其余模拟服务状态本来就在内存里。vs 恢复后删掉 `dev.local.env` 里那一行、`docker stop` 本机的 `shop-*-mock-1`、重新安装端口转发，再部署一次。

**staging 切回开发机**：开发机的 `shop-staging-*` 容器与镜像 2026-11-24 已删（用户要求清理磁盘，删前核对 vs 上 staging 与模拟服务都健康），数据卷 `shop-staging_*` 仍保留（迁移时的数据）。切回须改 `deploy/env/staging.env`（去掉 `DEPLOY_SSH_HOST`、`SHOP_PUBLIC_HOST`）并走 PR，再在开发机执行 `DEPLOY_ENV=staging scripts/deploy-dev-local.sh`：按保留的卷重建容器，地址回到 localhost:9000 / 9001（不含迁移之后在 vs 上产生的数据）。本机的 `shop-*-mock-1` 容器与镜像也一并删除，`MOCKS_HOST=local` 部署时会重新构建。

开发机上留作回退的 `shop-staging_*` 卷与 `shop_paypal-mock-data`：staging 在 vs 上稳定运行 3 天（2026-11-26，用户 2026-11-23 定）后，由总控确认后删除（`docker volume rm`），删除前确认 vs 上 staging 的数据完好。

## 7. 迁移记录（2026-11-22）

- dev `shop_paypal-mock-data` → vs `shop-mocks_paypal-mock-data`：停本机 paypal-mock 后 tar 经 ssh 流过去，`state.json` sha256 一致；其余模拟服务状态在内存里，迁移后重置（easypost 轨迹、cj 订单、ayrshare / zernio 帖子等，属预期）。
- staging（本机已停 16 小时）`mysql-data`、`minio-data`、`opensearch-data`、`lgtm-data`、`paypal-mock-data` → vs：目标卷先由 compose 在 vs 上创建（带 compose 标签），再 tar 经 ssh 流过去；逐文件 sha256 与属主 / 权限比对一致（mysql 卷只有 `mysql.sock` 符号链接属主不同，无影响）。迁移后 vs 上 MySQL 258 张表、Flyway 202612228951、97 个订单。
- 开发机 staging 当前版本镜像 `shop-app / shop-buyer-web / shop-admin-web:4f83eecd` 经 `docker save | docker load` 搬到 vs，保留 N−1 回滚能力。

## 6. staging 的公网域名（2026-11-27）

用户决定：staging 经 Cloudflare Tunnel 对外，主机名用一级子域（Universal SSL 覆盖，domains.md #175）。vs 与开发机的出口是运营商共享地址（入站不通），所以不配 A 记录，一律经隧道。

| 主机名 | 隧道回源 | 用途 |
| --- | --- | --- |
| `www-staging.vsmall.cc`、`staging.vsmall.cc`（301 到 www） | `http://gateway:80` | 买家站 |
| `admin-staging.vsmall.cc` | `http://gateway:80` | 管理后台；Passport 回调 `/api/admin/v1/auth/passport/callback`、事件 `/api/admin/v1/auth/passport/events` |
| `open-staging.vsmall.cc`、`hooks-staging.vsmall.cc`、`static-staging.vsmall.cc`、`media-staging.vsmall.cc`、`go-staging.vsmall.cc` | `http://gateway:80` | 开放平台、回调、商品图、直传、短链 |
| `b2b-api-staging.vsmall.cc` | `http://web:8080`（只放 `/api/b2b/`） | B2B 官网接口（2026-11-26 起） |

- 隧道是 `shop-staging-b2b`（容器 `shop-staging-b2b-tunnel`，配置 vs 的 `~/.cloudflared/shop-staging-b2b/config.yml`，改后 `docker restart shop-staging-b2b-tunnel`）；DNS 为各主机名指向 `<隧道 id>.cfargotunnel.com` 的代理 CNAME。
- `ops-staging` 不经隧道（网关只允许内网来源），Grafana 仍用 `http://localhost:13001`（vs 上）。模拟服务的批准页 / 面单、Mailpit（`:18025`）、MinIO 控制台只在 tailnet 内经 `vs.lykoi-qilin.ts.net` 可达。
- 旧端口 `:9000` / `:9001` 照常可用（冒烟与演示脚本），但员工登录切到 Passport 后后台须经 `admin-staging` 域名登录（回调地址固定）。

