# shopping（电商平台）

面向美国市场的电商平台（一期自营，二期多商家）。

- 设计文档：`docs/design/`（从 Claude Docs 导出的快照，主文档持续更新：https://claude.ai/artifact/ToTtiryhhzxCwbFeEVBfW4）
- 开发交接说明：`docs/开发交接说明.md`
- Claude Code 工作约定：`CLAUDE.md`（含阅读顺序）
- 迭代 0 设计变更与待确认事项：`docs/design-changes/iteration-0.md`

目录结构按“工程与交付规范”§1：Maven 各模块直接放在仓库根目录（未使用早期规划的 `backend/` 子目录）。

## 目录

| 路径 | 内容 |
| --- | --- |
| `common-core/` | shop-common-core：Money、Quantity、BizException 与错误码、分页、DomainEvent、PII 掩码、配置与幂等接口（纯 Java，无 Spring） |
| `common/` | shop-common：依赖 Spring 的公共组件（事件消费去重、Redis 幂等、日志掩码、任务心跳、统一错误体） |
| `events/` | shop-events：领域事件契约库，`com.yuanyuan.events.{发布模块}`（纯 Java，只有发布模块能构造事件） |
| `pricing-core/` | shop-pricing-core：计价、分摊、退款计算（纯函数，迭代 2） |
| `spi/shop-spi-base/` | shop-spi-base：业务身份与商业能力 SPI 的公共契约（只依赖 JDK 与 shop-common-core，平台 SPI 计划 A1） |
| `modules/` | 领域与支撑模块（user、product、trade……、platform-config） |
| `channel/` | 外部渠道适配：channel-payment（Stripe、PayPal）、channel-logistics（EasyPost）、channel-tax（Stripe Tax）、channel-messaging（SES、Twilio）、channel-open（客服工具） |
| `web/` | 接口模块：web-buyer、web-admin、web-open、web-hook |
| `app/` | shop-app：组装全部模块的可部署应用（web / worker / migrate 三种角色） |
| `db/migration/` | Flyway 脚本，命名 `V{yyyyMMddHHmm}__{owner}__{desc}.sql`；表归属登记在 `db/table-owners.yml` |
| `frontend/` | npm workspaces：buyer-web（Next.js）、admin-web（Vite + Ant Design）、api-client |
| `deploy/docker/` | Docker 部署的网关与日志采集配置 |
| `infra/` | Terraform（AWS 就绪后补齐） |
| `docs/` | 设计文档快照、runbook、安全清单、设计变更记录 |

各模块的作用与依赖关系图见 [docs/architecture/modules.md](docs/architecture/modules.md)。

## 本地开发

前置：JDK 25、Node 22+、Docker。

```bash
# Homebrew 的 openjdk@25 是 keg-only，需要指定 JAVA_HOME（可写进 ~/.zshrc），
# 或执行 sudo ln -sfn /opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk /Library/Java/JavaVirtualMachines/openjdk-25.jdk
export JAVA_HOME=/opt/homebrew/opt/openjdk@25
# macOS 上用 Colima 时，Testcontainers 需要
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
```

```bash
# 依赖：MySQL 8.4、Redis 7.4、OpenSearch 2.19、Mailpit、MinIO。模拟服务（stripe-mock 等 9 个，profile mocks）dev 跑在服务器 vs 上，
# 本机经 launchd 端口转发照旧访问 localhost:12111–12119（本机后端对接 stripe-mock：STRIPE_BASE_URL=http://localhost:12111 STRIPE_API_KEY=sk_test_123；
# 端口转发安装与回退见 docs/runbook/vs-server.md）；不用 vs 时 docker compose --profile mocks up -d 在本机起
docker compose up -d

# 后端（local profile 启动时自动执行 Flyway；Swagger UI: http://localhost:8080/swagger-ui.html）
./mvnw -pl app -am install -DskipTests
java -jar app/target/shop-app.jar --spring.profiles.active=web,local
#   worker 角色：--spring.profiles.active=worker,local --server.port=8090 --management.server.port=8091

# 前端
cd frontend && npm ci
npm run dev -w buyer-web      # http://localhost:3000
npm run dev -w admin-web      # http://localhost:5173（/api/admin 转发到 8080）
npm run api:generate          # 后端启动后，从 OpenAPI 重新生成 TypeScript 类型（接口变更时必须执行并提交）
```

## 测试与校验（提交前本地执行，与 CI 门禁一致）

```bash
./mvnw spotless:apply                  # 格式化
./mvnw verify                          # 单测、Modulith / ArchUnit 边界校验、Testcontainers 集成测试、OpenAPI 一致性
python3 scripts/check-table-owners.py  # 表归属校验

cd frontend
npm run lint && npm run typecheck && npm test && npm run build
cd buyer-web && npx playwright test    # E2E 冒烟 + axe 无障碍
```

