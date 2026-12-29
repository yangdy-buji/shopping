# CLAUDE.md — shopping（电商平台）

面向美国市场的电商平台。一期自营（平台是唯一卖家，seller_id = 1），二期开放多商家入驻与结算。与用户交流一律使用中文。

## 设计文档（规格的唯一来源）
设计文档在 `docs/design/`，是开发的规格。写代码前先读相关分页；设计与实现冲突时，先停下来确认，不要在代码里静默偏离；设计需要变更时同步更新文档（主文档在 Claude Docs：https://claude.ai/artifact/ToTtiryhhzxCwbFeEVBfW4 ，`docs/design/` 是 2026-10-31 的导出快照）。

阅读顺序：
1. `docs/开发交接说明.md` —— 已确认决策的摘要
2. `docs/design/01-总纲/00-总纲.md` —— 范围、架构、模块调用矩阵、通用约定（§11）
3. `docs/design/01-总纲/02-一期实施计划.md` —— 迭代范围与退出标准
4. `docs/design/01-总纲/16-工程与规范/` —— 工程与交付、API 与鉴权、买家端前端架构、非功能与安全基线
5. 当前任务涉及的领域页（`docs/design/01-总纲/0x-*.md`）与专题页（`docs/design/01-总纲/15-跨领域专题/`）
6. 页面与交互：`docs/design/02-角色与交互/`（买家端、管理后台（一期）；商家端为二期）

图表：`docs/design/images/*.png`（交互版源码为同名 `.jsx`）。整份合并版：`docs/design/全部文档合并.md`。

## 一期架构约束（必须遵守）
- 单仓 Maven 多模块；groupId `com.yuanyuan`；基础包 `com.yuanyuan.{module}`，模块内分 `api` / `domain` / `application` / `infrastructure`；artifactId 用模块名（如 shop-common、shop-pricing-core、trade、shop-app）。
- 一个后端应用：JDK 25 + Spring Boot 4 + Spring Modulith 模块化单体。模块之间只能通过对方的 `api` 包交互；用 Modulith verify 测试与 ArchUnit 守住边界。
- 数据：一个 MySQL；表归属模块，禁止跨模块 join 与外键；Flyway 迁移只做前向兼容变更。
- 事件：一期不用 MQ，用 Spring Modulith 事件发布登记（与业务同事务落库、失败重试）；事件名以设计文档“系统交互”§5 的事件目录为准；事件类放在 shop-events 的 `com.yuanyuan.events.{发布模块}`，只有发布模块能构造。
- 定时任务：Spring 调度 + ShedLock；截止时间以业务表字段为准，扫表 + 读时判定（见“超时与定时任务”专题）。
- 配置：Parameter Store + Secrets Manager；可热调参数放 `sys_config` 表，功能开关放 `feature_flag` 表。允许经 Pandora SAR 引入 Nacos（RPC 与注册发现），不直接依赖 Nacos 客户端、不作为应用配置来源（用户 2026-11-26 同意，变更 b2b-#40：B2B 发信经 xs 的邮件 RPC，只在 channel-messaging；用户 2026-11-30 同意，变更 ao-#2：AI 模型经 Octopus 的补全 RPC，只在 channel-ai，只给 agent 的 AI 网关用）；一期不引入 XXL-JOB、RocketMQ、K8s。
- 接口模块：web-buyer（/api/buyer/v1）、web-admin（/api/admin/v1）、web-seller（/api/seller/v1，商家后台）、web-b2b（/api/b2b/v1，B2B 贸易站）、web-open（/open/…，发品协议与 MCP）、web-hook（/webhooks/…）。外部渠道只经 channel-payment（Stripe、PayPal 直连）、channel-logistics（EasyPost）、channel-tax（Stripe Tax）、channel-messaging（SES、Twilio；中国站短信为阿里云短信接入包，cn-#27；B2B 发信可选经 Pandora RPC 调 xs 的邮件服务，b2b-#40）、channel-open（客服工具）、channel-ai（AI 模型经 Pandora RPC 调 Octopus，ao-#1；缺省仍为 ai-claude 接入包）接入。中国站（变更 cn-#18，用户 2026-12-02 批准；C3-4c 已实现，cn-#39）：新增业务模块 `invoice`（只依赖 trade 与 channel-tax 的 api），电子发票服务经 channel-tax 接入；微信登录换码同 Google / Apple 在 web-buyer 完成，不新增渠道模块。例外（变更 5-#785）：员工身份与权限来源 Passport（内部身份提供方，不是外部渠道）由 user 模块 `PassportServiceClient` 直接调用（目录登记、成员对账、迁移导入），web-admin 直接做 OIDC 登录。
- 前端：`frontend/buyer-web`（Next.js App Router）、`frontend/admin-web`（React + Vite + Ant Design，管理后台按角色菜单）。
- 部署：AWS ECS Fargate，同一镜像分 web 与 worker 两种角色；基础设施 Terraform（`infra/`）；CI 用 GitHub Actions。

