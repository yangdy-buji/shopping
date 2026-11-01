# 迭代 0：待回写设计文档的变更与待确认事项

主文档在 Claude Docs，`docs/design/` 是快照。

**2026-10-31 已回写**：第一节 1–21 项与第二节 A 的决定已写入 Claude Docs 主文档（总纲 §3、§11；工程与交付规范 §1、§2、§5、§8、§9；系统交互 §1、§5；API 与鉴权规范 §3；非功能与安全基线 §5；买家端前端架构；一期实施计划迭代 0 退出标准），并同步到 `docs/design/` 快照与 `全部文档合并.md`。

## 一、实现中做出的决定（已回写）

| # | 事项 | 决定 | 依据 / 原因 | 回写位置 |
| --- | --- | --- | --- | --- |
| 1 | 持久化框架 | MyBatis-Plus 3.5.18（mybatis-plus-spring-boot4-starter） | 用户确认；SQL 集中在 Mapper，便于跨模块表访问扫描 | 工程与交付规范 §1 |
| 2 | 表归属登记方式 | `db/table-owners.yml` + `scripts/check-table-owners.py`；迁移脚本名带归属方 | 总纲 §11“表名不强制前缀” | 工程与交付规范 §2 |
| 3 | 模块 api 暴露方式 | 每个领域一个 Maven 模块，api / api.event 用 `@NamedInterface` 暴露；Modulith 检测策略 explicitly-annotated（web-buyer、channel-payment 等嵌套包各为一个模块） | 工程与交付规范 §2“二选一” | 工程与交付规范 §1、§2；总纲 §11 中“业务模块以包划分”的表述需统一 |
| 4 | platform-config 位置 | `modules/platform-config`（包 com.yuanyuan.config）；common 只放 `SysConfig`、`FeatureFlags` 接口 | 工程与交付规范目录树缺 platform-config | 工程与交付规范 §1 |
| 5 | sys_config、feature_flag 表结构 | 见 `db/migration/V202611020902__config__sys_config_feature_flag.sql`；开关规则 JSON：envs / userIds / sellerIds / percentage | 文档只有字段描述 | 专题“模型扩展与打标”或工程与交付规范 §8 |
| 6 | 事件发布登记表 | 用 Modulith 2.1.2 的 v2 结构（多 status、completion_attempts、last_resubmission_date），表名必须为大写 `EVENT_PUBLICATION` | Linux MySQL 表名区分大小写，Modulith 无表名配置 | 总纲 §11 DDL |
| 7 | BizException | 在 §11 签名基础上增加 `ErrorCategory`（决定 HTTP 状态码）与 `details`；错误码用实现 `ErrorCode` 的枚举登记，前缀登记在 `ErrorCodePrefix` | API 规范 §3 需要按类别映射状态码 | 总纲 §11 |
| 8 | traceId 来源 | 错误体 traceId 取 OpenTelemetry 当前 Span | OTel Java Agent 不写线程 MDC | API 与鉴权规范 §3 |
| 9 | 日志不经 OTel 导出 | `OTEL_LOGS_EXPORTER=none`，日志只写 stdout 后由运行环境采集 | OTel 日志采集绕过 logback 编码器的 PII 掩码 | 非功能与安全基线 §5 |
| 10 | 一期部署先用 Docker | 同一镜像 + compose（migrate / web / worker / 前端 / 网关 / 可观测性）；AWS 就绪后再上 Terraform + ECS | 用户确认；AWS 账号未就绪 | 一期实施计划 迭代 0；工程与交付规范 §5、§9 |
| 11 | 前端包管理 | npm workspaces（未用 pnpm） | 少一个工具 | 买家端前端架构 |
| 12 | 买家端组件库 | Tailwind CSS 4 + Radix UI 原语 | 文档“Radix UI 或 React Aria”二选一 | 买家端前端架构 §6 |
| 13 | CI 平台与 dev 部署 | 代码镜像到 GitHub（yangdy-buji/shopping，私有），CI 用 GitHub Actions；dev 环境部署在本机 Docker，合并到 main 后由本机的 GitHub 自托管 runner 自动执行 `scripts/deploy-dev-local.sh`（`deploy-dev` 工作流）；远程主机部署保留为手动的 `deploy-dev-remote` | 用户确认；AWS 未就绪 | 一期实施计划 迭代 0 退出标准（“CI/CD 到 ECS dev”）；工程与交付规范 §5、§9 |
| 14 | 事件契约库（A 的结论） | 领域事件放在 shop-events（`com.yuanyuan.events.{发布模块}`），不属于任何 Modulith 模块；只有发布模块能构造（ArchUnit），契约库只依赖 JDK 与 shop-common-core | 用户确认采用方案 1；`EventCycleProbeTest` 证明可消除循环 | 总纲 §11“包与坐标”“事件”；工程与交付规范 §1、§2；系统交互 §5 |
| 15 | 纯 Java 公共库 shop-common-core | Money、Quantity、错误码、分页、DomainEvent、PiiMasker、SysConfig / FeatureFlags / IdempotencyStore 接口移入 shop-common-core（包名仍为 com.yuanyuan.common）；shop-pricing-core、shop-events 只依赖它；三者用 maven-enforcer 禁止 Spring | 用户确认“计价核心不依赖 Spring” | 总纲 §11；工程与交付规范 §1、§2 |
| 16 | 税务与消息渠道模块 | 新增 channel-tax（Stripe Tax，只被 trade 调用）与 channel-messaging（SES、Twilio，只被 notification、report 与 web-hook 调用）；channel-open 仍为客服工具 | 设计已有依据：系统交互 §1 列出 channel 的 tax、cstool、messaging 子包，总纲 §3 调用矩阵有“交易 → 渠道（税务）”“notification、report → 渠道（邮件短信）”；与成熟平台把税务引擎（Avalara、TaxJar、Stripe Tax）和消息供应商各自做成独立适配层的做法一致 | 总纲 §3；工程与交付规范 §1；系统交互 §1 |
| 17 | 调用矩阵强制 | 各模块 `@ApplicationModule(allowedDependencies = {"x :: api", …})` 按总纲 §3 矩阵配置（所有模块可只读调用 config）；platform-config 由 ArchUnit 禁止依赖其他模块 | A 确定后补齐 | 总纲 §3 |
| 18 | C1 用户 ↔ 通知同步循环 | 依赖倒置：notification.api 定义 `RecipientResolver`，由用户模块实现；通知模块不调用用户。矩阵新增“用户 → 通知”，notification 行去掉“用户” | 用户确认方案 1 | 总纲 §3 矩阵；通知与统计 §2 |
| 19 | C2 客服 → 渠道（客服工具） | 矩阵客服行补“渠道（客服工具）”；channel-open 只被 cs 与 web-hook 调用 | 用户确认 | 总纲 §3 矩阵 |
| 20 | C3 渠道表归属 | 每个渠道模块各建 `{渠道}_webhook_inbox`、`{渠道}_outbound_call_log`，只由本渠道模块读写；收件、验签、去重的公共逻辑放 shop-common | 用户确认 | 系统交互 §2 |
| 21 | SAST 工具 | Semgrep CE 取代 CodeQL：CI 内本地扫描（Java、TypeScript、React、OWASP Top 10、密钥规则集），ERROR / HIGH / CRITICAL 阻断，SARIF 存为制品 | 用户确认；CodeQL 扫描私有仓库需 GitHub Code Security 授权 | 工程与交付规范 §5；非功能与安全基线 §10 |