## Docker 部署（AWS 就绪前的 dev 环境）

> 部署总览（应用拓扑、外部应用、机器与环境、配置分层、各环境部署流程、需用户批准的操作）：[docs/runbook/deployment-overview.md](docs/runbook/deployment-overview.md)。

```bash
docker compose --profile app --profile mocks up -d --build # 迁移 → web + worker → 前端 → 网关（含本机模拟服务；部署脚本见下）
docker compose --profile app --profile obs up -d --build   # 加 Grafana（链路 / 指标 / 日志）；需设 OTEL_SDK_DISABLED=false
```

| 地址 | 内容 |
| --- | --- |
| http://localhost:8000 | 买家站（/api/buyer、/open、/webhooks 转发后端） |
| http://localhost:8001 | 管理后台（/api/admin 转发后端） |
| http://localhost:8000/healthz | 后端就绪探针 |
| http://localhost:3001 | Grafana（Tempo 链路、Prometheus 指标、Loki 日志、告警规则与 `shop` 看板；staging 为 13001，见 docs/runbook/alerting.md） |

同一后端镜像按 `SPRING_PROFILES_ACTIVE` 运行：`migrate`（执行 Flyway 后退出，部署前一次性任务）、`web`（接口）、`worker`（定时任务、事件补投）。
dev 环境部署在本机 Docker：合并到 main 后，`.github/workflows/deploy-dev.yml` 在本机的 GitHub 自托管 runner 上自动执行 `scripts/deploy-dev-local.sh`（镜像标签为 git 短 sha；runner 说明见 `docs/runbook/self-hosted-runner.md`）。也可手动执行该脚本，`OBS=1` 同时起可观测性。

本机 dev 的辅助服务：Mailpit 收件箱 http://localhost:8025 （验证码等邮件在这里看）。首次部署时 `scripts/deploy-dev-local.sh` 在 `~/.config/yuanyuan/{dev,staging}.secrets` 生成数据密钥、初始管理员（admin@example.test）密码与 stripe-mock 阶段的 Stripe webhook 签名密钥（缺哪项补哪项）；支付在 Stripe 测试 key 到位前对接 stripe-mock，切换步骤见 docs/runbook/stripe-test-mode.md；管理后台首次登录须绑定 TOTP。Google 登录配置 `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET` 后才显示按钮；EasyPost 地址校验配置 `ADDRESS_VERIFIER=easypost` 后启用（默认本地桩）；物流渠道在 EasyPost 测试 key 到位前对接本地模拟服务 easypost-mock（http://localhost:12112 ，推进轨迹等控制接口见 deploy/docker/easypost-mock/README.md），切换步骤见 docs/runbook/easypost-test-mode.md。

dev 的模拟服务与 staging 整套在服务器 vs 上（2026-11-22 起，docs/runbook/vs-server.md）。staging（compose 项目 `shop-staging`，买家站 http://vs.lykoi-qilin.ts.net:9000 、管理后台 http://vs.lykoi-qilin.ts.net:9001）：每周四由 `deploy-staging` 工作流发布 main，或手动 `DEPLOY_ENV=staging scripts/deploy-dev-local.sh`（自动转到 `scripts/deploy-remote.sh`，在 vs 上部署）。重置 dev 数据：`scripts/dev-reset.sh`。新代码覆盖率：`scripts/diff-coverage.sh backend|frontend`。

生产（AWS 就绪前部署在一台 Docker 主机上，compose 项目 `shop-prod`，网关按域名分站点 www / admin / open / hooks / static / media.vsmall.cc，作为 Cloudflare 源站监听 80 / 443；域名、证书与 DNS 见 docs/runbook/domains.md）：只经 `deploy-prod` 工作流手动触发 `scripts/deploy-prod.sh`（缺 live 密钥时拒绝部署并列出缺项）；密钥清单、首次部署、备份恢复（`scripts/ops/mysql-backup.sh`、`scripts/ops/restore-drill.sh`）与迁 AWS 的替换点见 docs/runbook/prod-docker.md。告警邮件发往 alert@voyageseekllc.com（SMTP 配置见 docs/runbook/alerting.md）。

运维与上线（迭代 4）：发布、回滚与回滚演练 `docs/runbook/release.md`（`scripts/ops/rollback-drill.sh`）；冒烟 `scripts/ops/smoke.sh --buyer <买家站> --admin <管理后台> [--open <开放平台>]`；告警与看板 `docs/runbook/alerting.md`；值班与故障预案 `docs/runbook/oncall.md`、`docs/runbook/incidents.md`；生产数据初始化 `docs/runbook/data-init.md`（`scripts/ops/init-data.py`）；压测脚本 `load/`（本机隔离环境 `load/run-local.sh`，记录 `docs/perf/iteration-4.md`）。
