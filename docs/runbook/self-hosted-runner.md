# dev 自托管 runner（开发机本机 Docker）

一期 AWS 就绪前，dev 与 staging 都运行在开发机的 Docker（Colima）上，按 compose 项目隔离：

| 环境 | compose 项目 | 端口（买家站 / 管理后台） | 部署 |
| --- | --- | --- | --- |
| dev | `shop` | 8000 / 8001 | 合并到 main 后 `deploy-dev` 工作流自动部署 |
| staging | `shop-staging` | 9000 / 9001 | 每周四 18:00 UTC `deploy-staging` 工作流发布 main；也可手动触发并指定提交 |

两个工作流都在这台机器的自托管 runner 上执行 `scripts/deploy-dev-local.sh`（staging 时 `DEPLOY_ENV=staging`），自动完成构建、迁移、重启与冒烟。
两套环境同时运行约占 5.5 GiB 内存（Colima 分配 8 GiB）。可观测性与告警（`OBS=1`，lgtm + alloy 约 1.3 GiB）dev 与 staging 都可启动，按需开启（迭代 4 起优先在 staging 做实，见 docs/runbook/alerting.md）。工作流默认不带 `OBS=1`：已启动的 lgtm / alloy 不会被普通部署停止。

| 项 | 值 |
| --- | --- |
| 仓库 | github.com/voyageseekllc/shopping（私有） |
| runner 名称 / 标签 | `shopping-dev-mac` / `self-hosted, macOS, ARM64, dev-local` |
| 安装目录 | `~/actions-runner-shopping`（不在仓库内） |
| 运行方式 | launchd 用户服务 `actions.runner.voyageseekllc-shopping.shopping-dev-mac`，登录后自动启动 |
| 工作目录 | `~/actions-runner-shopping/_work/shopping/shopping`；compose 项目名为 `shop`（compose.yaml 的 `name`），与手动 `docker compose` 共用容器和数据卷 |

## 日常操作

```bash
cd ~/actions-runner-shopping
./svc.sh status          # 查看服务状态
./svc.sh stop            # 暂停自动部署（例如本机要长时间做别的事）
./svc.sh start
tail -f ~/Library/Logs/actions.runner.voyageseekllc-shopping.shopping-dev-mac/stdout.log
```

GitHub 上查看：仓库 Settings → Actions → Runners；或 `gh api repos/voyageseekllc/shopping/actions/runners`。

## 前提

- Colima 在运行（`colima status`）；runner 服务继承安装时的 PATH（`~/actions-runner-shopping/.path`），需包含 docker 所在目录。
- 本机 8000、8001 端口留给 dev 网关，9000、9001 留给 staging 网关。
- 机器休眠或关机期间的合并不会部署，开机后可在 Actions 页面对 `deploy-dev` 点 “Re-run”，或手动执行 `scripts/deploy-dev-local.sh`。

## 生产 runner（另一台主机）

生产 Docker 主机（[prod-docker.md](prod-docker.md)）单独注册一个 runner：名称 `shop-prod-1`，`--labels shop-prod`（不加 `dev-local`），注册命令同下文“升级与重装”。只有 `deploy-prod` 工作流使用 `shop-prod` 标签，且只能手动触发、经 GitHub environment `production` 人工审批；本开发机上的 runner 永远不会执行生产部署。

## 安全约束

- 只给私有仓库使用；只有 `deploy-dev`、`deploy-staging` 工作流使用 `dev-local` 标签，触发条件只有 push 到 main、定时与手动触发，不在 pull_request 上运行（避免未评审的代码在本机执行）。
- 工作流不使用任何密钥；外部服务仍只用沙箱或测试模式。

## 升级与重装

```bash
cd ~/actions-runner-shopping
./svc.sh stop && ./svc.sh uninstall
./config.sh remove --token "$(gh api -X POST repos/voyageseekllc/shopping/actions/runners/remove-token --jq .token)"
# 下载新版本 actions-runner-osx-arm64-<版本>.tar.gz 并校验 sha256 后解压覆盖，再重新注册：
./config.sh --unattended --url https://github.com/voyageseekllc/shopping \
  --token "$(gh api -X POST repos/voyageseekllc/shopping/actions/runners/registration-token --jq .token)" \
  --name shopping-dev-mac --labels dev-local --work _work --replace
./svc.sh install && ./svc.sh start
```

AWS 就绪后改为 ECS 部署，届时注销本 runner（上面的 remove 步骤）。