## 编码约定
- 金额：Java 用 `Money`（BigDecimal + Currency），库里 DECIMAL(18,2) + currency CHAR(3)，禁止 double；数量用 `Quantity`。币种（cn-#1）：`Money` 接受两位小数的 ISO 币种、混币种运算抛异常；新建金额用 `Money.of(x, SiteContext.currency())` / `Money.zero(SiteContext.currency())`（站点币种 `shop.site.currency`），已有金额沿用自己的币种，写库 currency 列用 `SiteContext.currencyCode()`；不要再写 `Money.usd(` 与无参 `Money.zero()`（semgrep `money-explicit-currency` 覆盖平台全部主代码；spi 契约与美国服务商接入包除外，cn-#22）。
- 时间：DATETIME(3) 一律 UTC；业务日按站点业务日时区（cn-#2，`shop.site.business-zone`，美国站 America/Los_Angeles、中国站 Asia/Shanghai）：代码用 `SiteContext.businessZone()`，定时任务写 `zone = "${shop.site.business-zone}"`，仓库 / 门店时区为空时回落 `SiteContext.businessZone().getId()`；主代码不要再写 `"America/Los_Angeles"`（semgrep `business-zone-explicit`）。
- 站点国家与地址（cn-#24）：`shop.site.country`（US / CN）→ `SiteContext.country()` / `chinaSite()`；中国地址带 `district`、`regionCode`（6 位区划码，`geo_region` 为准），美国地址两者为空；地址类 record 加字段一律末尾追加并保留旧构造器。重量与尺寸库里保持英制，中国站在边界换算，一律用 common-core `com.yuanyuan.common.unit.Units`。
- 中国站部署（cn-#25）：profile `cn`（`app/src/main/resources/application-cn.yml`）；首次部署 migrate → `scripts/cn/init-site.sh`（命令角色 `site-init`）→ web / worker。profile `cn` 的测试放 `app` 的 `com.yuanyuan.cnsite` 包，只在 surefire 执行 `cn-site-test`（单独 JVM）里跑。
- 并发更新用条件更新（WHERE 当前状态 + version），影响 0 行即冲突。
- 幂等：对外写接口支持 Idempotency-Key，内部按业务幂等键去重。
- 错误：抛 `BizException(code, message)`，code 用模块前缀（见总纲 §11 与“API 与鉴权规范”）。
- 日志、事件、链路中不得出现明文个人信息（邮箱、电话、地址、卡信息）；使用 common 模块的掩码组件。
- 展示与执行共用同一套判定（如 OrderActionPolicy），不要在接口层另写一套。
- 钱货互锁：先锁货再退钱，先收钱再发货（见“交易状态机与钱货一致性”专题）。

## 工作方式
- 每个模块建立自己的 `CLAUDE.md`：模块职责、对外 api、依赖的模块、引用的设计分页。
- 先写测试与契约，再写实现；提交前本地跑单测与 Modulith 校验。
- 生成的代码必须通过 CI 门禁（单测、Modulith 校验、集成测试 Testcontainers、依赖扫描）。
- 外部服务（Stripe、PayPal、EasyPost、Stripe Tax、SES）开发与测试只用沙箱或测试模式。
- 提交信息用 Conventional Commits。

