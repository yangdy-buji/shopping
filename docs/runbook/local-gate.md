# 本机门禁（local-ci）与分层门禁

PR 门禁 2026-12-14 起以 GitHub Actions 为主、本机为备用（见第 4 节）；本机门禁在开发机上跑 `scripts/ci/local-ci.sh`（14 道，与 `.github/workflows/ci.yml` 同口径），合并前用
`scripts/ci/merge-check.sh` 核对 `target/local-ci/summary.md`。2026-11-30 起分层（用户批准，设计变更 platform-spi #930）：
**PR 只跑与改动相关的测试，全量每晚在 main 上跑一次，staging 部署前核对全量已通过。**

## 1. PR 门禁的模式

`local-ci.sh <worktree> [基线] [--stage light|heavy]`。判定脚本一律取**基线上的版本**（改判定脚本的 PR 属门禁自身文件，只能走全量）；
summary.md 首行写模式，`mode.log` 写判定理由。

| 模式 | 判定（除文档外的改动） | 跳过的道 | backend-verify |
| --- | --- | --- | --- |
| 纯文档 | 全是文档白名单（`docs_only.py`） | 9 道（只跑 commitlint、table-owners、migrations、gitleaks、semgrep） | 不跑 |
| 仅前端 | 只改 `frontend/`（`change_scope.py`） | backend-verify、diff-coverage-backend | 不跑 |
| 相关 | 每个改动都在**可相关单元**内（见下） | frontend、diff-coverage-frontend | 只跑相关测试 |
| 相关含前端（#931） | 后端改动都在可相关单元内，另改了前端和 / 或 OpenAPI 快照（典型：改接口 = `web/*` + 快照 + 前端客户端） | 无 | 只跑相关测试 |
| 仅后端 | 只改后端，但有改动落在全局影响路径 | frontend、diff-coverage-frontend | 整套 |
| 全量 | 前端与有全局影响的后端都改、改后台菜单 / 政策页迁移 / 门禁自身、只改快照没有后端改动、空 diff 等 | 无 | 整套 |

images 按需（各模式）：只有改了 Dockerfile、任何 `pom.xml`、`package.json` / `package-lock.json`、`plugins/`、`scenes/`、`deploy/`、
`third_party/`、`app/docker/`、`mvnw` / `.mvn/`、`.dockerignore`、`scripts/collect-plugins.sh`、`scripts/stage-pandora-sar.sh`、`scripts/patch-pandora-sar.sh`、`scripts/ci/`、
前端的 `nginx.conf`、`security-headers.conf.template`、`next.config.*` 才构建镜像，否则记「跳过（未改镜像相关）」（`change_scope.py --images`）。

`SHOP_GATE_FORCE_FULL=1`：不判定，强制全量 14 道（含 images）。

### 1.1 可相关单元与全局影响路径

可相关单元（`change_scope.related_unit`）：

- 非全局的业务模块 `modules/<m>/`（`pom.xml` 除外）；
- 接口模块 `web/<w>/`；
- 不随集成测试缺省加载的接入包（目前只有 `plugins/_template`）；
- app 里具体的测试类（`app/src/test/java/**/{Test*,*Test,*Tests,*TestCase}.java`，不含 `fixture/`）；
- 提示文案资源 `common-core/src/main/resources/i18n/messages.properties`、`messages_zh_CN.properties`（单元 `i18n`，#931；common-core 其他文件仍是全局）。

全局影响路径（命中任一就不按「相关」，backend-verify 整套）：任何 `pom.xml`；`common-core/`、`common/`；`spi/`（含 test-plugins）；`events/`；
`pricing-core/`；`modules/platform-config/`；`channel/`；`scenes/` 与缺省加载的接入包（`app/pom.xml` 的 unpack-payment-plugins，每个 Spring 上下文都加载）；
`app/src/main/**`、`app/src/test/resources/**`、app 测试里的共享夹具（`SharedMySql`、`*TestDoubles`、`*Support`、`*Stub` 等非测试类）；
`db/migration/**`；以及 `scripts/ops`、`deploy/`、`compose.yaml` 等未登记为可相关的路径。理由逐条写在 `change_scope.py` 的注释里。

### 1.2 「相关」模式跑哪些测试

选择器 `scripts/ci/select_app_tests.py`（结果 `target/local-ci/selected-tests.txt`，surefire 过滤串 `test-filter.txt`）：

