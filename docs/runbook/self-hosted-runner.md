# dev 自托管 runner（开发机本机 Docker）

一期 AWS 就绪前，dev 运行在开发机的 Docker（Colima）上；2026-11-22 起（用户决定，platform-spi #920）dev 的九个模拟服务与 staging 整套在服务器 vs 上（[vs-server.md](vs-server.md)）：

| 环境 | compose 项目 | 在哪台机器 | 端口（买家站 / 管理后台） | 部署 |
| --- | --- | --- | --- | --- |
| dev | `shop` | 开发机（模拟服务在 vs 的 `shop-mocks`） | 8000 / 8001 | 合并到 main 后 `deploy-dev` 工作流自动部署 |
| staging | `shop-staging` | vs | http://vs.lykoi-qilin.ts.net:9000 / 9001 | 每天美东 05:00 `deploy-staging` 工作流发布 last-green；也可手动触发并指定提交 |

两个工作流都在开发机的自托管 runner 上执行：dev 跑 `scripts/deploy-dev-local.sh`（模拟服务经 `MOCKS_DOCKER_HOST=ssh://vs-ts` 在 vs 上构建与启动），staging 跑 `scripts/deploy-remote.sh staging deploy`（把提交推到 vs 的 `~/shop-deploy/staging`，经 ssh 在 vs 上执行部署脚本）。runner 的非交互环境须能 `ssh -o BatchMode=yes vs-ts`。
开发机只剩 dev（约 4 GiB，Colima 分配 12 GiB）。可观测性与告警（`OBS=1`，lgtm + alloy 约 1.3 GiB）dev 与 staging 都可启动，按需开启（迭代 4 起优先在 staging 做实，见 docs/runbook/alerting.md）。工作流默认不带 `OBS=1`：已启动的 lgtm / alloy 不会被普通部署停止。

| 项 | 值 |
| --- | --- |
| 仓库 | github.com/yangdy-buji/shopping（私有） |
| runner 名称 / 标签 | `shopping-dev-mac` / `self-hosted, macOS, ARM64, dev-local` |
| 安装目录 | `~/actions-runner-shopping`（不在仓库内） |
| 运行方式 | launchd 用户服务 `actions.runner.yangdy-buji-shopping.shopping-dev-mac`，登录后自动启动 |
| 工作目录 | `~/actions-runner-shopping/_work/shopping/shopping`；compose 项目名为 `shop`（compose.yaml 的 `name`），与手动 `docker compose` 共用容器和数据卷 |

## 日常操作

```bash
cd ~/actions-runner-shopping
./svc.sh status          # 查看服务状态
./svc.sh stop            # 暂停自动部署（例如本机要长时间做别的事）
./svc.sh start
tail -f ~/Library/Logs/actions.runner.yangdy-buji-shopping.shopping-dev-mac/stdout.log
```

GitHub 上查看：仓库 Settings → Actions → Runners；或 `gh api repos/yangdy-buji/shopping/actions/runners`。

## staging 部署前核对全量门禁（platform-spi #930）

deploy-staging 工作流（`scripts/deploy-remote.sh staging deploy`）在同步到 vs 之前调用 `scripts/lib/full-gate-check.sh`：要部署的提交须等于或是
`~/.cache/shop-gate/nightly/last-green` 的祖先，否则失败并提示先跑 `scripts/ci/nightly-full.sh --now`。runner 须以开发者本人运行（同一 HOME）。
详见 `docs/runbook/local-gate.md` 第 3 节。

## 与本机门禁互斥（门禁锁）

部署的镜像构建（容器内整套编译）与本机门禁（`scripts/ci/local-ci.sh`，全量 `mvn verify`）同时跑会让 Colima VM OOM（部署 exit 137）。
因此 `scripts/deploy-dev-local.sh`（dev 与 staging）从一开始就取与门禁包装脚本相同的 mkdir 锁 `/tmp/shop-spi-gate.lock`（`SHOP_GATE_LOCK` 可改），
锁目录里的 `pid` 写部署进程的 pid，部署退出（含中断）时释放；持锁进程已不存在的锁视为陈旧锁直接清掉（被 `kill -9` 也不会卡死后续部署）。

- 门禁在跑时，部署日志里每分钟打印一行 `==> 等门禁锁 …：持锁 pid … <命令行>`，门禁结束后自动继续。工作流 `timeout-minutes` 因此放宽到 240（门禁可能排队一小时以上）。
- 等锁在 `scripts/lib/gate-lock-wait.sh` 的进程名下进行，取到锁后 exec 回 `deploy-dev-local.sh`（pid 不变）。原因：门禁包装脚本取到锁后还会用
  `pgrep -f "^[^ ]*bash [^ ]*deploy-dev-local\.sh"` 等部署结束；如果部署在自己的进程名下等锁，门禁持锁等部署、部署等锁，会互相等待。
  现在排队中的部署匹配不到该模式，持锁中的部署能匹配到，两边都是“先取锁、再干活”，不会互等。