## 当前进度
- 2026-11-02 开工，迭代 0：工程底座（多模块骨架、common 模块、CI/CD 到 ECS dev、Terraform、Flyway、可观测性、两个前端脚手架、外部账号开通）。
- 2026-10-31 迭代 0 工程底座已完成首版（分支 feat/iteration-0）：后端骨架与 common、边界校验、Flyway、Docker 部署、两个前端脚手架、CI 工作流。待确认事项与需回写设计的变更见 `docs/design-changes/iteration-0.md`。
- 2026-10-31 用户确认：事件契约库 shop-events、纯 Java 库 shop-common-core、channel-tax / channel-messaging、Terraform 推后；以上与迭代 0 的实现决定已回写 Claude Docs 与 `docs/design/`。仍待确认的见 `docs/design-changes/iteration-0.md` B 节（C1 用户 ↔ 通知同步循环等）。
- 一期 AWS 就绪前先用 Docker 部署（compose），Terraform 推后；dev 环境部署在本机 Docker：合并到 main 后由本机 GitHub 自托管 runner 自动执行 `scripts/deploy-dev-local.sh`（见 `docs/runbook/self-hosted-runner.md`）；staging 整套与 dev 的模拟服务（compose 项目 shop-mocks）2026-11-22 起在服务器 vs 上（2026-12-05 起 dev 与 staging 的 Stripe、PayPal、EasyPost 都接真实测试环境，这三个模拟服务不再启动，见对应 runbook）（Tailscale 名 vs.lykoi-qilin.ts.net；staging 端口 9000 / 9001，每天美东 05:00（2026-12-24 起由开发机 launchd 触发，platform-spi #946）由 deploy-staging 工作流经 `scripts/deploy-remote.sh` 在 vs 上发布；本机经 launchd 端口转发照旧用 localhost:121xx；vs 运维与回退见 `docs/runbook/vs-server.md`）。
- 2026-11-01 迭代 1（商品与浏览内核）完成：切片 1 账号与权限（PR #13）、2 商品价格库存（#14）、4 搜索与 CMS（#18）、5 商品详情（#19）、3 发品协议 v1（#21）、6 退出演示（记录见 `docs/demos/iteration-1/`）；设计细化与偏差见 `docs/design-changes/iteration-1.md`（已回写主文档，标“请用户复核”的条目待用户确认）。
- 2026-11-01 迭代 2（交易与支付主链路）完成：契约（PR #25）、最小风控（#27）、计价与税（#28）、支付与账本（#29）、多仓与运费（#30）、购物车结算下单（#31）、全链路测试与退出演示（#33）；dev 上退出演示 17 / 17 通过（记录见 `docs/demos/iteration-2/`），真实 Stripe 测试环境复演待用户提供测试 key（`docs/runbook/stripe-test-mode.md`）。设计细化见 `docs/design-changes/iteration-2.md`（已回写，标“请用户复核”的待确认）。
- 2026-11-02 迭代 3（履约与逆向）完成：契约（PR #38）、EasyPost 本地模拟（#37）、履约（#40）、营销（#41）、售后（#43）、资金与交易收尾（#39）、客服（#44）、退出演示与全链路测试（#46）；dev 上退出演示 70 / 70 通过（记录见 `docs/demos/iteration-3/`）。设计细化见 `docs/design-changes/iteration-3.md`（已回写，标“请用户复核”的待确认）。EasyPost、外部客服工具为本地模拟 / 通用桩，拿到账号后切换（`docs/runbook/easypost-test-mode.md`）。迭代 4（上线加固与验收）进行中，计划见 `docs/plans/iteration-4.md`。
- 2026-11-03 迭代 4 编码收尾：切片与上线前收尾（PR #48–#61）、全面代码 review 与跟进（#62–#70、#73）、用户代码建议（消息渠道 SPI #71、履约类型与配送方枚举 #72、提示文案 I18N #74 #76 #78 #79、核心交易中文注释 #75、交易缺陷修复 #77）；设计变更 #1–#299 已回写主文档与 `docs/design/`（`docs/design-changes/iteration-4.md`、`docs/design-changes/i18n-plan.md`）。退出标准中压测、UAT、律师审阅依赖外部条件；GitHub Actions 账单停摆期间以本地 13 道门禁替代 CI。
- 2026-11-03 一期迭代 1–4 收尾完成：盘点 `docs/plans/phase1-closeout.md`（PR #90），切片 P 资金与支付（#91）、O 履约售后运维（#92）、T 交易与详情页（#93）、U 用户隐私通知（#94）；设计变更 #300–#393 已回写 `docs/design/`（主文档待推送）。上线检查表核对记录 `docs/launch/checklist-record.md`（剩余外部条件与待用户决定事项以此为准），UAT 剧本 `docs/uat/`。
- 2026-11-04 迭代 5 波次 1 完成：切片 D（PR #104）、5C 发品 MCP 与召回（#105）、5A 服务券与凭证（#106）、5B 评价（#107）、5E PayPal（#108）、5D 投诉与举报（#109）、D2 库存账务（#110）；dev 演示全链路 70、服务券 17、评价 47、召回 36、投诉 34、PayPal 22 全部通过（PayPal 仅对 mock 验证）；设计变更已回写（`docs/design-changes/iteration-5.md`），外部条件见 `docs/handoff.md`。
- 2026-11-04 迭代 5–6 内部部分与未排期能力已合并（PR #112–#122）：FTC 二次延迟、送装与安装、通知偏好与退订、弃购邮件（默认关闭）、买家资产、搜索运营、帮助中心与后台配置页、发品运营、两轮遗留修复；设计变更 #120–#293 已回写主文档与 `docs/design/`。未做：#22 标签与扩展属性（#258）、#5 规则库与巡检队列（#257）、政策页进 CMS（#244）；PayPal 只对 mock 验证；#291、#292 待用户决定；演示结果由协调人验证后补。
- 2026-11-05 验收修复与功能收尾（PR #123–#131）：标签与扩展属性、规则库与巡检、工单时限与自动分派、SMTP 重投、Redis 启动不再强依赖；设计变更 iteration-5 #300–#416 已回写主文档与 `docs/design/`。本地门禁 14 道（新增 images），以 `target/local-ci/summary.md` 全“通过”为准。用户待办、非功能待办、“请用户确认”汇总见 `docs/handoff.md`；最后一轮验证结果由协调人写入该文件。
- 提示文案：用户可见的错误与提示一律写资源 key（`common-core/src/main/resources/i18n/messages.properties`，规范见 `docs/design-changes/i18n-plan.md`），不要在 `new BizException(…)` 里写字面量（semgrep `biz-message-literal` 拦截）；履约类型、配送方用 `com.yuanyuan.common.model.FulfillmentType` / `DeliveryBy`，不要用字符串比较；对外消息经 channel-messaging 的 `ChannelProvider` SPI 接入。
- 远端：`origin` 为内部 Gogs，`github` 为 GitHub（yangdy-buji/shopping，私有；2026-11-10 至 11-23 曾迁到 voyageseekllc/shopping，该仓库已无法访问；gh 命令带 `--repo yangdy-buji/shopping`），CI 跑在 GitHub Actions。提交邮箱 founder@voyageseekllc.com。
- 内部 Maven 包（bmf、Pandora Starter 等，repo.yangdy.com）在 GitHub 托管 runner 上改从本仓库 GitHub Packages 取：内部包发新版时同时更新 `scripts/ci/internal-maven-artifacts.txt` 并发布到 GitHub Packages（`docs/runbook/github-packages-maven.md`）。
- 部署总览（应用关系、各环境在哪台机器、怎么部署、哪些操作要先问用户）：`docs/runbook/deployment-overview.md`，部署相关任务先读它。
- 常用命令（详见 README.md）：
  - 依赖：`docker compose up -d`；全套部署：`docker compose --profile app up -d --build`
  - 构建与全部测试：`./mvnw verify`（Colima 需 `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`）；格式化：`./mvnw spotless:apply`
  - 表归属校验：`python3 scripts/check-table-owners.py`
  - 本地后端：`java -jar app/target/shop-app.jar --spring.profiles.active=web,local`
  - 前端：`cd frontend && npm ci && npm run dev -w buyer-web`（或 admin-web）；接口变更后 `npm run api:generate`
