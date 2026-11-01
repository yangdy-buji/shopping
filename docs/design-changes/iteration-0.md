# 迭代 0：待回写设计文档的变更与待确认事项

主文档在 Claude Docs，`docs/design/` 是快照。

**2026-10-31 已回写**：第一节 1–16 项与第二节 A 的决定已写入 Claude Docs 主文档（总纲 §3、§11；工程与交付规范 §1、§2、§5、§8、§9；系统交互 §1、§5；API 与鉴权规范 §3；非功能与安全基线 §5；买家端前端架构；一期实施计划迭代 0 退出标准），并同步到 `docs/design/` 快照与 `全部文档合并.md`。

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
| 13 | CI 平台与 dev 部署 | 代码镜像到 GitHub（yangdy-buji/shopping，私有），CI 用 GitHub Actions；dev 环境部署在本机 Docker（`scripts/deploy-dev-local.sh`，合并后手动执行），deploy-dev 工作流只保留手动触发 | 用户确认；AWS 未就绪 | 一期实施计划 迭代 0 退出标准（“CI/CD 到 ECS dev”）；工程与交付规范 §5、§9 |
| 14 | 事件契约库（A 的结论） | 领域事件放在 shop-events（`com.yuanyuan.events.{发布模块}`），不属于任何 Modulith 模块；只有发布模块能构造（ArchUnit），契约库只依赖 JDK 与 shop-common-core | 用户确认采用方案 1；`EventCycleProbeTest` 证明可消除循环 | 总纲 §11“包与坐标”“事件”；工程与交付规范 §1、§2；系统交互 §5 |
| 15 | 纯 Java 公共库 shop-common-core | Money、Quantity、错误码、分页、DomainEvent、PiiMasker、SysConfig / FeatureFlags / IdempotencyStore 接口移入 shop-common-core（包名仍为 com.yuanyuan.common）；shop-pricing-core、shop-events 只依赖它；三者用 maven-enforcer 禁止 Spring | 用户确认“计价核心不依赖 Spring” | 总纲 §11；工程与交付规范 §1、§2 |
| 16 | 税务与消息渠道模块 | 新增 channel-tax（Stripe Tax，只被 trade 调用）与 channel-messaging（SES、Twilio，只被 notification、report 与 web-hook 调用）；channel-open 仍为客服工具 | 设计已有依据：系统交互 §1 列出 channel 的 tax、cstool、messaging 子包，总纲 §3 调用矩阵有“交易 → 渠道（税务）”“notification、report → 渠道（邮件短信）”；与成熟平台把税务引擎（Avalara、TaxJar、Stripe Tax）和消息供应商各自做成独立适配层的做法一致 | 总纲 §3；工程与交付规范 §1；系统交互 §1 |
| 17 | 调用矩阵强制 | 各模块 `@ApplicationModule(allowedDependencies = {"x :: api", …})` 按总纲 §3 矩阵配置（所有模块可只读调用 config）；platform-config 由 ArchUnit 禁止依赖其他模块 | A 确定后补齐 | 总纲 §3 |

## 二、需要确认的设计冲突

### A. 反向事件订阅与 Modulith 循环检测冲突（已解决）

设计中“A 同步调用 B，同时 B 订阅 A 的事件”（商品 → 库存 + 库存订阅 OfferChanged；交易 → 履约 + 履约订阅 OrderPaid）会被 Modulith 判为循环。
用户确认采用“事件契约单独成库”，见第一节第 14 项。

### B. 其他待确认

- **C1 用户 ↔ 通知 同步循环（阻塞迭代 1 的登录验证码）**：通知与统计分页规定验证码、账户安全提醒“由用户模块同步调用 NotificationSendApi.sendNow”，而总纲 §3 矩阵是“notification → 用户（只读，收件人信息）”。两个方向都是同步调用，事件契约库解决不了；矩阵也没有列出 user → notification，现在的 allowedDependencies 会拒绝它。两个方案都要改矩阵：
  - 方案 1（推荐）依赖倒置：notification.api 定义 `RecipientResolver` 接口，由用户模块实现；通知只调用自己的接口。模块边只剩 user → notification（sendNow + 实现接口），个人信息只存在用户模块，隐私删除不用多处处理。
  - 方案 2 收件人快照：notification 订阅用户资料变更事件，本地存一份加密的收件人信息，不再调用 user。代价是邮箱多存一份，要加密、同步，并纳入隐私删除（PrivacyRequestCreated DELETE）。
- **C2 客服 → 渠道（客服工具）**：总纲 §3 矩阵的“客服”行没有列出渠道，但客服模块负责“外部客服工具（Gorgias / Zendesk）绑定”，出站调用需要 channel-open。建议矩阵补“客服 → 渠道（客服工具）”。确认前 cs 的 allowedDependencies 不含 channel-open。
- **C3 webhook_inbox 与 outbound_call_log 的归属**：系统交互 §2 把这两张表归“渠道模块”，一期渠道拆成 5 个 Maven 模块后需要定归属。建议每个渠道模块各自建表（如 `payment_webhook_inbox`），共用的收件与验签逻辑放 shop-common；迭代 2 接 Stripe webhook 前确定。
- 雪花 id 的 worker id 分配：当前用 MyBatis-Plus 默认生成器（按 MAC / 进程推导，多容器有小概率冲突），迭代 1 建业务表前改为数据库租约分配。
- 新代码覆盖率门禁（≥ 70%）：已生成 JaCoCo 报告，按 diff 判定的门禁待 CI 平台确定后接入。
- ArchUnit 渠道规则：channel-payment、channel-logistics、channel-tax、channel-messaging 已限定调用方；channel-open 待 C2 确认后补。
- PII 第二层（链路属性白名单）未做：OTel Java Agent 会采集带查询参数的 URL 等属性；AWS 阶段在 ADOT Collector 配置白名单，Docker 阶段需在 agent 或 collector 上加属性过滤，迭代 1 有带个人信息的接口前完成。
- 测试数据构造器（common 的 Builder，工程与交付规范 §6）未做：已配置 shop-common test-jar，迭代 1 随第一批领域对象补充。
- staging 环境未建（一期实施计划允许迭代 1 补齐）。
- CI 工作流只做过 YAML 语法校验，未在任何平台运行；首次运行可能需要调整（如组织账号下 gitleaks-action 需要 GITLEAKS_LICENSE；Trivy 文件系统扫描可能因传递依赖的高危漏洞失败）。