## 二、需要确认的设计冲突

### A. 反向事件订阅与 Modulith 循环检测冲突（已解决）

设计中“A 同步调用 B，同时 B 订阅 A 的事件”（商品 → 库存 + 库存订阅 OfferChanged；交易 → 履约 + 履约订阅 OrderPaid）会被 Modulith 判为循环。
用户确认采用“事件契约单独成库”，见第一节第 14 项。

### B. 其他事项（均已完成）

- C1、C2、C3 已由用户确认并回写，见第一节第 18–20 项。
- 雪花 id worker id：已改为数据库租约分配（`id_worker_lease`，见 app/id/LeasedIdGenerator）。
- 新代码覆盖率门禁：已接入（`scripts/diff-coverage.sh`，后端 JaCoCo 聚合 + 前端 vitest lcov，PR 上 ≥ 70%）；shop-pricing-core 行与分支 ≥ 90%。
- PII 第二层（链路属性白名单）：已在 alloy 的 transform 处理器实现（deploy/docker/alloy/config.alloy），AWS 阶段同一组语句放进 ADOT Collector。
- 测试数据构造器：common test-jar 提供 TestData（id、单号、金额、测试联系方式）与 MutableClock；dev 一键重置 `scripts/dev-reset.sh` 与演示数据目录 db/seed/dev（表归属校验覆盖）。各领域的场景构造器随领域对象在迭代 1 起提交。
- staging：与 dev 同机按 compose 项目 shop-staging 隔离（端口 9000 / 9001），每周四由 deploy-staging 工作流发布 main。
- CI 已在 GitHub Actions 上运行通过（含 Semgrep、gitleaks、Trivy）。