- 2026-11-05 功能验证（PR #130、#131、#133）：dev `af196d3` 上全部演示与 E2E 通过（明细与未验证项见 `docs/handoff.md`）。门禁脚本入库 `scripts/ci/local-ci.sh`（14 道，含镜像构建），合并前跑 `scripts/ci/merge-check.sh`。
- 2026-11-18 门禁两种模式（用户批准，platform-spi #95、#96）：改动全部是文档（`docs/` 下的 `*.md` 与 `docs/design/images/` 的 png、jsx，其他位置的 `*.md` / `CLAUDE.md`，不含 `frontend/`、`scripts/`、`.github/`、`.semgrep/`、`db/`、`deploy/` 及 `src/`、`resources/` 下的）时 local-ci 走「纯文档」：只跑 commitlint、table-owners、migrations、gitleaks、semgrep，其余 9 道记「跳过（纯文档）」；否则「全量」14 道。merge-check 按 summary.md 首行的模式核对，纯文档另重新判定实际 diff（`scripts/ci/docs_only.py`）。
- 2026-11-19 门禁再提速（用户批准，platform-spi #80、#81）：新增「仅前端」（除文档外只改 `frontend/`，跳过 backend-verify、diff-coverage-backend）与「仅后端」（除文档外不改 `frontend/`，跳过 frontend、diff-coverage-frontend）两种模式，判定 `scripts/ci/change_scope.py`（用基线上的版本）；改 `frontend/api-client/openapi/**`（即改了对外接口）、`frontend/admin-web/src/menu.tsx`、`db/migration/` 下政策页迁移、`scripts/ci/**` 或前后端都改仍走全量。merge-check 按模式核对执行的道全通过、跳过的恰好是该模式那组、失败 0，并重新判定实际 diff。`local-ci.sh … --stage light|heavy` 分段（轻量 9 道 / 重的 5 道，合并写同一个 summary.md），不带 `--stage` 行为不变。
- 2026-11-30 分层门禁（用户批准，platform-spi #930，runbook `docs/runbook/local-gate.md`）：PR 门禁新增「相关」模式——除文档外只改非全局的业务模块（`modules/*`，platform-config 除外）、接口模块 `web/*`、不缺省加载的接入包或 app 具体测试类时，backend-verify 只跑改动模块及其下游模块的单测、app 中引用改动模块包 / 事件包 / controller 路径的集成测试、轻测试与核心集（ModularityTest、ArchitectureRulesTest、MenuPermissionAlignmentTest、AppIntegrationTest、TradeChainIntegrationTest、PaymentFlowIntegrationTest），选择器 `scripts/ci/select_app_tests.py`，结果 `target/local-ci/selected-tests.txt`；改 pom、common*、spi、events、pricing-core、platform-config、channel、scenes、缺省加载的接入包、app 主代码与共享夹具、迁移等全局影响路径仍走整套（仅后端 / 全量）。images 各模式按需：未改 Dockerfile、依赖清单、plugins/、scenes/、deploy/ 等记「跳过（未改镜像相关）」。全量改为每晚 02:30 在 main 上跑（`scripts/ci/nightly-full.sh`，launchd `deploy/launchd/com.yuanyuan.nightly-gate.plist`，结果与 `last-green` 在 `~/.cache/shop-gate/nightly/`，失败开 nightly-gate issue）；staging 部署前要求提交等于或是 last-green 的祖先（`scripts/lib/full-gate-check.sh`，否则先 `scripts/ci/nightly-full.sh --now`，`SHOP_SKIP_FULL_GATE_CHECK=1` 显式跳过）。`SHOP_GATE_FORCE_FULL=1` 强制全量。
- 2026-12-01 分层门禁放宽（用户批准，platform-spi #931）：后端改动可相关、另改前端或 OpenAPI 快照时为「相关含前端」（前端照跑，backend-verify 只跑相关测试）；common-core 提示文案资源 `messages*.properties` 为可相关单元 `i18n`（只跑读文案与引用改动 key / 旧文案的测试）；迁移仍全局。周四 deploy-staging 部署 last-green 而不是 main HEAD。
- 2026-12-14 仓库改为公开（用户决定），GitHub 托管 runner 不限分钟：`ci` 在 PR 与 main 上自动跑并作为主门禁，后端拆成并行作业（app 测试 5 片，`scripts/ci/shard_app_tests.py`），全绿即可合并；本机 `local-ci.sh`、合并列车与每晚全量保留作备用与 last-green；trivy 漏洞库 7 天内不联网更新、每晚全量强制更新（`docs/runbook/local-gate.md` 第 4 节）。外部贡献者 PR 需批准才跑，action 只放行官方与名单内且须固定 SHA，新增第三方 action 先请用户加白名单。
- 2026-11-10 一期收尾：仓库迁到 voyageseekllc/shopping；切片 N 非功能收尾（旧 #135）、F2 小功能与扩展点框架（旧 #141）、G 剩余功能（旧 #142）、H 前端多语言（新 #1）、验证修复 D1（新 #2）已合并，dev 与 staging 部署 `572f3ea`；dev `81ef18d` 全量验证只发现 D1（已修），设计变更 iteration-5 #450–#599 已回写主文档与 `docs/design/`。待办与“请用户确认”汇总见 `docs/handoff.md`，验证结果见 `docs/handoff-archive/2026-11.md`。
- 2026-11-12 全量 E2E（`docs/uat/full-e2e-4a83d6b.md`）E5–E32 全部修复（PR #16–#25）并在 dev `957a338` 验证：gap / reverse / payment / oversell 脚本 75 / 46 / 54 / 8 全过；复核中补修系统工单主题、后台剩余编码、属地备用税率（PR 11.5%，用户 2026-11-13 确认）、买家售后历史重复行；设计变更 iteration-5 #710–#764 已回写主文档与 `docs/design/`。
- 2026-11-13 dev 补验证与 handoff 内部项收尾（PR #26、#27 及本批）：PR 属地税率 11.5% 用户确认；#430 时段占满、两封物流邮件、WebKit 在 dev 补验；修 CSP 违规上报被 CSRF 拒绝（5-#765）、列表卡加购读屏名称（WCAG 2.5.3，#767）；政策页回退 P2 日志告警（#768）；测试服务方不再遗留、dev 停用 135 个（#769）。
- 2026-11-14 按预置角色走查（`docs/uat/role-walk-2026-11-14.md`）与跟进：隐私请求内部备注不再发给买家、无权页面 403、验收时间线不重复、代客创建选商品行、侵权通知计数（5-#770）；运营补订单与运费权限（#771）、经营指标单独授权 report:dashboard（#772）、待办按业务领域分组（#773）、后台错误提示中文（#774，只对 /api/admin/**）、预置角色技师与风控（#775）；低于成本改价审批改为上线前配置（#776）。
- 2026-11-14 部署后用运营账号页面发品复验通过；价格页按链接 offerId 查询、代客创建空规格显示（5-#777）；产品审核须另一人可配置 `product.review.require-different-reviewer`，默认关闭、上线前打开（#778）。
- 2026-11-14 商品上架原因、产品保存提示与批量上下架失败原因按请求语言出中文（后台），买家与开放接口仍英文（5-#779）。
- 2026-11-14 零元单：应付为 0 不走支付渠道，内部记“无需支付”后直接进入待发货；每账号每日零元单上限可配（5-#781）。
- 2026-11-14 后台兜底错误提示（网关 502、断网）按页面语言出中文（5-#780）。
- 2026-11-14 应付 $0.01–$0.49 时银行卡不可用、只走 PayPal 并提示；设价低于 $0.50 给不拦截提示（Agent 发品协议不含价格，不加校验）（5-#782）。
- 2026-11-14 零元单页面文案：不提示税为估算、取消后不显示 Refunded / Paid（5-#783）。
- 2026-11-15 handoff 更新（11-14 进展、上线前配置补零元单上限）；游客合并保留买家参数补测（5-#784）。
- 2026-11-15 管理后台员工登录与权限接入 Passport（分支 feat/passport-staff-login，变更 5-#785，计划 `docs/plans/passport-sso-rbac.md`）：代码、迁移命令 `staff_import`、应急账号与 runbook（`docs/runbook/passport-staff-login.md`）已完成，默认仍是 `LOCAL` 模式；预发演练与生产切换待用户事项，见 `docs/handoff.md`。
- 2026-11-24 B2B 贸易站（voyageseekllc.com）设计批准：新增 `b2b`、`chat`、`web-b2b`（/api/b2b/v1），规格见 `docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md`，进度与任务以 `docs/plans/b2b-voyageseek.md` 为准，设计变更记 `docs/design-changes/b2b.md`。
- 2026-11-25 B2B 步 2–4 合并（PR #182、#184–#187）：询盘与商机、采购商账户、人工聊天与坐席台、AI 接待（回答 + 模型复核两层检查）、后台页、站点 Function 与聊天组件；新模块 b2b、chat、接口模块 web-b2b（`/api/b2b/v1`），设计变更 b2b-#20–#39 已回写 `docs/design/`（22 页、总纲调用矩阵、API 与鉴权规范 §11、非功能与安全基线 §11）。开关缺省全关；dev 演示与真实模型评测通过（`docs/demos/b2b-step2|3|4/`），`chat.ai` 等用户确认 b2b-#35 才开。staging 后端已部署但预览链路未接通、未验证，办法 `docs/runbook/b2b-api.md`。迁移号 2026-12-07 已到 `V202612229802`，新迁移须大于它（用 `~/.cache/shop-spi/claim-migration.sh` 认领）。待办与“请用户确认”见 `docs/handoff.md`。
- 2026-11-16 平台 SPI、业务身份与三个新子系统的实施计划见 docs/plans/platform-spi-master.md（进度、任务卡与执行约定以该文件为准；设计变更记在 `docs/design-changes/platform-spi.md`）。
- 2026-12-02 中国站（vsshop.cn）设计批准：`docs/design/01-总纲/23-中国站（vsshop.cn）.md`，变更 `docs/design-changes/cn-site.md`（cn-#1–#49），进度 `docs/plans/cn-site.md`。同一代码两套部署（profile `cn`、身份 `vsshop.2c`）；先做“去美国假设”切片 C0（`Money` 多币种、业务日时区、站点身份、根 `2c` 绑定下移；C0-1（PR #252）、C0-2（#253）、C0-3（#254）、C0-4（#255）、C0-5（#256）、C1-1（#257，profile `cn`、Host 校验、`site-init`）、C1-2（#258，站点设置字段、buyer-web 构建期语言 `SHOP_SITE_LOCALE`、zh-CN 文案骨架）、C2-1（手机号验证码登录、站点登录方式 `shop.auth.login-methods`、阿里云短信接入包 `shop-plugin-messaging-aliyun-sms`，#259）、C2-2（微信登录、小程序 / App 请求头会话 `X-Session-Token`、客户端头 `X-Client-Type` / `X-App-Version` 与最低版本 426，#260）、C3-1a（支付契约 1.1、路由按站点币种、CNY 路由与 site-init 对齐，#261）、C3-1b（微信支付接入包 `shop-plugin-payment-wechatpay`、TCK 钩子、对账开关 `payment.reconcile.wechatpay`，#262）、C3-1c（收银台与交易接入微信支付：openid 由接口层查、start 前账号风控、提交结果 `nextAction`、漏回调兜底与结果页 `payment-result?sync=true`、网页扫码，#263）、C3-2（支付宝接入包 `shop-plugin-payment-alipay`、网页跳转支付、通知回 `success`（契约 1.1 追加 `ParsedWebhook.ackBody`）、对账开关 `payment.reconcile.alipay`，#264）、C3-3a（快递鸟接入包 `shop-plugin-logistics-kdniao`、物流契约 1.1 一次推送多单与供应商应答正文，#265）、C3-3b（履约改用站点物流提供方 `siteProvider()`、不能询价的直接购买、发货地址支持中国地址、退货件上门取件，#267）、C3-3c（运费模板 PROVINCE、选仓 `NEAREST_PROVINCE` 与时效表 `warehouse_province_transit`、承运商字典按站点国家与 `GET /api/buyer/v1/carriers`，#268）、C3-3d（小程序发货信息上传：支付契约 1.2 发货信息端口、`pay_shipping_upload` 与任务 `payment.shipping-info-upload`、快递编码按微信支付连接参数 `express-codes`，#269）、C3-4a（价内含税：站点参数 `shop.site.tax-inclusive`、税率表运行参数 `tax.cn-inclusive.rates`、订单行价内税额、上架原因 `TAX_RATE_MISSING`，#270）、C3-4b（发票契约 `shop-spi-invoice` 1.0、诺诺接入包 `shop-plugin-invoice-nuonuo`、channel-tax `InvoiceChannelApi`，#271）、C3-4c（`invoice` 模块：买家 `/api/buyer/v1/invoices`、后台待人工清单与红冲回填、任务 `invoice.issue`、运行参数 `invoice.freight-tax-code`、事件 `InvoiceIssued` / `InvoiceReversed`，#272）、C4-1a（买家确认收货 `POST /api/buyer/v1/orders/{orderNo}/confirm-receipt`、动作 `CONFIRM_RECEIPT` 只在中国站、complete_type `BUYER_CONFIRMED`；site-init 写七天无理由、签收后 10 天自动确认，#273）、C4-1b（活动详情 `GET /api/buyer/v1/promotions/{id}` 公开接口、活动标签文案按站点币种与语言）、C4-1c（后台商品导出 `product-transfer/v1` 与导入为待审核发品提交）已完成；C4-2 拆为 a–e，C4-2a（买家站地址表单中国版：省市区三级联动、手机号、地址显示，后端地址字段错误按请求语言出中文）已完成；C4-2b（支付页：手机浏览器带 `X-Client-Type: h5`，支付宝手机网站支付，微信内提示）已完成；C4-2c（买家发票页、活动详情页、确认收货二次确认、结算页“不支持七天无理由”、退货上门取件文案）已完成；C4-2d1（后台价内税税率页签、电子发票处理页、小程序发货信息上传失败列表）已完成；C4-2d2（后台运费模板公斤与省份、仓到省份时效、中国仓库地址与发货地址页）已完成；C4-2e（买家站其余中文文案、后端买家提示中文、母语审校清单）已完成；C3-3e（快递鸟上线修正：增值版轨迹 8008 / 8001、物流契约 1.2 顺丰手机号后四位、面单备注 20 字，方案 `docs/plans/cn-kdniao-live.md`）已完成，进度以 `docs/plans/cn-site.md` 为准）。用户 2026-12-02 决定：系统未上线前大步改动，能现在做的尽快做，C0 起立即开工（不等 12-18 冻结）；设计已同步 Claude Docs 主文档。
- 2026-12-04 中国站 staging 临时部署在 m6（用户同意，cn-#50，runbook `docs/runbook/cn-staging-m6.md`）：`DEPLOY_ENV=cn-staging scripts/deploy-dev-local.sh`，买家站 http://m6.lykoi-qilin.ts.net:9010；中国渠道用模拟服务（profile `cn-mocks`：阿里云短信 C5-1a PR #297、快递鸟 C5-1b、微信支付 C5-1c1 #301、支付宝 C5-1c2 #302、诺诺 C5-1d #303）；部署与 m6 门禁共用锁，门禁期间停中国站 staging。2026-12-05 整链演示 `scripts/demo/cn-site/payment-chain.py` 40 / 40（微信 / 支付宝付款与退款、快递鸟打单签收、确认收货后诺诺开票，记录 `docs/demos/cn-c5-1c1|c5-1c2|c5-1d/`）。剩 C5-1e（阿里云，等用户主体注册与账号）与 C5-2 全场景验收。
- 2026-12-07 小程序对接（C5-3，cn-#56）：对照小程序 uxapp 的接口调用补四项买家接口——`GET /orders/counts`、资料 `phoneMasked`、站内信 `category` 筛选与 `GET /inbox/{id}`、`GET /coupons/{couponId}` 与 `GET /catalog/search?coupon=`；方案 `docs/plans/miniprogram-api-gaps.md`，小程序侧任务在 uxapp `Docs/backend-gap-and-miniapp-tasks.md`。头像存服务端、真机联调入口待用户确认。买家接口对接文档 `docs/api/`（`README.md` 对接指南手写；`buyer-api-reference.md` 由 `python3 scripts/docs/gen-buyer-api-reference.py` 从契约快照生成，买家接口变更后重新生成并提交）。
- 2026-11-30 AI 调用统一收口到 Octopus（用户批准方案，变更 `docs/design-changes/ai-octopus.md` ao-#1–#6，方案 `docs/plans/ai-octopus-centralization.md`）：Octopus 新增通用补全端口 `CompletionPort:1.0`（`~/works/octopus` 分支 feat/completion-port）；平台新模块 channel-ai，AI 网关按业务身份绑定（`AI_PROVIDER_2B` / `AI_PROVIDER_2C`，缺省 claude）分流。2026-12-01 Octopus 已部署（master `ac263d8`，us = vs、cn = m2）；dev 与 staging 的 2b 已切到 Octopus（ao-#8，PR #235），演示与真实模型评测达标，记录 `docs/demos/b2b-step4-octopus/`；2c 与生产未切。
- 2026-12-07 全局代码 review（`docs/reviews/2026-12-06-global-review.md`）：高优先级 H1–H13 与用户确认的决定 1、2、3、5 已合并（PR #339–#343，设计变更 iteration-5 #811–#823，已回写 `docs/design/`；review 以来的设计变更 2026-12-12 已同步 Claude Docs 主文档）；阈值类参数一律放 `sys_config` 可调。决定 4（接入包公共库）已确认，两批已合并（#843、#920）；中优先级 2026-12-09 全部修完（至 #862）；拆分清单 2026-12-11 全部完成（#871–#911，纯重构）；补注释 2026-12-12 完成（#912–#918，PR #429、#435），顺带修前端写死洛杉矶时区（#919，PR #433）；清单外 80 行以上的 71 个超长方法 2026-12-13 已拆完（#921–#991，PR #448–#458），拆分中发现的三处缺陷另修（#993–#995，PR #463），进度以该文档状态行为准。
