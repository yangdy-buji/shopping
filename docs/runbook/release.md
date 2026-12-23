# 上线 runbook（发布、回滚、回滚演练）

依据：工程与交付规范 §3（主干与功能开关）、§5（CI/CD、迁移只前向、回滚）、§10（运行角色）；非功能与安全基线 §3（错误预算）、§7（合成监控）；迭代 4 用户决定 #1（与环境无关，在 staging 做实，生产目标定下后只补部署层）。

本页的步骤与部署方式无关；“Compose”列是当前 dev / staging（本机 Docker）与生产 Docker 主机（[prod-docker.md](prod-docker.md)）的做法，“ECS”列是 AWS 就绪后的同名操作。

## 1. 版本与镜像

- 一个版本 = 一个提交；三份镜像同一标签：`shop-app`（migrate / web / worker 同一镜像，按 `SPRING_PROFILES_ACTIVE` 区分角色）、`shop-buyer-web`、`shop-admin-web`。标签 = git 短 sha（`scripts/deploy-dev-local.sh`；推镜像仓库时用完整 sha，`deploy-dev-remote.yml`）。
- **N−1 必须可用**：
  - Compose：部署脚本在 `~/.config/yuanyuan/{env}.releases` 记录每次成功部署的标签；清理旧镜像时保留每个环境最近两次部署（N 与 N−1）、正在使用的镜像和最近构建的 3 个标签（设计变更 iteration-4 #66：原逻辑只保留最近 3 个，dev 一天多次部署会把每周发布的 staging 的 N−1 清掉）。
  - ECS：保留最近 10 个任务定义修订与对应 ECR 镜像（ECR 生命周期策略按标签数清理，不按天数）。
- 镜像不含任何密钥；密钥只在 Secrets Manager / 仓库外的 secrets 文件。

## 2. 迁移只前向（N−1 兼容）

规则（工程与交付规范 §5）：

| 允许（一次发布内） | 禁止（同一次发布） |
| --- | --- |
| 新表；给已有表加**可空或有默认值**的列；加索引；加枚举值（旧代码遇到新值要能容忍或不会读到） | 删除 / 重命名正在使用的列或表；改列类型或缩短长度；给已有列加 NOT NULL 且无默认值；修改已执行过的迁移文件 |

拆分方法：先加新列（可空）并双写 → 下一次发布切读新列 → 再下一次发布删旧列。

**N−1 对 N 版 schema 的启动行为（已核实，2026-11-02 本地演练）：**

- web / worker 角色 `spring.flyway.enabled=false`，启动时不连 Flyway，不做校验：N−1 的 web / worker 直接在 N 的 schema 上运行。新增的表与可空列对 N−1 透明（MyBatis-Plus 行对象按字段映射，多出的列忽略）。
- migrate 角色（Flyway 12.4）：库里有 N−1 不认识的更高版本迁移时，`validate` 视为 *future* 迁移并忽略（Flyway 默认 `ignoreMigrationPatterns = *:future`），没有可执行的迁移，正常退出 0。因此回滚后即使误跑了 N−1 的 migrate 也是无害的；本仓库**不需要**额外配置 `ignore-migration-patterns`。不要把它改成更严格的值（如 `''`），否则回滚后的 migrate 会失败。
- 被禁止的变更（删列、改类型、NOT NULL 无默认）会让 N−1 运行期失败而不是启动失败：CI 在合并请求上运行 `scripts/ops/check-migrations.py`（相对基线分支新增的迁移里出现删表 / 删列 / 重命名 / MODIFY / CHANGE / 加 NOT NULL 无默认列、或修改已合并的迁移文件即失败）。确属安全的例外（如把 VARCHAR 放宽为 MEDIUMTEXT、改同一合并请求中新建的表）在语句上一行加 `-- migration-compat: allow <原因>`，并在评审中说明。

## 3. 发布前检查

