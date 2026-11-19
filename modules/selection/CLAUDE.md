# selection — 智能选品

> 规格：选品页（`docs/design/01-总纲/18-智能选品.md`）「热度信号来源」「热度来源 SPI」「模块、SPI 与数据表」「成本、合规与风险」；评审页 A5；计划 `docs/plans/platform-spi-wave4.md` X1（X2–X4 在本模块继续）；设计变更 `docs/design-changes/platform-spi.md` #600–#615。

## 职责
X1：热度来源配置、每日信号采集、人工导入线索。X2 起：归一聚类、货源匹配、测算打分、AI 报告；X3 推荐页与一键上架；X4 复盘。

## 对外（`com.yuanyuan.selection.api`）
- `TrendSourceAdminApi`：`listSources`（已装配的提供方 + 配置 + 最近一次结果；没装配但有配置的也列出）、`updateSource`（启停须确认合规等级，LICENSED_VENDOR 须合同编号与未过期到期日；总开关关闭 `SEL_DISABLED`；条件更新）、`recentRuns`、`recentSignals`、`enabled`。
- `SignalImportApi`：`importSignals(operatorId, rows)` / `importCsv(operatorId, csv)`（最多 500 行，按去重键跨天幂等）。
- `SelectionError`（SEL_，资源 key 中英文）。

## 来源（`application.sources` 与 `TrendSourceCatalog`）
- 平台默认提供方（Spring bean，进程内直接调用，`PlatformContexts` 造上下文）：`internal`（站内搜索词、按商品归因订单、商品短链点击、问卷自报来源；只经 search / analytics 的 api）、`manual`（CSV 导入，OPERATOR_IMPORT，不调度）、`websearch`（经 `AiCompletionApi` 调 Claude 服务端网页搜索；角色 `selector`，提示词 `prompts/trend-discover/v1.md`、`trend-verify/v1.md`）。行为 TCK：`*TrendSourceTckTest` 实现 `TrendSourceBehaviorTck`。
- 接入包来源（`plugins/shop-plugin-trend-*`，如 `youtube`）：运行时加载，经 `SpiInvoker.provider(TrendSourceProvider.class, …).byCode(code)` 调用；按包里登记的提供方 code 探测，缓存 1 分钟。
- 新来源 = 新接入包（或平台默认提供方）+ 通过 TCK；采集、配置页不改。

## 采集（`SignalCollector`，任务 `selection.signal-collect`）
worker 每天洛杉矶 03:10（ShedLock，心跳，可手动执行）。总开关 `selection.enabled` 关闭即结束。发现：启用 + 合规允许调度（LICENSED_VENDOR 合同过期即自动停用、记 SKIPPED）的 DISCOVER 来源分页到游标为空或声明的页数上限；验证：只能验证的来源（YouTube）对当天出现最多的前 N 个主题（`selection.verify.max-keywords`）分批验证。**每个来源独立 try / catch、外部调用在事务外、结果一个短事务落库**；失败记 `sel_collect_run` FAILED + `SpiException.Kind`。网页搜索另受开关 `selection.source.websearch`。末尾按 90 天与来源条款期限清理。

## 数据（table-owners `selection:`）
`sel_source_config`、`sel_signal`（唯一键 `(source_code, biz_date, dedup_key)`，`strength` 由 X2 回填）、`sel_collect_run`（业务日 × 来源一行）；V202612229334。开关与参数 V202612229335（config）、权限 V202612229336（user）、提示词登记 V202612229337（agent）。

## 配置
开关（默认 0）：`selection.enabled`、`selection.source.websearch`。sys_config：`selection.websearch.queries`（每行一条，≤ 10）、`.max-searches`（3）、`.model-tier`（LIGHT）、`selection.signal.retention-days`（90）、`selection.verify.max-keywords`（10）；AI 子预算 `agent.ai.role-budget.selector`（120 美元 / 月）。

## 依赖
shop-common、shop-spi-runtime、shop-spi-trend、agent（api）、analytics（api）、search（api）、Jackson、shedlock；测试范围 shop-spi-tck。Modulith `allowedDependencies = {"config :: api", "agent :: api", "analytics :: api", "search :: api"}`（X2 起按卡追加 supply、product 等）。ArchUnit「热度来源只经 selection 模块调用」。

## 权限与后台
`selection:read`（查看）、`selection:manage`（来源配置、导入；X3 起含决策），自营运营预置两项。web-admin `selection/TrendSourceAdminController`（`/api/admin/v1/selection/*`），admin-web `pages/selection/TrendSourcesPage.tsx`。工作台待办 `SELECTION_CONTRACT_EXPIRING`。

## 测试
单测 `domain/SourceRulesTest`、`application/SignalCollectorTest`、`application/sources/{Internal,Manual,WebSearch}TrendSourceTckTest`；app `SelectionSignalIntegrationTest`（trend-mock 容器 + Claude 录制桩：一个来源挂了其余照常、同日重跑幂等、合同过期跳过并停用、人工导入去重且不被调度、AI 超预算 websearch 失败、包从 zip 加载、开关关闭）。

## 规则
- 发给 AI 的变量只放检索式、地区、日期（个人信息守卫在网关）；提示词改正文必须升版本并新增 `__agent__` 迁移登记 SHA-256。
- 信号与日志不得含个人信息：摘录、标题有邮箱 / 电话形态即丢弃（`TextGuards`）；接入包的 key 不进日志。
- 不访问其他模块的表与内部包；站内数据只经 analytics、search 的 api。