- 部署卡在等锁且确认没有门禁在跑：`cat /tmp/shop-spi-gate.lock/pid` 看持锁进程，确认它已不存在或不是门禁后 `rm -rf /tmp/shop-spi-gate.lock`。
- 没有门禁的机器（如生产主机）上锁目录不存在，部署立即取到锁；`scripts/deploy-prod.sh` 不取此锁。
- 构建期暂停 staging（platform-spi #387）：部署 dev 时，镜像构建前暂停正在运行的 `shop-staging-*` 容器，构建结束（含失败退出）立即 `docker start` 恢复，staging 只在构建的几分钟内不可用。原因：构建峰值内存大，staging 全套（约 3.6G）在跑时即使持有门禁锁也会 OOM（2026-11-19 两次 exit 137）。`PAUSE_STAGING_DURING_BUILD=0` 关闭；部署 staging 时不暂停 dev。2026-11-22 staging 迁到 vs 后开发机上没有运行中的 staging，这一步（与门禁包装脚本的停 / 启 staging）是空操作。
- 部署成功后归还磁盘空间（platform-spi #927）：虚拟机磁盘是稀疏文件，镜像构建会撑大、删镜像后宿主机不会自动收回，所以脚本末尾在 Colima 虚拟机里执行 `fstrim -a`（`reclaim_vm_disk`；vs 上的 staging 部署同样执行，生产主机不执行）。失败只告警；门禁之后要手动归还：`colima ssh -- sudo fstrim -a`。
- staging 部署在 vs 上取 vs 自己的门禁锁（vs 上没有门禁，立即取到），不取开发机的锁：远端构建不占开发机内存。

## 前提

- Colima 在运行（`colima status`）；runner 服务继承安装时的 PATH（`~/actions-runner-shopping/.path`），需包含 docker 所在目录。
- 本机 8000、8001 端口留给 dev 网关；127.0.0.1:12111–12119 是到 vs 的模拟服务端口转发（launchd `com.yuanyuan.shop-mocks-tunnel`）。vs 宕机时的回退见 [vs-server.md](vs-server.md)「回退」。
- 机器休眠或关机期间的合并不会部署，开机后可在 Actions 页面对 `deploy-dev` 点 “Re-run”，或手动执行 `scripts/deploy-dev-local.sh`。

## 生产 runner（另一台主机）

生产 Docker 主机（[prod-docker.md](prod-docker.md)）单独注册一个 runner：名称 `shop-prod-1`，`--labels shop-prod`（不加 `dev-local`），注册命令同下文“升级与重装”。只有 `deploy-prod` 工作流使用 `shop-prod` 标签，且只能手动触发、经 GitHub environment `production` 人工审批；本开发机上的 runner 永远不会执行生产部署。

## 安全约束

- 只给私有仓库使用；只有 `deploy-dev`、`deploy-staging`、`staging-synthetic` 工作流使用 `dev-local` 标签，触发条件只有 push 到 main、定时与手动触发，不在 pull_request 上运行（避免未评审的代码在本机执行）。
- 工作流不使用任何密钥；外部服务仍只用沙箱或测试模式。

## 升级与重装

```bash
cd ~/actions-runner-shopping
./svc.sh stop && ./svc.sh uninstall
./config.sh remove --token "$(gh api -X POST repos/yangdy-buji/shopping/actions/runners/remove-token --jq .token)"
# 旧仓库已无权限、拿不到 remove-token 时改用：./config.sh remove --local（远端留一条离线记录）
# 下载新版本 actions-runner-osx-arm64-<版本>.tar.gz 并校验 sha256 后解压覆盖，再重新注册：
./config.sh --unattended --url https://github.com/yangdy-buji/shopping \
  --token "$(gh api -X POST repos/yangdy-buji/shopping/actions/runners/registration-token --jq .token)" \
  --name shopping-dev-mac --labels dev-local --work _work --replace
./svc.sh install && ./svc.sh start
```

换仓库时另注意：

- 先看有没有积压的 deploy-dev（`gh run list --repo yangdy-buji/shopping --workflow deploy-dev`），提交比 dev 当前版本（`~/.config/yuanyuan/dev.releases` 末行）旧的先取消，否则 runner 一上线就会先执行它、把 dev 退回旧代码（2026-11-24 遇到一次）。
- 先备份 `.runner`、`.credentials*`、`.env`、`.path`；`.env` / `.path` 不受重新注册影响。

AWS 就绪后改为 ECS 部署，届时注销本 runner（上面的 remove 步骤）。