- [ ] CI 全绿（单测、Modulith 校验、集成测试、依赖与镜像扫描、gitleaks）
- [ ] 本次包含迁移时：逐个确认符合第 2 节；大表加索引评估锁表时间（MySQL 8 在线 DDL，`ALGORITHM=INPLACE, LOCK=NONE`）
- [ ] 发布基线：`python3 scripts/baseline/needs_baseline.py <上次通过基线的提交>..<待发布提交>` 输出 `required` 时，待发布提交（或其祖先）在 dev 上跑过 T0 且全部通过，记录已入库 `docs/uat/baseline/runs/`（规则与通过标准见 [发布基线](../uat/baseline/README.md) 第 5 节）
- [ ] 当月错误预算消耗 > 50% 时，已在 staging 完成主链路回归（非功能与安全基线 §3）
- [ ] 新功能默认关闭开关（`feature_flag`），上线后按计划打开
- [ ] 环境配置无遗漏：生产 `EASYPOST_ACCEPT_TEST_EVENTS=false`、`SECURE_COOKIES=true`、`SWAGGER_UI_ENABLED` 未开启、Stripe / EasyPost / SES 为 live 密钥（外部条件）
- [ ] 域名与证书：生产 `SHOP_DOMAIN_MODE=1`、`GATEWAY_LEGACY_PORTS=0`（预检强制），源站证书 30 天内不过期（预检告警）；改动网关模板的发布先在本机跑 `scripts/ops/gateway-domain-check.sh`（[domains.md](domains.md) 第 7 节）
- [ ] 值班知晓发布时间；告警正常（Grafana `shop` 文件夹无未处理 firing）

## 4. 发布步骤

生产（AWS 就绪前为一台 Docker 主机，compose 项目 `shop-prod`）：第 1–4 步由 `scripts/deploy-prod.sh --sha <sha>` 一次完成，只经 `deploy-prod` 工作流手动触发（输入完整 sha 与确认词 `shop-prod`，GitHub environment `production` 人工审批），部署前自动做预检（缺 live 密钥拒绝）与相对上次生产部署的迁移前向兼容检查，部署后本机网关只读冒烟（直连本机 443、按 `www` / `admin` / `open` 主机名走虚拟主机），失败时输出回滚命令；细节见 [prod-docker.md](prod-docker.md)、域名见 [domains.md](domains.md)。

| 步骤 | Compose（dev / staging） | ECS |
| --- | --- | --- |
| 1. 构建镜像（标签 = sha） | `scripts/deploy-dev-local.sh` 内完成（dev 合并自动，staging 每天 10:00 UTC 或手动 `deploy-staging` 工作流） | CI 构建并推 ECR |
| 2. 迁移（一次性任务，先于应用） | `docker compose -p {project} --profile app run --rm migrate` | `aws ecs run-task`（migrate 任务定义，SPRING_PROFILES_ACTIVE=migrate），等待退出码 0 |
| 3. 滚动更新应用 | `up -d --no-build web worker buyer-web admin-web`，网关强制重建（网关配置是模板，前端上游端口 `ADMIN_WEB_PORT` / `BUYER_WEB_PORT` 由部署脚本按将运行的镜像推导） | 更新 web / worker / buyer-web 服务到新任务定义（最小健康 100%、最大 200%，ALB 健康检查通过后切流） |
| 4. 冒烟 | `scripts/ops/smoke.sh --buyer {买家站} --admin {管理后台}`（域名方式再加 `--open {开放平台}`：在 open 上检查 Agent 发现入口，并确认买家站不暴露回调与发现入口） | 同左（生产地址 `https://www / admin / open.{base}`） |
| 5. 观察 30 分钟 | Grafana `shop / 交易健康`：5xx、p95、支付成功率、事件积压 | 同左 |

迁移失败：应用未更新，旧版本继续服务；修复迁移后重新发布（Flyway 失败的迁移需 `repair` 前先确认库状态，MySQL DDL 不可回滚，部分执行的需手工补齐）。

冒烟失败或观察期出现 P1 / P2：**回滚**（第 5 节）。

## 5. 回滚

前提：迁移前向兼容（第 2 节），回滚应用**不回滚数据库**。