1. **单测**：改动模块及（按各 pom 的依赖，含 test scope）传递依赖它们的模块的全部测试类（shop-app 除外）。
2. **app 集成测试**：
   - 固定核心集：`ModularityTest`、`ArchitectureRulesTest`、`MenuPermissionAlignmentTest`、`AppIntegrationTest`（含 OpenAPI 一致性）、
     `TradeChainIntegrationTest`（不用替身的下单支付全链路）、`PaymentFlowIntegrationTest`；
   - 不起 Spring 上下文也不起容器的轻测试全选（扫 classpath 的各种守护）；
   - 源码引用改动模块包（`com.yuanyuan.<包>`，含 api 包）、其事件包 `com.yuanyuan.events.<包>`，或其 HTTP 路径（web/** 中引用该模块包的
     controller 的映射路径）的测试类；经共享夹具（`TradeTestDoubles`、`*TestAccess` 等）间接引用的也算；
   - 本次改动的 app 测试类及引用它的测试类；
   - 改了提示文案（`i18n`，#931）：各模块与 app 里读文案资源的测试（`ShopMessages`、`MessageSource`、`messages*.properties` 等），
     以及源码含改动 key（`"KEY"`）或改动前旧文案（去掉占位符后最长一段，至少 8 个字符）的测试；不跑 common-core 的下游单测；
   - 选中的“重”测试超过 60% 时 app 测试全跑。
3. 整个反应堆照常编译、打包（`./mvnw -B verify -Dtest=<过滤串> -Dsurefire.failIfNoSpecifiedTests=false`），接入包 TCK 照跑。

diff-coverage-backend 照跑，基于本次运行的覆盖率：verify 前删掉各模块 `target/jacoco.exec`（jacoco 缺省追加写，旧数据会混进来）。
改动行若只被未选中的测试覆盖会偶发不达标——此时用 `SHOP_GATE_FORCE_FULL=1` 重跑全量即可。

实测（2026-12-01，只改 payment 一个类、冷 worktree）：选中单测 14 个模块 245 个类、app 56 / 153 个类（重测试 28 / 125），backend-verify 672 秒
（反应堆 11:11，shop-app 9:35，app 用例 459 个）；对照同期全量（ai-centralization worktree）backend-verify 1863 秒（31:02，shop-app 28:11，用例 1614 个）。
jacoco-aggregate 照常生成，payment 改动类行覆盖 76 / 89，diff-coverage 可用。images 跳过另省约 5 分钟。

收益的局限：按最近 120 个合并的 PR 回放（#930 时）纯文档 34、相关 8、仅后端 32、全量 43、仅前端 3。用户 2026-12-01 批准放宽（#931）：
OpenAPI 快照与提示文案不再强制整套，迁移仍是全局。放宽后同样回放（2026-12-01，最近 120 个）：纯文档 33、仅前端 5、相关 8、相关含前端 5、
仅后端 31、全量 38。仍走整套的主要原因：迁移（37 个 PR）、scripts / deploy / compose 等未登记路径、pom、app 主代码与共享夹具、后台菜单。

### 1.3 merge-check

`merge-check.sh <worktree> [基线，缺省 github/main]`：执行的道全「通过」、跳过的恰好是该模式那组、失败 0；简化模式用基线上的判定脚本重新判定
实际 diff（汇总为「仅后端」或「相关含前端」而实际为「相关」时放行，反之拒绝）。「相关」与「相关含前端」另要求汇总是在当前 HEAD 上跑的
（之后只追加了文档提交仍可）。
images 记「跳过（未改镜像相关）」时，重新判定须仍为不需要镜像。

## 2. 每晚全量

`scripts/ci/nightly-full.sh`：在专用 worktree `<主仓库>/.worktrees/nightly`（没有就 `git worktree add --detach`）检出最新 `github/main`，
`git clean -fdx` 后以 `SHOP_GATE_FORCE_FULL=1` 跑全量 local-ci。轻量段在轻量锁 `/tmp/shop-spi-gate-light.lock` 下跑；重段按 `run-gate.sh`
的票据队列 `/tmp/shop-spi-gate.queue` 排队取门禁锁 `/tmp/shop-spi-gate.lock`（等锁不抢；部署在等锁时让部署先走），持锁期间暂停本机 dev（compose 项目 `shop`）与 staging 容器，
跑完、失败或被终止都会恢复（platform-spi #940；`SHOP_NIGHTLY_PAUSE_DEV=0` 不停 dev）。停 dev 是为了腾内存：开发机 Colima 现为 8 GB、dev 常驻约 4 GB，
两者同开时测试用的 MySQL 会被 OOM 杀掉，之后的集成测试全部报 `Communications link failure`（2026-12-12 至 12-22 多晚失败的原因）。
取 main 先走 remote `github`（开发机上是 SSH，2026-12-23 实测会持续断开），失败改走 HTTPS；都失败则每 3 分钟重试、最多 10 次；仍失败则当晚不跑，日志写明「本次没有跑全量」。

```bash
scripts/ci/nightly-full.sh                      # 定时任务用：该提交已有结果就跳过
scripts/ci/nightly-full.sh --now                # 立即跑最新 main（不管是否跑过）
scripts/ci/nightly-full.sh --now --ref <提交>   # 跑指定提交；只有 main 上的提交会推进 last-green
```

结果在 `~/.cache/shop-gate/nightly/`：

- `<美东日期>-<短 sha>.md`：汇总、各道耗时；失败时另有失败的道、失败用例（surefire `<<< FAILURE!` / 前端 FAIL 行）与上次通过以来的提交列表；
- `last-green`：最后一次全量通过的 main 提交（只前进不后退）；`green.log`：每次通过的提交；
- `issued-<sha>`：已为该提交开过的 issue。

失败时开 GitHub issue（`--repo yangdy-buji/shopping --label nightly-gate`，标签不存在先建；同一提交不重复开，先查本地记录再按标题搜）。
docker 不可达也记失败并开 issue。定位：issue 正文的提交列表 + 失败用例，必要时在本地 `--ref` 二分。

**images 一道的 Maven 源**：取 `deploy/env/dev.env` 的 `MAVEN_MIRROR_URL`（环境变量同名可覆盖，设空为直连），与 dev 部署一致。开发机与 vs 共用的出口 IPv4 会被 Maven
中央仓库限流（全部 404，约 8 小时），宿主机走 IPv6 正常、容器内只有 IPv4，所以在宿主机上测下载正常不代表镜像构建能下载（platform-spi #943）。

**镜像漏洞扫描**（用户 2026-12-01 同意，platform-spi #933）：重段带 `SHOP_GATE_IMAGE_SCAN=1`，images 道在删镜像前对三个镜像跑
`scripts/ci/image-scan.sh`（经 `scripts/security/trivy-scan.sh image`：HIGH / CRITICAL、只报有修复版本的、按 `.trivyignore` 忽略；
漏洞库缓存 `~/.cache/shop-gate/trivy-image-cache`，与 PR 门禁的 trivy-fs 分开）。**只报告，不影响通过与否**：汇总写进当晚报告的「镜像漏洞扫描」一节，
有高危时另开 issue（标签 `nightly-image-scan`，同一提交不重复开，本地记录 `image-issued-<sha>`）。处理：升级基础镜像或依赖；
确认可接受的（如 SAR 内打包、等上游的）写进 `.trivyignore`，写明理由、影响、复核日期。PR 门禁不扫镜像（GitHub Actions 停摆前由 CI 的 image-scan 做）。

### 2.1 定时任务（launchd）

`deploy/launchd/com.yuanyuan.nightly-gate.plist`：每天 02:30（本机时区，开发机为 America/New_York）先 `git fetch github main`，取出 main 上的
`scripts/ci/nightly-full.sh` 到 `~/.cache/shop-gate/nightly-full.sh` 再执行（主仓库工作区可能停在别的提交）。PATH 含 `/opt/homebrew/bin` 与
`~/opt/bin`（开发机的 docker / colima 不是 Homebrew 装的；2026-12-01 前缺这一项，launchd 下找不到 docker），设 JAVA_HOME、TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE。日志 `~/Library/Logs/shop-nightly-gate.log`。

```bash
deploy/launchd/install-nightly-gate.sh            # 安装（先把本脚本合并到 main；需要 gh 已登录、Colima 开机自启）
deploy/launchd/install-nightly-gate.sh --status   # 状态、last-green、最近结果
deploy/launchd/install-nightly-gate.sh --run-now  # 立即触发一次
deploy/launchd/install-nightly-gate.sh --remove   # 卸载
```

Colima 登录后自启（用户 2026-12-01 同意）：`deploy/launchd/com.yuanyuan.colima.plist` 只在加载时跑一次 `colima start`
（已在运行则忽略，不设 KeepAlive，手动 `colima stop` 后不会被拉起），沿用 `~/.colima/default/colima.yaml`。日志
`~/Library/Logs/colima-autostart.log`。LaunchAgent 要用户登录后才运行：开发机已开自动登录 admin（用户 2026-12-01 在系统设置中开启；FileVault 关），重启后自动拉起 Colima、每晚全量、runner 与 mocks 转发；新机器同样要开自动登录或手动登录一次。

```bash
deploy/launchd/install-colima-autostart.sh            # 安装（colima / limactl 按当前 PATH 查找）
deploy/launchd/install-colima-autostart.sh --status
deploy/launchd/install-colima-autostart.sh --remove   # 卸载（不停 Colima）
```

## 3. staging 部署前核对

`scripts/lib/full-gate-check.sh <提交>`：要部署的提交须**等于或是 last-green 的祖先**（或记在 green.log），否则拒绝并提示
`先跑全量：scripts/ci/nightly-full.sh --now`。调用点：

- `DEPLOY_ENV=staging scripts/deploy-dev-local.sh`：在转到 `deploy-remote.sh` 之前核对；
- `scripts/deploy-remote.sh staging deploy`：同步到 vs 之前核对（`run` / `exec` 不核对）；
- vs 上那一侧（`SHOP_REMOTE_DEPLOY=1`）不核对（结果文件只在开发机）；dev 部署不核对。

确需跳过：`SHOP_SKIP_FULL_GATE_CHECK=1`（记 `~/.cache/shop-gate/nightly/skip.log`）。

周四的 deploy-staging 工作流部署 **last-green**（用户 2026-12-01 批准，#931）：第一步读 `~/.cache/shop-gate/nightly/last-green` 作为检出的提交，
所以夜间全量之后 main 上的新合并要等下一次全量通过才进 staging；没有 last-green 时工作流失败并提示。手动触发可填 `ref` 指定提交，仍须通过上面的核对。
自托管 runner 须与开发者同一用户（HOME 下能读到 `~/.cache/shop-gate/nightly/last-green`）。

## 4. GitHub Actions 为主门禁、本机为备用（2026-12-14 起）

当天先按私有仓库的免费额度（每月 2000 分钟）改成 Actions 只手动触发、本机攒批（PR #469）；随后用户把仓库改为公开，
公开仓库的 GitHub 托管 runner 不限分钟、不收费，于是改回自动触发并拆分并行（PR #474 起）：

- **PR 与 push 到 main 自动跑 `ci`**，后端拆成并行作业：`backend-checks`（格式、表归属、迁移、脚本自测）、
  `backend-modules`（除 app 外全部模块）、`backend-app` 5 片（app 测试按 `scripts/ci/app-test-timings.tsv` 的历史耗时
  由 `scripts/ci/shard_app_tests.py` 均衡分配；中国站整链 `cn-site-test` 只在第 1 片，其余片 `-Dshop.skip.cn-site-test=true`）、
  `backend-coverage`（合并各片 JaCoCo 数据后做全模块覆盖率聚合、新代码覆盖率门禁与 SBOM）。新测试类不在耗时表里时按中位数估算，
  分片偏斜明显时用最近一次每晚全量的 surefire 报告重新生成耗时表。
- **合并依据**：PR 的 `ci` 全绿即可合并（仍可用合并列车 `~/.cache/shop-spi/train.sh` 一次合多个）。本机 `local-ci.sh`
  与每晚全量照旧保留：Actions 不可用时用本机门禁，每晚全量继续产出 staging 部署用的 last-green。
- **安全设置**（用户 2026-12-14 已设）：外部贡献者的 PR 一律要批准才跑工作流；只放行 GitHub 官方与名单内的 action，
  且必须固定到完整提交 SHA。工作流里新增第三方 action 时，先请用户把它加进 Settings → Actions → General 的放行名单。
- **trivy 漏洞库不每次联网更新。** `scripts/security/trivy-scan.sh` 在缓存的库 7 天内（`TRIVY_DB_MAX_AGE_HOURS`，缺省 168）
  加 `--skip-db-update`；每晚全量设 0 强制更新。m6 外网下载约 50 KB/s，曾因下载超时记失败。某台机器的库过期又下载很慢时，
  从 nym6 的 `~/.cache/shop-ci/trivy-cache/db` 打包拷过去（约 190 MB）。
- **环境注意**：nym6 上 docker / colima 在 `~/opt/bin`，非交互 ssh 启动门禁要自己带上 PATH；nym6 的 Colima 虚拟机 8 GB，
  dev 常驻约 4 GB，门禁 MySQL 可能被 OOM 杀（`colima ssh -- sudo dmesg -T | grep "Killed process"`），每晚全量会自动暂停 dev；m6 通道 2026-12-25 起默认停用（中国站在上面，见 cn-staging-m6.md 第 3 节）；
  m6 / walle 从 nym6 连接时若提示 Tailscale SSH 二次验证，要用户在浏览器批准。

## 5. 常见问题

- 「相关」判定不符合预期：看 `target/local-ci/mode.log`（判定理由与选择器输出）和 `selected-tests.txt`（每个类的选中原因）。
- 想强制整套：`SHOP_GATE_FORCE_FULL=1 scripts/ci/local-ci.sh <wt> github/main`。
- 新增模块：业务模块默认可相关；若它被大量依赖、或随每个上下文加载，把它加进 `change_scope.py` 的全局清单并写理由。
  新增接入包且加进 app/pom.xml 的 unpack-payment-plugins 时，同步 `DEFAULT_LOADED_PLUGINS`（`test_change_scope.py` 守护）。
