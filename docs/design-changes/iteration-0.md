# 迭代 0：待回写设计文档的变更与待确认事项

主文档在 Claude Docs，`docs/design/` 是快照。下列各项确认后回写主文档并更新快照。

## 一、实现中做出的决定（需回写）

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
| 13 | CI 平台与 dev 部署 | 代码镜像到 GitHub（yangdy-buji/shopping，私有），CI 用 GitHub Actions；dev 环境部署在本机 Docker（`scripts/deploy-dev-local.sh`，合并后手动执行），deploy-dev 工作流只保留手动触发 | 用户确认；AWS 未就绪 | 一期实施计划 迭代 0 退出标准（“CI/CD 到 ECS dev”）；工程与交付规范 §5、§9 |

## 二、需要确认的设计冲突

### A. 反向事件订阅与 Modulith 循环检测冲突（阻塞迭代 1–2 的模块接线）

设计中有多处“A 同步调用 B，同时 B 订阅 A 的事件”：

- 商品 → 库存（同步只读：上架前置校验）；库存订阅 OfferChanged(CREATED)
- 交易 → 履约（同步 holdSlot / calculateFreight）；履约订阅 OrderPaid 建发货单
- 交易 → 支付（同步 startPayment）；交易订阅支付成功事件（同向，无冲突）

Spring Modulith 把事件监听也计为模块依赖，A ↔ B 构成循环，`verify()` 失败（已用 `EventCycleProbeTest` 复现）。
Maven 层面同样无法双向依赖（每个领域一个 jar 时）。

候选方案：

1. **事件契约单独成库**（推荐）：每个模块的 `api.event` 移到独立的契约 jar（如 `trade-events`，包 `com.yuanyuan.trade.events` 或公共的 `com.yuanyuan.contract.*`），不属于任何 Modulith 模块；监听方只依赖契约 jar。代价：事件包名与“事件放在发布模块的 api.event”约定不同。
2. **api 子模块**：每个领域拆 `xxx-api` Maven 子模块（含接口、DTO、事件），并把 api 包设为 Modulith 共享（shared module）。代价：模块数翻倍，且共享后 Modulith 对 api 的依赖方向不再校验。
3. **改调用方向**：把反向的同步调用改成事件或令牌（例如上架校验改由库存发布“可售状态”事件，商品保存快照）。代价：改设计，部分场景（下单同事务预占）不适用。

### B. 其他待确认

- shop-pricing-core 要求“无 Spring 依赖”，而 `Money` 在 shop-common（依赖 Spring）。建议把 Money、Quantity 等纯值对象拆到无依赖的 `shop-common-core`，迭代 2 前确定。
- 渠道模块清单：Stripe Tax（税务）、SES / Twilio（邮件短信）归哪个 channel 模块（目录树只有 channel-payment / logistics / open）。
- 雪花 id 的 worker id 分配：当前用 MyBatis-Plus 默认生成器（按 MAC / 进程推导，多容器有小概率冲突），迭代 1 建业务表前改为数据库租约分配。
- 新代码覆盖率门禁（≥ 70%）：已生成 JaCoCo 报告，按 diff 判定的门禁待 CI 平台确定后接入。
- ArchUnit 渠道规则弱于规格：已限定 channel-payment 只被 payment / web-hook、channel-logistics 只被 fulfillment / web-hook 调用；channel-open 与税务、邮件短信渠道待清单确定后补。总纲 §3 调用矩阵“未列出的方向一律禁止”尚未用 `@ApplicationModule(allowedDependencies)` 强制（目前只禁止了 4 个明确列出的方向），待 A 节方案确定后补齐。
- PII 第二层（链路属性白名单）未做：OTel Java Agent 会采集带查询参数的 URL 等属性；AWS 阶段在 ADOT Collector 配置白名单，Docker 阶段需在 agent 或 collector 上加属性过滤，迭代 1 有带个人信息的接口前完成。
- 测试数据构造器（common 的 Builder，工程与交付规范 §6）未做：已配置 shop-common test-jar，迭代 1 随第一批领域对象补充。
- staging 环境未建（一期实施计划允许迭代 1 补齐）。
- CI 工作流只做过 YAML 语法校验，未在任何平台运行；首次运行可能需要调整（如组织账号下 gitleaks-action 需要 GITLEAKS_LICENSE；Trivy 文件系统扫描可能因传递依赖的高危漏洞失败）。