| 步骤 | Compose | ECS |
| --- | --- | --- |
| 0. 最快止血 | 关闭对应功能开关（管理后台“系统设置 / 参数与功能开关” → 功能开关页签，system:config；30 秒内全部实例生效） | 同左 |
| 1. 确定 N−1 | `tail -n 2 ~/.config/yuanyuan/{env}.releases`（无记录时 `docker image ls shop-app`）。生产回滚成功后把回滚前的版本记进 `prod.rollbacks`（`prod.releases` 不写回滚，迁移兼容检查以它的最后一行为基线）；rollback-prod 工作流留空标签与部署失败时的提示都跳过这些版本，回滚后又发了新版也不会默认回到坏版本，重新部署过的版本自动移出 | 服务的上一个任务定义修订 |
| 2. 切回 N−1（不执行迁移） | 生产：`scripts/deploy-prod.sh --rollback {N−1}`。dev / staging：先 `set -a; . deploy/env/{env}.env; . ~/.config/yuanyuan/{env}.secrets; set +a`（开启了域名方式时再 `. scripts/lib/deploy-common.sh; derive_domains`，网关重建才带上主机名与证书目录），`export SHOP_SPI_SECRETS_FILE=~/.config/yuanyuan/{env}.spi-secrets.env`（上次部署生成；业务包凭证 `SHOP_SECRET_*` 经它注入，漏掉则重建后的 web / worker 没有这些变量，见 `docs/runbook/spi-plugins.md`），再 `export SHOP_IMAGE=shop-app:{N−1} BUYER_WEB_IMAGE=shop-buyer-web:{N−1} ADMIN_WEB_IMAGE=shop-admin-web:{N−1}`，`export ADMIN_WEB_PORT=$(docker image inspect -f '{{range $p, $_ := .Config.ExposedPorts}}{{$p}} {{end}}' $ADMIN_WEB_IMAGE \| tr ' ' '\n' \| sed -n 's\|/tcp$\|\|p' \| sort -n \| tail -n 1)`（admin-web 迭代 4 切片 2 之前监听 80，之后 8080），然后 `docker compose -p {project} --profile app up -d --no-build --no-deps web worker buyer-web admin-web` 与 `… up -d --no-build --no-deps --force-recreate gateway` | `aws ecs update-service --task-definition {上一修订}`（web、worker、buyer-web） |
| 3. 冒烟 | `scripts/ops/smoke.sh …` | 同左 |
| 4. 记录 | 值班频道说明回滚原因；3 个工作日内复盘（[oncall.md](oncall.md#4-事故记录与复盘)） | 同左 |

数据问题：按 PITR 恢复到临时实例后人工修数，不直接覆盖生产库。

## 6. 回滚演练

脚本：`scripts/ops/rollback-drill.sh`（部署 N → 冒烟 → 回滚 N−1 → 核实 N−1 在 N 的 schema 上启动、N−1 的 migrate 校验通过 → 冒烟 → 默认前滚回 N 并冒烟）。安全闸：compose 项目为 `shop`（dev）时拒绝；`shop-staging` 必须加 `--confirm shop-staging`；所有 compose 命令显式 `-p`。

staging 演练（由协调人执行，需本次发布与上次发布之间至少有一个迁移才能覆盖 Flyway 校验）：

```bash
git switch main && git pull
DEPLOY_ENV=staging scripts/deploy-dev-local.sh            # 部署 N（记录到 staging.releases）
scripts/ops/rollback-drill.sh --env staging --to "$(git rev-parse --short HEAD)" --skip-deploy --confirm shop-staging
```

`--from` 缺省取 `staging.releases` 中 N 之前的最后一条；首次启用记录时还没有 N−1，用 `--from {上次 staging 的 sha}` 指定（`docker image ls shop-app` 查看）。

### staging 演练记录（2026-11-02，协调人，`--confirm shop-staging`）

| 次 | N → N−1 | 结果 |
| --- | --- | --- |
| 1 | ab4ff20 → 0a15ce5 | 冒烟 N 13/13；回滚 59 秒，N−1 web / worker 在 N 版 schema（202612216001）上就绪、N−1 migrate 校验通过；冒烟 N−1 管理后台 502（N−1 admin-web 监听 80，共用网关配置已转发 8080），脚本当时未自动前滚，由重新部署恢复。已修复：网关上游端口按镜像推导、失败自动前滚（收尾 D） |
| 2 | 1a62e9d → ce7614d | **成功**：冒烟 N 14/14；回滚 33 秒；N−1 在 N 版 schema（202612217503，跨拒付收尾、法律页面、安全与售后、客服主管角色等迁移）上就绪、migrate 校验通过；冒烟 N−1 14/14；前滚回 N 后冒烟 14/14；总耗时 79 秒 |

### 本地演练记录（2026-11-02，临时 compose 项目 i4drill）

- 版本：N = 本分支镜像加一个模拟的前向兼容迁移 `V202612213099`（新表 + 给 `sys_config` 加可空列，只用于演练、不提交）；N−1 = `shop-app:0a15ce5`（main，最新迁移 `V202612086001`）；前端两版都用 `0a15ce5`。
- 命令：`scripts/ops/rollback-drill.sh --env-file target/drill/drill.env --secrets target/drill/drill.secrets --to i4drill-n --from 0a15ce5 --front-tag 0a15ce5`，退出 0，总耗时 134 秒。

| 时刻 | 步骤 | 结果 |
| --- | --- | --- |
| +1s | 部署 N：迁移 → 重启应用 | 迁移到 `202612213099`，web 就绪、worker 启动完成 |
| +56s | 冒烟 N | 13 / 13 通过（空库，商品详情跳过） |
| +57s | 回滚到 N−1（只换镜像，不迁移） | 37 秒到 web 就绪 |
| +95s | 核实 | web / worker 均为 `shop-app:0a15ce5`，schema 仍为 `202612213099` |
| +95s | N−1 的 migrate 对 N 版 schema | Flyway：`Schema shop has a version (202612213099) that is newer than the latest available migration (202612086001) !`、`Successfully validated 51 migrations`、`Schema shop is up to date. No migration necessary.`，退出 0 |
| +105s | 冒烟 N−1 | 13 / 13 |
| +106s → +133s | 前滚回 N、冒烟 | 13 / 13 |

结论：回滚演练成功；N−1 镜像的 web / worker / migrate 三个角色在 N 版 schema 上都能启动。staging 演练由协调人按上面的命令执行（须是一对包含迁移的版本）。

### 前端端口随版本变化（admin-web 80 ↔ 8080）

staging 回滚演练发现：回滚到 `0a15ce5` 后管理后台 502。原因是 N−1 的 admin-web 镜像监听 80，而 dev / staging 共用的单文件网关配置已改为转发 `admin-web:8080`（切片 2），共用文件无法随版本切换。处理（迭代 4 #157）：

- 网关配置改为模板（`deploy/docker/nginx/templates/`），容器启动时由 `deploy/docker/nginx/render-gateway.sh` 拼装（上线前收尾 E 起：公共部分 + 旧端口方式 + 可选的域名虚拟主机与 TLS，见 [domains.md](domains.md) 第 4 节）；只替换列出的变量（`ADMIN_WEB_PORT` / `BUYER_WEB_PORT`、主机名等），nginx 自身的 `$变量` 不受影响；每个 compose 项目独立取值，前端端口缺省 8080 / 3000。
- 部署脚本（`deploy-dev-local.sh`、`deploy-prod.sh` 含 `--rollback`）与 `rollback-drill.sh` 每次切换版本都按将运行的 admin-web / buyer-web 镜像的 `ExposedPorts` 推导端口（取最大值：新 admin-web 镜像同时带基础镜像继承的 80 与声明的 8080）并重建网关（`deploy-dev-local.sh` 只在网关配置、端口或开关有变化时重建，cn-#100）；前滚时同样重新推导。
- `rollback-drill.sh` 回滚之后任一步失败时先自动前滚恢复到 N 并冒烟，再以原退出码退出，同时打印手动前滚命令；`--no-roll-forward` 时只打印命令。

### 本地演练记录（2026-11-02，临时 compose 项目 i4drill-gw：0a15ce5 ↔ main）

- 版本：N = `ab4ff20`（main：admin-web 监听 8080，最新迁移 `202612216001`）；N−1 = `0a15ce5`（admin-web 监听 80）；前端各用本版本镜像（不加 `--front-tag`）。网关用本分支的模板配置。
- 命令：`scripts/ops/rollback-drill.sh --env-file target/i4prod/drill/drill.env --secrets target/i4prod/drill/drill.secrets --to ab4ff20 --from 0a15ce5`（首次运行部署 N 后冒烟因未启动 OpenSearch 搜索 503 失败；补起 OpenSearch 后加 `--skip-deploy` 重跑），退出 0，总耗时 218 秒。

| 时刻 | 步骤 | 结果 |
| --- | --- | --- |
| +0s（首次运行） | 部署 N：迁移 → 重启应用 | 空库迁移到 `202612216001`；网关上游 admin-web 8080 |
| +1s | 冒烟 N | 13 / 13（管理后台首页 200） |
| +1s | 回滚到 N−1（只换镜像） | 网关上游端口推导为 admin-web **80**、buyer-web 3000，网关重建；31 秒到 web 就绪 |
| +32s | 核实 / N−1 的 migrate | web / worker 为 `shop-app:0a15ce5`，schema 仍为 `202612216001`；Flyway 校验通过、无迁移 |
| +129s | 冒烟 N−1 | 13 / 13（**管理后台首页 200**、X-Frame-Options、管理接口 401） |
| +130s | 前滚回 N | 网关上游端口推导为 admin-web **8080**，网关重建 |
| +217s | 冒烟 N | 13 / 13（管理后台首页 200） |

临时项目与数据卷已删除。失败恢复分支（回滚后失败 → 自动前滚）未在本地触发，staging 演练时如遇失败会走该分支。

## 7. 上线当天（soft launch，2027-01-04）

1. 生产数据初始化（[data-init.md](data-init.md)）在上线前一周完成并核对。
2. 按第 3、4 节发布；冒烟 + 运营用真实卡下一笔小额测试单并退款（非功能与安全基线 §7）。
3. 邀请用户 / 限流放量；开启加强值守（[oncall.md](oncall.md#5-日常巡检上线首月加强值守)）。
4. 观察期内每天看支付成功率、错误率、对账差异、客服工单量；满足上线定义后全面开放。
