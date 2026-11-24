# 总控执行计划（SPI、业务身份、供应链、选品、引流与 AI 自动化）

> 这是实施的主文件：从这里开始，按「并行泳道」的顺序取任务；任务卡里引用的规格都在下面「文档索引」列出的文件里，不需要再去别处找。
> 状态约定：任务开工或完成后，在该任务标题后标注「进行中」或「已完成 + 合并请求号」；未标注即未开始。
> 在线版是主设计文档的「总控执行计划」分页（https://claude.ai/artifact/ToTtiryhhzxCwbFeEVBfW4）。执行以本文件为准。

## 文档索引

| 计划里的叫法 | 文件（相对仓库根目录） | 内容 |
|---|---|---|
| 评审页 | [docs/design/01-总纲/20-子系统联通性评审与优化建议.md](<../design/01-总纲/20-子系统联通性评审与优化建议.md>) | 问题清单 A1–A11、B1–B13、C1–C7 与推荐方案 |
| SPI 规范页 | [docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md](<../design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md>) | 业务身份、契约、调用、三种包、隔离、配置、迁移 |
| AI 自动化页 | [docs/design/01-总纲/21-AI 驱动的全链路自动化.md](<../design/01-总纲/21-AI 驱动的全链路自动化.md>) | 分级 L0–L3、自动化地图、动作网关、角色、护栏 |
| 供应链页 | [docs/design/01-总纲/17-供应链（货源与供应商对接）.md](<../design/01-总纲/17-供应链（货源与供应商对接）.md>) | 已按评审回写（2026-11-15） |
| 选品页 | [docs/design/01-总纲/18-智能选品.md](<../design/01-总纲/18-智能选品.md>) | 已按评审回写（2026-11-15） |
| 引流页 | [docs/design/01-总纲/19-引流与流量分析.md](<../design/01-总纲/19-引流与流量分析.md>) | 已按评审回写（2026-11-15） |
| 仓库约定 | `CLAUDE.md`、`docs/handoff.md` 第五节 | 门禁、分支、提交、部署 |
| 设计变更记录 | [docs/design-changes/platform-spi.md](../design-changes/platform-spi.md) | 每个任务完成后加一行 |
| 波次 3–5 的展开任务卡 | `docs/plans/platform-spi-wave<序号>.md` | 进入该波次时创建 |
| 波次 3 任务卡 | [docs/plans/platform-spi-wave3.md](platform-spi-wave3.md) | K1–K4、S1–S8、N1–N3 |
| 波次 4 任务卡 | [docs/plans/platform-spi-wave4.md](platform-spi-wave4.md) | S5、S9、X1–X4、G1–G4、AI1；开头「先说结论」九处与本计划写法的差异，文末待定清单（分用户、总控决定） |
| 波次 5 任务卡 | [docs/plans/platform-spi-wave5.md](platform-spi-wave5.md) | M1–M5 |

## 当前进度（2026-11-18）

- **波次 0、1、2 已完成**：P1–P4；泳道 A（A1–A7，含 A3b）、泳道 B（B1–B6，bmf 1.2.0）、泳道 C（C1、C2）；波次 2 的 R1–R6（PR 号见各任务标题）。
- **波次 1 收尾验证（2026-11-17）**：dev 737d199 / 1d48eed 上四套演示 75 / 46 / 54 / 8 全过、日志带 biz_code，见 `docs/handoff-archive/2026-11.md`「一、最后验证结果 · 2026-11-17 波次 1 收尾」；收尾文档 PR #68。
- **波次 2 收尾验证（2026-11-18）**：R3 在 dev bc600b4 四套 75 / 46 / 54 / 8 全过；R4 在 dev f8bacce gap 75、reverse 46 全过；见 `docs/handoff-archive/2026-11.md`「一、最后验证结果 · 2026-11-18 波次 2 收尾」。
- **波次 2 各任务要点**：R1（PR #58，platform-spi #200–#212）接入包形态与给 R3 / M 泳道的约定见 #202–#204、#209；R3（PR #69，#250–#259）现有扩展点经 `SpiInvoker` 执行，实现注册为挂根身份的平台默认包；R4（PR #73，#260–#268）场景包工程 `scenes/` 与 `scene-oversize`、`scene-gift`、`scene-lithium`，在根身份 `2c` 启用，给后续业务包的提示见 #264；R6（PR #70）停用包回落父身份（#271）。
- **进行中**：波次 3（K1 PR #62、S1 PR #61、S2 PR #72、N1 PR #84、K4 PR #89、K3 PR #90 已完成；其余按 wave3）；波次 5a（M5 支付迁移：已完成，PR #67、#71；MC 清理旧实现已完成，PR #149（2026-11-21 用户决定不等 staging 一周）；M4 已完成；M2 客服工具已完成，PR #81）。
- **新增**：A8 其余事件补 `bizCode`（低优先级，12/18 冻结前，见泳道 A）；A9 补齐 A8 留下的 #69、#70（用户 2026-11-20 决定，见泳道 A）。
- **任务卡**：波次 3 见 `docs/plans/platform-spi-wave3.md`，波次 4（S5、S9、X1–X4、G1–G4、AI1）见 `docs/plans/platform-spi-wave4.md`（2026-11-19 展开，待总控对文末待定作出决定后补「总控决定」一节），波次 5（M1–M5）见 `docs/plans/platform-spi-wave5.md`，各文件开头的「总控决定」一节优先于卡内写法。
- **波次 4 前置调整**（理由见 wave4「先说结论」）：X1 建 selection 骨架；X2 加前置 S5；X3 加前置 N2、G1；X4 加前置 G2；G1、G2 加前置 N2；S9 加前置 S6；AI1 依赖 N3。
- **本机部署与门禁互斥（2026-11-18）**：dev / staging 部署全程取门禁锁 `/tmp/shop-spi-gate.lock`（platform-spi #92，`docs/runbook/self-hosted-runner.md`）。

## 总览

这份计划把四份设计落成可以派工的任务：「子系统联通性评审与优化建议」「商业能力 SPI 与业务身份规范」「AI 驱动的全链路自动化」，以及供应链、智能选品、引流三份子系统设计。共 7 个波次、约 60 个任务。波次 0–2（基础与运行时）给出了完整任务卡；波次 3–6 给出范围、前置与验收，进入该波次时由总控按同一格式展开。

### 已定的决策（2026-11-14）

- 包分三种：接入包、业务包、场景包；横向复用的规则做成场景包。
- 供应商直发用「供应商虚拟仓」建模。
- 不停机上传包放在二期，一期包随镜像发布。
- 先做订单加 `biz_code`。
- 业务身份分段 `[业务形态.]商家.站点.模式` 与 6 个预置身份按本计划执行（2026-11-15 确认）。
- **改动现有链路的工作全部在上线前完成**（2026-11-15 确认）：上线后再改动、再发现问题会影响真实业务。因此波次 1、2 以及渠道迁移（M1–M5，含支付）都排在 12/18 代码冻结前；这取代了此前「支付迁移放到上线后」的安排。
- bmf 及其父 POM 经 Maven 远程仓库分发：远程仓库已在本机 Maven 配置里配好（2026-11-15），可以发布与拉取。
- **2026-11-17 用户决定**（详见波次 3、5 任务卡的「总控决定」）：
  - 问题都在上线前解决，上线前动作可以大一些；上线后尽量不改动。据此 M1–M4 不保留旧实现，只有 M5 在 staging 那一周保留切回开关，清理任务 MC 提前到 12/18 冻结前；主计划原写的「保留切回开关直到上线后稳定两周」作废。
  - **2026-11-21 用户决定**：系统未上线、风险可控，MC 不再等 staging 跑满一周（原 12/11–12/17），立即执行（依据：M5 自 11-18 起在 dev 走新实现，dev `fc5d320` 上 payment 54 / 54、gap 75 / 75、reverse 46 / 46）。上线前出问题用回退 PR 或热修，与 M1–M4 一致（platform-spi #891）。
  - M5 支付在 R5 合并后立即开工，与 M1–M4 并行，12/8 评估时优先保 M5、M4。
  - 第一方触点与归因按退出制，第三方分析先同意；加入律师清单，确认前生产开关关闭。
  - 供应链接入现有链路改为同步调用（可售数写入、取消、改址），不订阅原设计里的三个事件。
- 本计划由你在本机安排执行（自己做或交给编码智能体，Opus 或 Sonnet 均可）；文中的「总控」指安排派工与检查结果的人或会话。

### 波次与里程碑

日期是按「一名总控加最多 4 个并行编码智能体」的粗估，用来排先后，不是承诺。上线日 2027-01-04、代码冻结 2026-12-18 不变。

| 波次 | 内容 | 粗估时间 | 里程碑（验收口径） |
|---|---|---|---|
| 0 准备 | 文档回写、bmf 基线验证、制品分发、计划入库 | 11/15–11/17 | bmf 在 JDK 25 下构建与单测通过；三份子系统设计已按评审结论改完 |
| 1 基础 | `shop-spi-base`、业务身份、全链路 `biz_code`；bmf 改造；短链域名网关 | 11/17–11/25 | 新订单及其下游单据都带同一个 `biz_code`，存量已回填；bmf 1.2.0 发布到远程仓库 |
| 2 运行时 | `shop-spi-runtime`、包的构建与镜像、现有 8 个扩展点迁移、场景包、门禁 | 11/25–12/3 | 现有扩展点全部跑在新运行时上，演示脚本全过；隔离用例（依赖冲突、超时、加载失败）通过 |
| 5a 渠道迁移 | 消息、客服工具、物流、税、支付迁成接入包（M1–M5）；M5 的旧实现清理（MC） | M5 与 M1–M4 并行开发，12/11 前合并；M5 已于 11-18 合并，MC 按 2026-11-21 用户决定提前到 11-21 合并（不等 staging 一周） | 冻结前平台 classpath 上不再有渠道 SDK（MC 后已达成）；支付、履约、逆向演示脚本全过；staging 运行一周无异常（MC 后看的是只有接入包的版本，无切回开关） |
| 3 子系统底座 | 流量分析、供应链核心与人工供应商、AI 底座 | 与波次 2、5a 并行，12/18 前 | 归因与漏斗在上线时已采集；人工供应商能走通一张直发订单 |
| 4 业务子系统 | CJ 接入包、智能选品、引流发布、第一批 AI 动作（L1） | 12/18 前能完成的合并；其余上线后 | 这些是新增功能，不改动现有交易链路；未完成的以功能开关关闭的状态上线，上线后继续 |
| 5b AI 放权 | 达标动作进影子模式并升 L2（AI2、AI3） | 上线后运行满 30 天起 | 需要真实运行数据，只能在上线后 |
| 6 二期规划 | 不停机上传、Nacos 配置源、进程外的包 | 按需 | 各出一份设计，不编码 |

冻结前的取舍规则：波次 1、2、5a 改动现有链路，必须在 12/11 前合并并留一周在 staging 运行。如果某一项到 12/11 还没有合并，就整项推迟到上线稳定之后，不在冻结期和上线前后两周内合并。由总控在 12/8 做一次检查并决定。

### 并行泳道

同一泳道内按箭头串行，不同泳道可以同时进行。同时开工的任务不超过 4 个。

```text
波次 0   P1 文档回写 ║ P2 bmf 基线 → P4 制品分发 ║ P3 计划入库与分支 ║ P5 外部确认（你）

波次 1   泳道 A（shopping）  A1 → A2 → A3 → { A4 ║ A5 ║ A6 } → A7
         泳道 B（bmf）       B1 → { B3 ║ B4 } → B5 → B6        B2 与 B1 并行
         泳道 C（网关）      C1 ║ C2

波次 2   R1 → R2 → { R3 ║ R5 ║ R6 } → R4            （R1 依赖 A1、A2、B6）

波次 3   泳道 K（分析）   K1 → { K2 ║ K3 ║ K4 }
         泳道 S（供应链） S1 ║ S2 → S3 → { S4 ║ S6 ║ S7 } → S8
         泳道 N（AI）     N1 → N2 → N3

波次 4   S5（CJ）→ S9 ║ X1 → X2 → X3 → X4 ║ G1 → G2 → G3 → G4 ║ AI1

波次 5   M1 ║ M2 → M3 → M4 → M5（支付，最后；12/11 前合并，与波次 3 并行）    上线后：AI2 → AI3
```

## 执行约定

所有执行者（人或编码智能体）开工前先读本节。本节与仓库 `CLAUDE.md`、`docs/handoff.md` 第五节不一致时，以仓库文件为准并报告总控。

### 仓库与分支

| 项 | 约定 |
|---|---|
| shopping 仓库 | `~/works/shopping`，远端 `github`（voyageseekllc/shopping），基线分支 `github/main` |
| bmf 仓库 | `~/works/bmf`，模块 `bmf`、`bmf-plugin-manager`、`bmf-repackage-maven-plugin`、`bmf-sample` |
| 工作方式 | 每个任务一个分支、一个合并请求；在独立 worktree 里做（`~/works/shopping-wt/<任务编号>`），不在主工作区改 |
| 分支名 | `feat/<任务编号小写>-<短描述>`，如 `feat/a3-trade-biz-code` |
| 提交信息 | Conventional Commits，正文写明任务编号与设计变更编号 |
| 并行上限 | 同时开工不超过 4 个任务；改同一个文件的任务不并行（泳道图已按此排） |

### 门禁（每个任务都要过）

| 仓库 | 命令 | 通过标准 |
|---|---|---|
| shopping | `bash scripts/ci/local-ci.sh <worktree 绝对路径> github/main` | `target/local-ci/summary.md`：全量 14 道全部「通过」；纯文档 / 仅前端 / 仅后端按首行模式，执行的道全「通过」、跳过的恰好是该模式那组（platform-spi #95、#96、#80） |
| shopping，合并前 | `bash scripts/ci/merge-check.sh <worktree>` | 无报错 |
| shopping，改了迁移脚本 | `python3 scripts/check-table-owners.py` | 退出码 0；新表已在 `db/table-owners.yml` 登记 |
| bmf | 在 bmf 仓库根目录 `mvn -B verify` | 构建成功，无失败与跳过的测试 |
| 合并到 main 后 | 等 dev 自动部署，核对 `tail -n 2 ~/.config/yuanyuan/dev.releases` | 版本与合并提交一致 |

### 编号段

| 泳道 | Flyway 版本段（2026-11-18 起作废，见表下） | 设计变更编号 |
|---|---|---|
| A 业务身份 | V2026122290xx | #1–#99 |
| R 运行时 | V2026122291xx | #200–#299 |
| S 供应链 | V2026122292xx | #300–#399 |
| K 分析 | V2026122293xx | #400–#499 |
| N 与 AI | V2026122294xx | #500–#599 |
| X 选品 | V2026122295xx | #600–#699 |
| G 引流 | V2026122296xx | #700–#799 |
| M 渠道迁移 | V2026122297xx | #800–#899 |

- **Flyway 版本段 2026-11-18 起作废**：改为全局领号 `~/.cache/shop-spi/claim-migration.sh [个数]`（全局递增），门禁要求新版本高于 main 上的最大版本；合并前变基时 main 上已有 ≥ 自己版本号的迁移，就重新领号并改文件名（属代码改动，需重跑门禁），并删掉 target 目录里旧号的副本。设计变更编号仍按上表泳道号段（platform-spi #91）。
- 迁移脚本命名 `V{版本}__{归属模块}__{描述}.sql`，一个脚本只动一个模块的表；只做前向兼容变更（加列带默认值，不删列、不改类型）。
- 设计变更记在新文件 `docs/design-changes/platform-spi.md`，表头与 `iteration-5.md` 相同。bmf 的改动记在 bmf 仓库的 `CHANGELOG.md`。

### 任务卡格式

每张任务卡有六项：**目标**（一句话）、**前置**（必须已合并的任务）、**改动范围**（具体路径）、**步骤**、**验收**（可执行的命令或可核对的结果）、**不做**（明确排除的范围）。

每个任务的完成定义，除了任务卡自己的验收，还包括：

1. 新增或修改的行为有单元测试；跨模块的有集成测试（放 `app` 模块，Testcontainers）。
2. 门禁全过。
3. `docs/design-changes/platform-spi.md` 加一行，写清做了什么、与设计的差异、测试类名。
4. 涉及的模块 `CLAUDE.md` 已更新；新模块有自己的 `CLAUDE.md`。
5. 用户可见的提示用资源 key，不写字面量。
6. 在本计划的仓库副本里把该任务的状态改为「已完成」，并写上合并请求编号。

### 停工条件

遇到下面任一情况，停下来写清现象与可选方案，交总控决定，不自行变通：

- 设计与现有代码冲突，或任务卡里的路径、类名在仓库里找不到。
- 需要改动任务卡「改动范围」之外的模块。
- 现有测试必须改断言才能通过（任务卡明确允许的除外）。
- 需要新增第三方依赖到平台 classpath。
- 需要外部账号、密钥或付费。

### 总控的职责

- 按泳道图派工，确认前置任务已合并再放行下一个。
- 进入波次 3–5 前，把该波次表格里的每一行展开成完整任务卡，存为 `docs/plans/platform-spi-wave<序号>.md`。
- 每个波次结束跑一遍 dev 上的演示脚本（全链路、逆向、支付、超卖），结果写进 `docs/handoff.md`。
- 每个波次结束把设计变更回写主文档与 `docs/design/`。

## 波次 0：准备

### P1 回写三份子系统设计（已完成，2026-11-15，本地 main）

- **目标**：供应链、智能选品、引流三个分页按评审结论改完，后续编码以改后的文档为规格。
- **前置**：无。由设计侧（Claude 对话）执行，不派给编码智能体。
- **改动范围**：主文档三个分页；本地 `docs/design/01-总纲/17、18、19` 三个文件与 `全部文档合并.md`；同时把新增的四个分页（评审、SPI 规范、AI 自动化、本计划）同步到本地。
- **步骤**：按评审页 A1–A11、B1–B13 逐条改；模块名按评审页的命名对照表替换；三套 SPI 的公共部分改为引用 SPI 规范。
- **验收**（已通过）：在 `docs/design/01-总纲/` 的 17、18、19 三个文件里搜索以下字符串均无结果（评审页作为记录保留这些旧名字）：`/hooks/supply`、`FulfillmentOrderReleased`、`FulfillmentCancelRequested`、`ShippingAddressChanged`、`AfterSaleApproved`、`shop-integration-kit`、`platform_sku_id`。
- **不做**：不改任何代码。
- **遗留**：`docs/design/images/supply-architecture.png`（及其 `.jsx`）图里的模块名还是旧名字（`shop-supply-spi`、`provider-cj`），以正文为准；重画不阻塞任何任务。

### P2 bmf 基线验证（已完成，bmf master `cf84822`）

- **目标**：确认 bmf 在 shopping 的运行环境（JDK 25、Spring Boot 4）下可用，并记录基线。
- **前置**：无。
- **改动范围**：bmf 仓库；新增 `docs/baseline-2026-11.md`。
- **步骤**：
  1. 用 JDK 25 在仓库根目录跑 `mvn -B verify`。父 POM 是 `com.yuanyuan:jdk21-parent:0.0.2`，解析不到时先在本机 Maven 仓库里找，找不到即停工上报。
  2. 在 `bmf-sample` 里加一个测试，把 Spring 依赖版本指到 shopping 根 `pom.xml` 使用的 Spring Boot 版本，跑样例里的下单扩展点调用。
  3. 记录：构建结果、测试数、失败项、不兼容点。
- **验收**：`mvn -B verify` 在 JDK 25 下通过；基线文档列出测试总数与不兼容点（没有就写「无」）。
- **不做**：不改 bmf 的行为。
- **结果（2026-11-16）**：起点 `7045ffc` 构建失败，原因是阿里内部 SDK（EagleEye、Diamond）公网解析不到，与 JDK 25 无关；改反射调用、去掉这两个依赖后 `mvn -B verify` 在 JDK 25 下 180 个测试全过（0 失败 0 跳过），新增 `bmf-sample/boot-compat` 用 Spring Boot 4.1.2 跑下单扩展点。运行层面无不兼容。**进 shopping 前须处理**：`jdk21-parent` 的 `<dependencies>` 以 compile 带出 logback-classic、guava、commons-lang3、fastjson2、hutool-all，会随 bmf 进入平台 classpath（见 bmf `docs/baseline-2026-11.md` 第 5 点、platform-spi #101）；已在 bmf master `6fc4dcf` 处理（见泳道 B「B3、B4 结果」）。

### P3 计划入库与分支整理（已完成，本 PR）

- **目标**：编码智能体能在仓库里读到计划；本地分支指向正确的远端。
- **已完成**：本页存为 `docs/plans/platform-spi-master.md`；新建 `docs/design-changes/platform-spi.md`；两者已提交到本地 `main`。
- **剩余步骤**：
    1. 本地 `main` 与 `github/main` 已分叉（本地领先的是设计文档与域名改动的提交，落后的是其后在 GitHub 上合并的合并请求）。先 `git fetch github`，再在 `main` 上 `git merge github/main`，解决冲突后推到 `github/main`（或按仓库约定走合并请求）。
    2. 执行 `git branch -u github/main main`。
    3. 在仓库根 `CLAUDE.md` 的「当前进度」加一行：`平台 SPI、业务身份与三个新子系统的实施计划见 docs/plans/platform-spi-master.md`。
- **验收**：`git status -sb` 第一行显示 `main...github/main` 且没有 ahead / behind；`docs/plans/platform-spi-master.md` 与 `docs/design-changes/platform-spi.md` 在 `github/main` 上。

### P4 bmf 制品分发（已完成，PR #44）

- **目标**：shopping 的本地门禁与 GitHub Actions 都能解析到 bmf 及其父 POM。
- **前置**：P2。
- **步骤**：远程仓库已在本机 Maven 配置里配好。确认 bmf 各模块 `pom.xml` 的发布配置指向该仓库，执行 `mvn -B deploy` 发布当前版本（含父 POM `jdk21-parent`，如果它还不在远程仓库）；在 shopping 根 `pom.xml` 加该仓库声明；GitHub Actions 需要的仓库凭证用仓库密钥注入，不写进代码。CI 拿不到凭证时停工上报。
- **验收**：换一个空的 Maven 本地仓库目录（`-Dmaven.repo.local=/tmp/m2-check`），在 shopping 里 `./mvnw -B -q dependency:get -Dartifact=com.yuanyuan:bmf:<版本>` 成功。
- **不做**：不把仓库账号或令牌提交进任何仓库。
- **结果（2026-11-16）**：`jdk21-parent:0.0.2` 远程已有；发布 `bmf-parent`、`bmf`、`bmf-plugin-manager`、`bmf-repackage-maven-plugin` 的 `1.1-SNAPSHOT` 到 `repo.yangdy.com/snapshots`（正式版 1.2.0 是 B6）。shopping 根 pom 加 `repositories` 与 `pluginRepositories`（Central 第一，yangdy releases / snapshots 其后）。验收用空 settings（`-s` 指向 `<settings/>`，排除本机 settings 里自动注入的仓库）加空本地仓库：未加声明时失败、加声明后 `bmf` 与 `bmf-plugin-manager` 都能解析；在 `app/Dockerfile` 同一基础镜像里不带 settings 同样能解析。仓库匿名可读，CI 不需要凭证。

### P5 外部确认（你）

见本页末尾「需要你处理的事项」。这些不阻塞波次 1–2。

## 波次 1：基础（已完成，2026-11-17）

### 泳道 A：业务身份（shopping）

#### A1 新建 `shop-spi-base`（已完成，PR #43）

- **目标**：提供所有契约共用的基础类型。
- **前置**：P3。
- **改动范围**：新模块 `spi/shop-spi-base`（artifactId `shop-spi-base`，包 `com.yuanyuan.spi`）；根 `pom.xml` 的 `<modules>`。
- **步骤**：
  1. 模块只依赖 JDK 与 `shop-common-core`（取 Money、Quantity 等值对象），用 Maven Enforcer 禁止其他依赖。
  2. 新增类型：`BizIdentity`、`BizContext`、`CapabilityProvider`、`ProviderDescriptor`、`HealthStatus`、`CallContext`、`ConnectionRef`、`CredentialAccessor`、`TokenCache`、`CallBudget`、`Deadline`、`SpiException`（含 `Kind` 九类）、注解 `@SpiContract`。字段以 SPI 规范页的代码为准。
  3. `BizIdentity`：编码正则 `^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$`，长度不超过 64；`parent()` 去掉最左一段；`chain()` 返回从自身到根的列表。
- **验收**：单测覆盖：`dropship.self.vsmall.2c` 的 `chain()` 等于 `[dropship.self.vsmall.2c, self.vsmall.2c, vsmall.2c, 2c]`；`2c` 的 `parent()` 为空；大写、空段、超长编码抛异常。`./mvnw -B -pl spi/shop-spi-base verify` 通过。
- **不做**：不搬动 common-core 里现有的扩展点注解（R3 做）。

#### A2 业务身份注册表与解析器（已完成，PR #48）

- **目标**：业务身份成为可维护的数据；给定商家与履约形态能算出唯一的业务身份。
- **前置**：A1。
- **改动范围**：`modules/platform-config`（表、api、实现）；迁移 `V202612229001__config__biz_identity.sql`；`db/table-owners.yml`；`web/web-admin` 只读列表接口。
- **步骤**：
  1. 建表 `biz_identity`：`code`（唯一）、`name`、`parent_code`、`status`（ACTIVE / DISABLED）、审计列。预置：`2c`、`vsmall.2c`、`self.vsmall.2c`、`voucher.self.vsmall.2c`、`credential.self.vsmall.2c`、`dropship.self.vsmall.2c`。
  2. 在 platform-config 的 api 包新增 `BizIdentityApi`：`resolve(sellerId, fulfillmentType, shipNodeType)` 返回 `BizIdentity`；`exists(code)`；`list()`。
  3. 解析规则：商家段，`seller_id = 1` 为 `self`，其余为 `s<id>`；业务形态段，`VOUCHER` 为 `voucher`，`CREDENTIAL` 为 `credential`，发货节点类型为供应商仓时为 `dropship`，其余不加段；站点与模式固定 `vsmall.2c`。解析出的编码不在表里时，逐级取父编码直到命中。
- **验收**：单测用表格覆盖上述每条规则，含「`s1024` 未登记时回落到 `vsmall.2c`」；`python3 scripts/check-table-owners.py` 通过；管理后台接口返回 6 条预置身份。
- **不做**：不做编辑界面（R6 做）；不按域名识别站点（目前只有一个站点）。

#### A3 订单写入 `biz_code` 并随事件传递（已完成，PR #49）

- **目标**：新订单创建时确定业务身份并落库；交易事件带上它。
- **前置**：A2。
- **改动范围**：`modules/trade`；`events/src/main/java/com/yuanyuan/events/trade/`；迁移 `V202612229010__trade__order_biz_code.sql`。
- **步骤**：
  1. `trade_order` 加列 `biz_code VARCHAR(64) NOT NULL DEFAULT ''` 与索引 `(biz_code, created_at)`。
  2. 同一脚本回填存量：按 `seller_id` 与 `fulfillment_type` 套用 A2 的规则（用 SQL `CASE` 写出），存量没有直发。
  3. 在仓库里搜索写入 `trade_order` 的位置（搜 `trade_order` 的 insert 语句或对应 Mapper），在创建订单处调用 `BizIdentityApi.resolve` 并写入；一笔结算拆出的每个订单各算各的。
  4. 交易事件 `OrderCreated`、`OrderPaid`、`OrderClosed`、`OrderCompleted`、`OrderCancelRequested`、`OrderAddressChanged` 增加最后一个组件 `String bizCode`；保留一个签名与原来相同的构造器（`bizCode` 传空串），让其他模块的测试暂时不用改。
  5. 订单查询视图（买家与后台）增加 `bizCode` 字段。
- **验收**：集成测试：下一笔实物单，`trade_order.biz_code = self.vsmall.2c`，`OrderCreated` 与 `OrderPaid` 的 `bizCode` 相同；下一笔服务券单得到 `voucher.self.vsmall.2c`。迁移后 `SELECT COUNT(*) FROM trade_order WHERE biz_code = ''` 为 0。dev 全链路演示脚本结果与改动前一致。
- **不做**：不改购物车分组逻辑；不改 `flow_code` 的计算。

#### A3b 交易侧补齐下游取值接口（总控 2026-11-17 新增；已完成，PR #52）

- **目标**：A4–A6 需要的交易侧接口一次补齐，让三个并行任务都不必改 `modules/trade`（A4 发起支付处一行传参除外）。
- **前置**：A3。
- **改动范围**：`modules/trade`（api 包与实现）；不加迁移。
- **步骤**：
  1. `OrderForAftersaleView`（`TradeInternalApi.getOrderForAftersale` 的返回）增加 `bizCode`，保留原构造器。
  2. 新增按订单号批量查询业务身份的只读接口（如 `bizCodesByOrderNos(Collection<String> orderNos) → Map<String,String>`，单次上限 500；子单号返回子单身份，父单号返回各子单身份的最近公共祖先，规则同 platform-spi #11），供 A4–A6 的写入点与一次性回填使用。
  3. 父单身份（公共祖先）的计算放在 trade 内部一个可复用的方法里，A4 改发起支付处时直接调用。
- **验收**：单测覆盖批量接口（含混合身份父单取公共祖先、未知订单号不返回）；`OrderForAftersaleView.bizCode` 与订单一致的集成断言；门禁全过。
- **不做**：不改落单逻辑与事件。

#### A4、A5、A6 下游单据带 `biz_code`（三个任务并行；已完成：A4 PR #56、A5 PR #54、A6 PR #55）

| 任务 | 模块与表 | 迁移脚本 | 取值来源 |
|---|---|---|---|
| A4 | `modules/payment`：`pay_order`、`refund_order` | `V202612229020__payment__biz_code.sql` | 创建支付单的入参（交易模块传入）；退款单取原支付单 |
| A5（已完成，PR #54） | `modules/fulfillment`：`fulfillment_order`、`delivery_order`；`modules/aftersale`：`aftersale_order` | `V202612229030__fulfillment__biz_code.sql`、`V202612229040__aftersale__biz_code.sql` | `OrderPaid` 事件的 `bizCode`；售后单取原订单 |
| A6（已完成，PR #55） | `modules/settlement`：`ledger_journal`；`modules/cs`：`cs_case` | `V202612229050__settlement__biz_code.sql`、`V202612229060__cs__biz_code.sql` | 触发分录或工单的事件；与订单无关的分录留空 |

- **共同步骤**：加列（同 A3 的列定义）；写入点赋值；回填存量（按各表上的订单号关联不了别的模块的表，所以用本表已有的 `seller_id`、履约类型列按同一规则推算；本表没有这些列时，由该模块写一次性回填任务，通过交易模块的 api 按订单号批量查询）；本模块发出的事件加 `bizCode`（做法同 A3 第 4 步）。
- **验收**：集成测试：一笔订单从下单到签收再到退款，沿途每张单据的 `biz_code` 与订单一致；各表与订单相关的行 `biz_code` 空值数为 0；禁止跨模块 join 的校验通过。
- **不做**：不加业务逻辑分支，只传递与存储。
- **A4 结果（platform-spi #16–#21）**：支付单取父单身份由交易在 `pay`（卡 / PayPal / 零元单）与关单 `tryClose`（墓碑行）传入；退款单取原支付单；10 个支付事件带 bizCode（父单级值）；存量由交易任务 `trade.payment-biz-code-backfill` 推送回填（周期执行，不用一次性标记）；PayPal 预建单不落支付单，无需单独取值。
- **总控补充（2026-11-17）**：前置加 A3b。下游取值一律从子单级事件（OrderPaid、OrderClosed、OrderCompleted、OrderCancelRequested）或单据上的 `biz_code` 取，不用父单级 `OrderCreated` / `OrderAddressChanged` 的值（那是公共祖先）。A4 的支付单按父单建，取父单身份（公共祖先）；A4 的改动范围补充 `modules/trade` 中发起支付的调用点（只改传参）。回填用 A3b 的批量接口。

#### A7 观测与收尾（已完成，PR #60、#66）

- **目标**：日志、指标带业务身份；去掉过渡用的旧构造器。
- **前置**：A4、A5、A6。
- **步骤**：在处理订单相关请求与事件的入口把 `bizCode` 放进日志 MDC；订单、支付、履约的核心计数指标增加 `biz` 标签；删除 A3–A6 保留的旧签名构造器并修正所有调用处；报表模块的经营指标增加按业务身份筛选。
- **验收**：全仓库搜不到传空串 `bizCode` 的事件构造；dev 上下一单后，日志里该订单的记录带 `bizCode`；四套演示脚本结果与改动前一致。
- **结果（platform-spi #60–#66）**：过渡构造器全部删除，`BizCodeConstructorGuardTest` 守住（只能有规范构造器、不得以空串字面量构造）；监听入口与交易支付 / 取消 / 关单、履约打单写 MDC `biz_code`；下单、关单、支付、退款、打单计数带 `biz` 标签，交易健康看板可按 `biz` 筛选；结算凭证优先取事件 bizCode；工作台经营指标可按业务身份筛选（V202612229070）；`BizCodePropagationIntegrationTest` 覆盖下单到退款的 8 张表；#33 未加的事件暂不补（#66，请总控确认）。dev 验证见 `docs/handoff.md`「一、最后验证结果」。

### 泳道 B：bmf 改造（bmf 仓库）

所有新行为默认关闭或保持旧行为，由 `bmf.properties` 打开，保证现有测试不改断言就能通过。

| 任务 | 目标 | 主要改动文件 | 验收（均要求 `mvn -B verify` 通过） |
|---|---|---|---|
| B1 继承与查找（已完成，bmf master `0b00048`） | 域名式继承；沿身份链跨包查找；场景回落 | `spec/BizInstance.java`（`getParent`）、`core/impl/DefaultExtensionExecutor.java`（`doReduceExecute`）、`core/impl/DefaultBusinessPluginSelector.java`、`spec/Spi.java`（`test`） | 新配置 `bizCodeHierarchy=domain` 时 `a.b.c` 的父级是 `b.c`，缺省仍是 `a.b`；两个包分别支持 `x.y` 与 `y`，请求 `x.y` 而第一个包无实现时命中第二个包；`scenarioFallback=true` 时，带场景的请求在没有场景专属实现时命中未声明场景的实现 |
| B2 类加载与打包（已完成，bmf master `97b8c15`） | 默认自己优先；共享包白名单；清单增加字段 | `bmf-plugin-manager/.../PluginClassLoader.java`、`PluginProperties.java`、`bmf-repackage-maven-plugin` | 两个测试包各带同一个库的不同版本，同时加载后各自返回自己的版本号；白名单内的接口类在两个包里是同一个 `Class` 对象；`META-INF/services` 资源也按自己优先解析；清单新增 `plugin.type`（connector / biz / scene）、`plugin.spiRequires`、`plugin.critical` 三个字段并有解析测试 |
| B3 故障隔离（已完成，bmf master `cdd92c5`） | 超时、并发上限、异常边界、加载失败不连坐；熔断留扩展口 | 新增内部扩展点 `core/spi/InvocationGuard.java` 与默认实现；`core/impl/SpiExtensionRunner.java`；`core/impl/BaseBusinessPluginLoader.java` | 睡眠 2 秒的实现在 200 毫秒超时下返回超时错误，调用线程在 300 毫秒内拿回控制权；并发上限为 2 时第 3 个并发调用被立即拒绝；实现抛 `NoClassDefFoundError` 时调用方收到的是框架定义的异常；一个包初始化抛异常时其余包正常可用，该包状态为 FAILED；标记 `critical` 的包失败时加载整体报错 |
| B4 提供方与配置（已完成，bmf master `efa086b`） | 按绑定或按 code 选提供方；按身份树合并配置；可刷新 | 新增包 `com.yuanyuan.bmf.provider`（选择器）与 `com.yuanyuan.bmf.config`（`BizConfigSource`、合并、刷新） | 子身份未配置时取到父身份的绑定；子身份覆盖单个键时其余键仍来自父身份；列表类配置整体替换；按 code 定向能拿到指定提供方；刷新时新配置校验失败则保留旧配置并抛出可识别的错误 |
| B5 调用器与观测（已完成，bmf master `14dd037`） | 可注入的调用器；脚本默认关闭；调用监听；选择结果缓存 | `BmfInvoker.java`（保留静态门面，内部委托给实例）、`core/impl/DefaultExtensionExecutor.java`、`core/impl/DefaultExtensionLoader.java`；新增 `InvocationListener` | 同一 JVM 可创建两个互不影响的调用器实例；未设置 `scriptEnabled=true` 时不加载脚本执行器；每次调用监听器收到业务身份、扩展点、包名、耗时、结果；连续 1,000 次相同调用只做一次过滤排序（用计数断言），包或配置变化后缓存失效 |
| B6 发布（已完成，bmf master `5254028`，tag `v1.2.0`） | 版本 1.2.0 | 各模块 `pom.xml`、`README.md`、`CHANGELOG.md` | README 补充上述配置项与迁移说明；制品发布到 P4 确定的仓库；shopping 能解析 `com.yuanyuan:bmf:1.2.0` 与 `bmf-plugin-manager:1.2.0` |

B1、B2 结果（2026-11-16）：合并后 bmf `mvn -B verify` 209 个测试全过。新行为都要在 `bmf.properties` 打开，缺省保持 1.1 行为（R1 要配的四项见 `docs/handoff-archive/2026-11.md`「平台 SPI 计划进度」泳道 B 条目）；与任务卡的差异见 platform-spi #102、#103。

B3、B4 结果（2026-11-17）：先做 platform-spi #101（bmf master `6fc4dcf`，209 个测试全过）：`bmf-parent` 把 `jdk21-parent` 以 compile 带出的 logback-classic、guava、commons-lang3、fastjson2、hutool-all、jakarta.annotation-api 改为 provided，bmf 自己的 transmittable-thread-local 也改为 provided（可选），`bmf`、`bmf-plugin-manager` 的运行时依赖树不再含第三方库。B3 合并后 221 个、B4 合并后 240 个测试全过（0 失败 0 跳过）。B3 的超时、并发上限、异常转换、加载失败不连坐四个开关都缺省关闭（R1 要配的项见 `docs/handoff.md`「平台 SPI 计划进度」）；B4 是新增的独立 API。与任务卡的差异见 platform-spi #104、#105；总控追加的共享白名单收窄（JavaMail 由接入包自带）见 #106（bmf master `e43fbbe`）。

B5、B6 结果（2026-11-17）：B5 合并后 bmf `mvn -B clean verify` 266 个、B6 合并后 267 个测试全过（0 失败 0 跳过）。B5 新增可注入的调用器 `com.yuanyuan.bmf.ExtensionInvoker`（builder；参数、业务包、防护名额、监听、缓存按实例隔离；`BmfInvoker` 静态门面委托 `defaultInvoker()`）、调用监听 `InvocationListener` / `InvocationEvent`、开关 `scriptEnabled`（缺省关，唯一改了 1.1 缺省行为的项）与 `selectionCache`（缺省关）；顺带修了同名业务包新实例复用旧过滤缓存的问题，0 命中诊断降为 DEBUG。B6 把 `bmf-parent`、`bmf`、`bmf-plugin-manager`、`bmf-repackage-maven-plugin` 1.2.0 发布到 `repo.yangdy.com/releases`，`sharedPackages` 项末尾带点不再导致匹配失败；空 settings + 空本地仓库下 shopping 能解析 `bmf:1.2.0` 与 `bmf-plugin-manager:1.2.0`，两者运行时依赖不含第三方库（#101 在 1.2.0 上成立）。R1 要打开的开关清单见 `docs/handoff.md`「平台 SPI 计划进度」；差异见 platform-spi #107、#108。

并行关系：B1、B3、B5 都改 `DefaultExtensionExecutor.java`，必须串行；B2 只改插件管理与打包模块，可与 B1 同时做；B4 是新增包，B1 合并后可与 B3 同时做。

### 泳道 C：网关

#### C1 短链域名站点（已完成，PR #42）

- **目标**：`go.{基础域名}` 能到达应用，只暴露短链与 link-in-bio 路径。
- **改动范围**：`scripts/lib/deploy-common.sh`（`derive_domains`）、`deploy/docker/nginx/templates/domains.conf.template`、`scripts/test_deploy_domains.py`、`scripts/ops/gateway-domain-check.sh`、`scripts/ops/gen-local-certs.sh`、`docs/runbook/domains.md`。
- **步骤**：增加 `SHOP_HOST_GO`（缺省 `go.<后缀>`）与 `PUBLIC_GO_URL`；网关新增一个站点：`根路径下 4–10 位字母数字的短码（如 /9QxT）转发到后端的短链接口（按 IP 限流）`，`/bio` 转发到买家站，其余 404；域名表、DNS 清单、自签证书域名列表同步。
- **验收**：`python3 -m unittest scripts/test_deploy_domains.py` 通过，且含新增断言 `SHOP_HOST_GO == go.vsmall.cc`；`gateway-domain-check.sh` 新增三条检查（`/9QxT 转发到后端`、`/api/buyer/` 返回 404、超限返回 429）并全部通过。
- **不做**：后端短链接口（K1 做）；在它完成前请求会得到应用返回的 404。

#### C2 单机阶段的防洪（已完成，PR #47）

- **目标**：流量突增时浏览流量不挤占下单与支付。
- **改动范围**：网关模板与限流配置；`docs/runbook/prod-docker.md`。
- **步骤**：买家站动态接口分两个限流桶：浏览类（商品、搜索、类目）与交易类（购物车、结算、订单、支付），阈值可由环境变量配置；浏览类超限返回 429 并由买家站显示稍后重试页；运维文档写明阈值含义与调整方法。
- **验收**：`gateway-domain-check.sh` 新增检查：浏览类打满后返回 429，同时交易类请求仍返回 200。
- **不做**：ECS 自动扩容（迁到 AWS 后再做）。

#### A8 其余事件补 `bizCode`（总控 2026-11-18 新增；低优先级，12/18 冻结前；已完成，PR #126）

- **目标**：A7 未覆盖的其余约 35 个事件也带业务身份，下游订阅方不必再按订单号回查。
- **前置**：A7。
- **范围**：A7 在 platform-spi #66 列出的未加 `bizCode` 的事件：工单、券核销、轨迹与异常、退货件、拦截与延迟、服务方等（以 #66 的清单为准，开工时先按清单核对一遍当前 main）。
- **步骤**：同 A3 第 4 步：事件记录加规范构造器参数 `bizCode`，发布点从本模块单据的 `biz_code` 或触发事件取值（与订单无关的事件按 #66 的口径留空并在事件 javadoc 写明）；修正所有构造处；`BizCodeConstructorGuardTest` 覆盖新加的事件。
- **验收**：#66 清单内的事件全部带 `bizCode`；全仓库搜不到传空串 `bizCode` 的构造；`BizCodePropagationIntegrationTest` 或新增用例覆盖其中工单、退货件、轨迹三类；四套演示脚本结果不变。
- **注意**：`Provider*`、`CredentialPoolLow` 与订单无关，留空并在 javadoc 写明；`WorkOrder*` 的单据 `service_work_order` 没有 `biz_code` 列，按 #66 经交易 api 按订单号取值（或由总控另定是否加列，加列需领迁移号）。做法按 #12（末尾追加、紧凑构造器 null → 空串、旧 JSON 夹具测试）。
- **不做**：不加业务逻辑分支。

#### A9 补齐剩余事件与包裹的 `bizCode`（用户 2026-11-20 决定；低优先级，12/18 冻结前；已完成，PR #132）

- **目标**：A8 留下的两个问题（platform-spi #69、#70）一并补齐：买家自寄退货件事件带原订单身份；`events/` 下其余事件全部带 `bizCode`。
- **前置**：A8。
- **范围**：#69：`package` 加 `biz_code` 列（领迁移号），售后在 `TrackReturnCommand` 带入原子单身份，退货件事件从包裹取值。#70：开工时全仓库扫一遍 `events/` 下仍未实现 `BizCoded` 的事件，列清单写进设计变更；与订单无关的按 #66 口径留空并在 javadoc 写明。
- **做法**：同 #12（末尾追加、紧凑构造器 null → 空串、只有规范构造器、旧 JSON 夹具测试）；依赖方向按 a456 补充（库存、营销不调交易，由调用方经命令带入）。不加业务逻辑分支。
- **验收**：清单内事件全部带 `bizCode`；`BizCodeConstructorGuardTest` 覆盖；集成测试覆盖买家自寄退货包裹事件带原订单身份；旧 JSON 夹具反序列化测试；现有断言不改；合并部署 dev 后 `reverse_flows.py`、`gap_flows.py` 结果与合并前一致，写进 handoff。
- **结果**：见 platform-spi #71–#75（#75：顺带修 `FulfillmentAftersaleBizCodeIntegrationTest` 轨迹用例的偶发失败）。

## 波次 2：运行时接入 shopping（已完成，2026-11-18）

#### R1 新建 `shop-spi-runtime`（已完成，PR #58）

- **目标**：平台代码有统一的 SPI 调用入口，能从目录加载包。
- **前置**：A1、A2、B6。
- **改动范围**：新模块 `spi/shop-spi-runtime`（依赖 `shop-spi-base`、`shop-common`、bmf 1.2.0、bmf-plugin-manager 1.2.0）；`app` 的配置与集成测试；测试用的包放 `spi/test-plugins/`。
- **步骤**：
  1. `SpiInvoker`（Spring bean）：`provider(契约类, BizContext)` 与 `ext(扩展点类, BizContext)`，方法与 SPI 规范页「调用规范」的示例一致。
  2. `BizContext` 到 bmf `BizInstance` 的适配；bmf 配置 `bizCodeHierarchy=domain`、`scenarioFallback=true`、脚本关闭。
  3. 包目录加载：读环境变量 `SHOP_PLUGINS_DIR`（缺省 `/app/plugins`），用 bmf-plugin-manager 的加载能力；其 HTTP 管理端口保持关闭；共享白名单加入 `com.yuanyuan.spi.`、`com.yuanyuan.common.model.`。
  4. 配置源：实现 bmf 的 `BizConfigSource`，从 Spring 配置 `shop.biz.*` 读取，结构与 SPI 规范页「配置」一节相同。
  5. 熔断：用现有的 `com.yuanyuan.common.resilience.ChannelCircuitBreaker` 实现 bmf 的 `InvocationGuard`。
  6. 指标：`shop.spi.calls{spi, plugin, biz, outcome}` 与 `shop.spi.duration`；健康检查项 `spiPlugins`（关键包失败时为 DOWN）。
- **验收**（集成测试，类名 `SpiRuntimeIsolationIntegrationTest`）：
  - 两个测试包依赖同一个库的不同版本，各自返回自己的版本号。
  - 慢包超时后调用方收到 `SpiException`，类别为「结果未知」，其他包的调用不受影响。
  - 初始化失败的非关键包不阻止应用启动，健康检查显示该包 FAILED。
  - 请求 `dropship.self.vsmall.2c` 而只有 `vsmall.2c` 配置了提供方时，取到该提供方。
  - 指标里能看到带 `plugin`、`biz` 标签的调用计数。
- **总控补充（2026-11-17，开工前必读）**：
  - 共享白名单：A1 的 `Money`、`Quantity` 在 `com.yuanyuan.common`（platform-spi #3），白名单要覆盖契约里实际用到的值对象类，按类或子包精确列出，不放行整个 `com.yuanyuan.common.`。
  - bmf 配置四项缺一不可（platform-spi #103）：`bizCodeHierarchy=domain`、`scenarioFallback=true`、`bmf.plugin.manager.classLoading=self-first`、`bmf.plugin.manager.sharedPackages=…`。
  - 波次 5 需要（wave5 W5-2、W5-3）：方法级注解（如 `@SpiOperation(breaker, timeoutMs)`）决定是否经熔断；`SpiInvoker` 提供只读熔断状态 `isAccepting(contract, code, connectionId)` 与 `.connection(id)` 定向；运行时拒绝时 `SpiException` 带「未发出」标记；`CredentialAccessor` 支持 `credentialRef` 的 `env:<变量>`（含 `env:A|B` 回落）与 `secret:<路径>`；`TokenCache` 进程内实现（过期与提前刷新）。各加单测。
- **不做**：不迁移任何现有调用点；不做管理界面。

#### R2 包的构建与镜像（已完成，PR #63）

- **目标**：包有固定的工程位置与构建产物，镜像里自带包。
- **前置**：R1。
- **改动范围**：新目录 `plugins/`（聚合 POM，父 POM 配好 `bmf-repackage-maven-plugin`）；`plugins/_template/`；后端 Dockerfile；`compose.yaml`；`scripts/ci/local-ci.sh`。
- **步骤**：每个包一个 Maven 模块，构建产物在 `target/plugin/<code>-<版本>/`；镜像构建时把所有包产物拷贝到 `/app/plugins`；本地运行时用目录挂载；模板包含一个最小接入包（清单、一个实现类、一个 TCK 测试类）和「如何新建一个包」的说明。
- **总控补充（2026-11-17，wave5 W5-4）**：app 集成测试以 test 范围、`<type>zip</type>` 依赖各包产物，并排除全部传递依赖（`<exclusion><groupId>*</groupId><artifactId>*</artifactId></exclusion>`），在 `process-test-resources` 解压到 `app/target/test-plugins`，测试配置 `SHOP_PLUGINS_DIR` 指向它。
- **验收**：`./mvnw -B -pl plugins/_template -am verify` 生成符合 SPI 规范页目录结构的产物；构建出的后端镜像里 `ls /app/plugins` 能看到包目录；门禁的 images 一道通过。

#### R3 现有扩展点迁到新运行时（已完成，PR #69）

- **目标**：8 个扩展点都经 `SpiInvoker` 执行，行为不变。
- **前置**：R2。
- **改动范围**：`common-core/src/main/java/com/yuanyuan/common/ext/`、`common/src/main/java/com/yuanyuan/common/ext/ExtensionExecutor.java`；引用 `ExtensionExecutor` 的 15 个文件（分布在 trade、fulfillment、aftersale、product、notification、web-buyer）。
- **步骤**：
  1. 扩展点注解与 `ExecutionPolicy`、`FailureMode`、`ExtensionMatch` 移入 `shop-spi-base`；`@ExtensionPointSpec` 增加 `timeoutMs`（缺省 100）与 `inTransaction`（缺省 true）。
  2. `TagContext` 的内容并入 `BizContext` 的场景与属性；匹配表达式增加 `biz:<身份编码>` 条件（对该身份及其子身份成立）。
  3. `ExtensionExecutor` 保留类名与公开方法，内部转调 `SpiInvoker`；调用点逐个改成传 `BizContext`。
  4. 现有扩展实现留在原模块，统一注册为「平台默认包」（挂在根身份，随平台构建，不单独打包）。
- **验收**：现有扩展点相关单测不改断言全部通过；`ExtensionCatalogGuardTest` 通过；新增测试：超时的扩展实现按该扩展点声明的失败策略处理（REJECT 抛错，SKIP 跳过）；dev 四套演示脚本结果与改动前一致；原有指标 `shop.extension.calls` 仍然有数据（保留一个版本，避免看板断档）。
- **不做**：不改任何扩展实现的业务逻辑；不动渠道 provider。

#### R4 场景包（已完成，PR #73）

- **目标**：支持横向复用的场景包，并把现有按标签匹配的实现归入场景包。
- **前置**：R3。
- **改动范围**：`spi/shop-spi-runtime`；新目录 `scenes/`（与 `plugins/` 同样的构建方式）；现有的大件、礼品单、锂电池相关扩展实现。
- **步骤**：
  1. 场景包清单：`plugin.type=scene`、场景编码、场景识别规则（沿用匹配表达式）。
  2. 业务身份配置增加 `scenes` 列表（沿身份树继承，子身份可用 `-<场景>` 停用）；未启用的场景包不参与该身份的调用。
  3. 优先级：业务包 → 场景包 → 平台默认包。启动校验：两个已启用的场景包在同一个「取第一个」扩展点上都有实现且配置未声明先后时，启动失败并指出是哪两个。
  4. 把大件（拆单规则、拣货指示）、礼品单（两个拣货指示）、锂电池（拣货指示）分别做成 `shop-scene-oversize`、`shop-scene-gift`、`shop-scene-lithium`，在根身份 `2c` 启用。
- **验收**：现有拆单与拣货指示的单测不改断言通过；新增测试：某身份停用 `gift` 后，该身份的礼品单不再产生礼品拣货指示，其他身份不受影响；冲突校验有正反两个用例。

#### R5 门禁与契约测试骨架（已完成，PR #64）

- **目标**：依赖方向与包的约束由构建保证。
- **前置**：R2。
- **改动范围**：`spi/shop-spi-tck`（新模块）；`plugins/`、`scenes/` 的父 POM；`app` 的架构测试；`.semgrep/`。
- **步骤**：Maven Enforcer：包模块只能依赖 `shop-spi-*` 与第三方库，禁止依赖 `shop-common`、任何 `modules/*`、其他包；ArchUnit：平台模块不得引用任何包里的类；semgrep 规则：包代码里禁止 `System.exit`、新建线程与线程池、反射访问 `com.yuanyuan` 下非 `spi` 的类；TCK 基类：校验描述、能力声明与端口一致、契约版本范围。
- **验收**：各有一个故意违规的测试夹具证明规则生效（违规依赖构建失败、违规代码 semgrep 报错）；模板包通过 TCK。

#### R6 管理后台：包与业务身份（已完成，PR #70）

- **目标**：能在后台看到包的状态、启停包、查看每个业务身份最终生效的配置。
- **前置**：R2。
- **改动范围**：`web/web-admin`（接口 `/api/admin/v1/spi/*`，新权限码）；`frontend/admin-web`（菜单「平台配置 → 扩展与接入」）；启停状态存 `sys_config`。
- **步骤**：包列表（编码、类型、版本、状态、最近错误、近一小时调用量与失败率）；启用与停用（写审计日志，关键包停用需要二次确认）；业务身份树与每个身份合并后的配置（只读，标出每一项继承自哪个身份）；业务身份的新增与停用。
- **验收**：页面能列出测试包；停用一个包后其调用立即走父身份或默认实现（集成测试）；无权限账号访问返回 403；前端测试与类型检查通过。
- **不做**：不做配置的在线编辑（配置仍随部署文件下发）；不做包上传。

## 波次 3：子系统底座

波次 3–5 的每一行在开工前由总控展开成完整任务卡。规格以 P1 回写后的子系统设计分页为准，表里的「规格」列指明章节。

### 泳道 K：流量分析（要赶在上线前，优先级最高）

| 任务 | 内容 | 前置 | 规格 | 验收 |
|---|---|---|---|---|
| K1 触点、短链、订单归因（已完成，PR #62） | 新模块 `modules/analytics`：触点采集与合并、短链表与跳转接口（`GET /go/{code}`，网关 C1 已把 `go.{base}/{code}` 改写到此路径，不转发 Cookie）、点击按小时汇总、订单归因（三种模型）；下单接口保存匿名访客 id；采集前读同意状态 | A3、C1 | 引流页「来源归因」「模块与数据表」；评审页 B10、B11 | 集成测试：带 UTM 访问后下单并支付，归因表有三行（三种模型），来源与 UTM 一致；访问短链返回 302 并计一次点击；目标地址不在本站域名下的短链无法创建；退出追踪的访客不产生触点 |
| K2 漏斗事件（已完成，PR #100） | 前端浏览类事件；服务端关键事件（加购之后）经 Modulith 事件异步转发；分析服务作为接入包 `shop-plugin-analytics-posthog` | K1、R2 | 引流页「交易漏斗分析」 | 事件名与属性和设计表一致（契约测试）；事件里无姓名、邮箱、电话、详细地址（断言）；分析服务不可用时下单不受影响 |
| K3 支付后问卷与报表（已完成，PR #90） | 支付成功页问卷；管理后台「流量分析」页（按渠道、活动、帖子；漏斗） | K1 | 引流页「自报来源」「报表」 | 问卷可跳过、每单只答一次；报表数字与归因表的查询结果一致（测试） |
| K4 商品 feed（已完成，PR #89） | Google Merchant Center 商品 feed 生成与定时刷新；不可售商品标记缺货 | K1 | 引流页平台表；评审页 A7、A11 | feed 文件通过格式校验；商品下架后下一次刷新不再可售；链接带约定的 UTM |

### 泳道 S：供应链

| 任务 | 内容 | 前置 | 规格 | 验收 |
|---|---|---|---|---|
| S1 供应商虚拟仓（已完成，PR #61；遗留 S1-3 并入 S6） | 库存模块：仓类型增加 SUPPLIER；该类型不记库存价值；可售数由外部同步写入；分仓与运费按现有逻辑识别该仓 | A3 | 评审页 B5、B6 | 集成测试：只在虚拟仓有货的商品可下单，订单 `biz_code` 为 `dropship.self.vsmall.2c`；该仓出入不产生库存价值变动事件；现有库存与超卖演示脚本不受影响 |
| S2 货源契约与 TCK（已完成，PR #72） | `spi/shop-spi-supply`：提供方、各端口、标准模型、能力枚举；TCK | R5 | 供应链页「供应商 SPI 设计」 | 契约模块只依赖 `shop-spi-base`；TCK 能对一个内存实现跑通 |
| S3 供应链核心（已完成，PR #86、#88） | 新模块 `modules/supply`：供应商与连接、货源商品与绑定（键为 `offer_id`）、采购单状态机、路由、Webhook 收件箱（`/webhooks/supply/...`）、对账、异常工单；事件进 `events/.../supply` | S2 | 供应链页「领域模型」「核心流程」；评审页 B1、B2 | 状态机单测覆盖状态图每条边；「结果未知」时先查再决定是否重试（测试）；同一采购单号重复提交只产生一张供应商订单；表归属校验通过 |
| S4 人工供应商（已完成，PR #93） | `plugins/shop-plugin-supply-manual` 与后台录入页（接单、运单号） | S3 | 供应链页「通用性验证」 | 通过 TCK；在 dev 用人工供应商走通：下单 → 采购单 → 录入运单号 → 买家看到已发货 |
| S6 接入现有履约与逆向（已完成，PR #101） | 直发的 `FulfillmentHandler`；取消接在 `interceptDelivery` 的异步拦截上（按现有拦截结果回报）、改址在 `updateReceiver` 里同步调用供应链（2026-11-17 用户确认，取代原写的订阅 `ShipmentCancelRequired`、`OrderAddressChanged`）；订阅 `AftersaleRefunded`、`AftersaleReshipped`（两事件加 `reasonCode`，platform-spi #380）；运单号调用现有追踪订阅；承运商映射表；缺货与超期触发现有延迟通知；含 S1-3（总控 2026-11-18 决定并入）：售后选退货入仓时避开 SUPPLIER 虚拟仓，改用平台仓 | S3、S1 | 评审页 B1、B8、B9 | 集成测试各一：冷静期内取消不产生采购单；已提交后取消进入拦截并回报结果；改地址在提交前生效、提交后被拒；供应商责任的退款生成索赔单；缺货触发延迟通知 |
| S7 成本入账（已完成，PR #153；原 PR #150 并入 #153） | 账本：直发订单按采购单实际成本结转；索赔赔付入账 | S3；会计答复 | 评审页 B6、B7 | 一笔直发订单发货后，成本分录金额等于采购单实付；试算平衡校验通过 |
| S8 管理后台（已完成，PR #108） | 货源选品与入库、绑定、采购单看板、异常工单、连接健康 | S4、S6 | 供应链页「架构与模块划分」 | 按角色权限可见；前端测试与类型检查通过；走查脚本覆盖主要页面 |

### 泳道 N：AI 底座

| 任务 | 内容 | 前置 | 规格 | 验收 |
|---|---|---|---|---|
| N1 AI 模型接入（已完成，PR #84） | `spi/shop-spi-ai` 与 `plugins/shop-plugin-ai-claude`（官方 Java SDK，结构化输出、批量接口、提示缓存）；调用预算与审计 | R5 | AI 自动化页「组成」「成本」 | 通过 TCK；超月预算后调用被拒绝并返回「额度耗尽」；每次调用有审计记录（模型、提示词版本、输入哈希、花费）；测试用本地桩，不调用真实接口 |
| N2 动作网关与收件箱（已完成，PR #92） | 新模块 `modules/agent`：动作注册、策略表（动作 × 业务身份，沿身份树继承）、动作网关（级别、限额、幂等、试运行、回滚句柄）、收件箱、影子模式、总开关；后台「待我处理」页 | N1、R6 | AI 自动化页「自动化分级」「智能体架构」 | 用一个示例动作（改商品标题）证明：L1 时进入收件箱，批准后生效；L2 且在限额内直接生效并可一键回滚；超限额转入收件箱；总开关打开后全部只建议；子身份未配置时取父身份的级别 |
| AGW 选品与引流接入动作网关（已完成，PR #140） | 总控 2026-11-21 派工（N2 合并后补 X3 #644、X4 #668、G2 #714、G3 #749 / #753、G4 #762 的遗留）：selection 的 `listing.publish`（L1，perDay 3、maxStockCap 50）、`listing.delist`、`listing.retitle`，growth 的 `post.publish`（L1）、`post.resume`（L1）、`post.variant.retry`（L0）在本模块 `application/actions/` 实现；sys_config 三项上限迁到策略 limits；一键上架、采纳下架、提交审核与审核通过、恢复建议、发布失败都经网关与收件箱；网关关闭时按钮置灰 | N2、X3、X4、G2–G4 | AI 自动化页「全链路自动化地图」；modules/agent/CLAUDE.md「接入动作网关」 | `publishGoesThroughGatewayAtL1`（X3、G2）、网关版每日上限；X4 `delistAdoptedGoesThroughGateway` 改为「采纳后进收件箱 PENDING、批准后下架」（用户 2026-11-20/21 批准，唯一改动的断言）；其他现有断言不改；dev 打开 agent.gateway 走查后恢复 |
| N3 第一批读工具与日报（已完成，PR #138） | 订单、商品、库存、工单、报表的只读工具（返回前脱敏）；每日经营摘要邮件 | N2 | AI 自动化页「护栏」 | 工具返回里无姓名、联系方式、完整地址（断言）；日报里的数字与报表接口一致；AI 不可用时日报只含数字 |

## 波次 4：业务子系统

展开的任务卡见 `docs/plans/platform-spi-wave4.md`（2026-11-19）；与下表写法不一致之处以该文件为准。

| 任务 | 内容 | 前置 | 规格 | 验收 |
|---|---|---|---|---|
| S5 CJ 接入包（已完成，PR #109） | `plugins/shop-plugin-supply-cj`：令牌、限流与积分预算、各端口、下单断点续传、状态映射、Webhook 验签；本地模拟服务 `cj-mock` | S4；CJ 沙箱账号 | 供应链页「CJ 适配器实现要点」 | 通过 TCK；对 `cj-mock` 跑通下单、付款、发货、拆单、运单号替换、缺货拒单；拿到沙箱账号后在沙箱复演并记录结果 |
| S9 索赔与资金对账（已完成，PR #153；契约 1.1 `WALLET_STATEMENT` 2026-11-22 补做，PR #157） | 索赔提交与跟踪、余额流水对账、水位告警 | S5、S7 | 供应链页「售后索赔」「对账」 | 对账差异生成工单（测试造一笔差异）；余额低于水位触发告警 |
| S10 供应商下架 / 成本暂停联动 offer（已完成，PR #134） | 总控 2026-11-21 决定补 G4 发现的空缺（platform-spi #755）：商品订阅 `SupplierProductDelisted` 与 `SupplierCostChanged(paused)`，没有其他可售来源的 offer 下架（原因码 SUPPLIER_DELISTED / SUPPLIER_COST_PAUSED），供应链同一事务里停掉该货源（虚拟仓清零、成本暂停绑定）；成本暂停开 COST_PAUSED 运营工单（成本变化与建议价）；恢复不自动上架；按 eventId 幂等；开关 `supply.offer-sync`（默认关，dev 打开） | S6、S8、G4 | 供应链页「库存与成本同步」；商品页「上下架」 | 集成测试：下架后 offer 下架且买家不能下单；成本暂停后下架并有运营待办；有其他仓库存时不下架；重复事件不重复处理；现有断言不改；dev 用 cj-mock 触发下架与涨价核对 |
| S11 直发退回供应商与退货成本冲回（已完成，PR yangdy-buji/shopping#170） | 用户 2026-11-24 要求补 #382、#903① 遗留：直发包裹轨迹报退回即登记退款、不回补库存、建索赔草稿；可售退货按采购货款单价计价并冲 DROPSHIP_COGS（platform-spi #921–#926） | S6、S7、S9 | 供应链页 S6 / 售后索赔；资金与结算 S7 | `DropshipFulfillmentIntegrationTest` Order 11–13；试算平衡；dev 核对 |
| X1 热度来源（已完成，PR #106） | `spi/shop-spi-trend`、TCK、四个来源包（网页搜索、YouTube、站内、人工导入）；站内来源读分析模块的帖子效果与归因订单 | N1、K1 | 选品页「热度来源 SPI」；评审页 A5 | 各包通过 TCK；来源不可用时当日流水线继续跑其余来源 |
| X2 流水线与综合分（已完成，PR #111） | 新模块 `modules/selection`：采集、归一聚类、货源匹配、测算、综合分、AI 分析报告 | X1、S4 | 选品页「架构与流程」「综合分模型」「AI 分析」 | 毛利由代码计算且有单测覆盖每个成本项；硬过滤命中的候选不进推荐；用固定输入跑流水线，输出可重复（AI 用桩） |
| X3 推荐页与一键上架（已完成，PR #116） | 后台「今日推荐」与详情；一键上架做成可续传流程，各步调用供应链、发品、价格、库存的 api | X2、N2 | 选品页「人工确认与一键上架」；评审页 A3、B12 | 一键上架在任一步失败后重进，最终只生成一个商品与一条绑定（测试逐步注入失败）；上架动作经动作网关，级别为 L1 |
| X4 上架后复盘（已完成，PR #127） | 第 7、14、30 天复盘卡片；采纳率与命中率；复盘结论联动引流 | X3、K3 | 选品页「上架后复盘」；评审页 A4、A6 | 复盘指标来自分析模块与账本的接口（不直接查库）；结论为「加推」时生成一条帖子草稿 |
| G1 素材库与内容检查（已完成，PR #104） | 在 `modules/agent` 里做：公共素材库（来源与授权范围）、内容红线检查器、提示词注册；供应链入库时登记图片授权 | N1 | 引流页「AI 内容生成」；评审页 A8 | 含禁用词的文案被拦下并说明原因；未授权用于社媒的图片不能被帖子引用 |
| G1b 素材外部图片转存（已完成，PR #118） | 总控在 G3 前单开的小卡（G1 遗留 #707）：product api `ImageIngestApi` 按地址安全抓取并转存（复用 SafeImageFetcher）；公开前缀加 `assets/`；agent 素材库异步转存、失败重试、回填对象键宽高 sha256、按 sha256 去重；开关沿用 agent.assets | G1 | 引流页「AI 内容生成」「模块与数据表」；platform-spi #730–#736 | 转存成功（宽高、sha256 落库）、内网地址被拒、重复图片去重、失败后重试成功；dev 素材库条目有对象键 |
| G2 帖子生成、编辑、审核、排期（已完成，PR #120） | 新模块 `modules/growth`：创意与各平台变体、模板出图、编辑器、审核、排期 | G1、K1 | 引流页「AI 内容生成、人工编辑与审核」 | 未审核的帖子不能进入发布队列；每个变体有自己的短链；发布动作经动作网关，级别为 L1 |
| G3 发布（已完成，PR #125） | `spi/shop-spi-publish`、TCK、接入包：聚合服务（按你选定的服务）、Pinterest；配额、幂等、重试、回执、指标拉取 | G2；聚合服务选定 | 引流页「发布 SPI 与排期发布」 | 通过 TCK；同一变体重复发布只产生一条帖子；达到每日上限后不再发布；内容被平台拒绝时不重试并通知 |
| G4 联动与效果（已完成，PR #133） | link-in-bio 页；商品不可售时暂停排期帖；帖子效果报表；渠道券码 | G3 | 评审页 A6、A7、B13 | 商品下架后其排期帖状态变为暂停；报表能按帖子看到点击、订单、销售额 |
| AI1 第一批动作接入（L1）（已完成，PR #145、#148；动作 21 `supply.claim.submit` 2026-11-22 补接，PR #157） | 按 AI 自动化页的地图，把起始为 L1 的动作逐个接入动作网关；内部类（分类、分析、巡检）直接 L2；主动巡检 | N3 | AI 自动化页「全链路自动化地图」 | 每个动作有动作编码、限额定义、回滚方式、一组评测样例；收件箱能批量批准；巡检结果进入收件箱 |

## 波次 5：渠道迁移与放权

渠道迁移的统一做法：契约移到 `spi/shop-spi-<能力>`（补描述与能力声明）；实现移到 `plugins/shop-plugin-<能力>-<code>`，SDK 依赖随之移出平台；调用点改为经 `SpiInvoker`；删除手写的熔断包装类；本地模拟服务照旧可用。

| 任务 | 内容 | 前置 | 验收 |
|---|---|---|---|
| M1 消息（已完成，PR #79） | `ChannelProvider`（SES、Twilio） | R5 | 通知相关集成测试不改断言通过；平台模块的依赖树里不再有对应 SDK |
| M2 客服工具（已完成，PR #81） | `SupportProvider` | R5 | 同上 |
| M3 物流（已完成，PR #80） | `LogisticsProvider`（EasyPost）与地址校验 | M2 | 履约与逆向演示脚本结果不变；对 `easypost-mock` 的测试通过 |
| M4 税（已完成，PR #75） | `TaxProvider`（Stripe Tax）；备用税率表作为平台默认实现 | M3 | 计价与税的测试不改断言通过；税服务不可用时仍按备用税率收单 |
| M5 支付（R5 合并后立即开工，与 M1–M4 并行）（已完成，PR #67、#71；MC 清理已完成，PR #149） | `PaymentProvider` 拆成收款、退款、拒付、对账、钱包五个端口；Stripe、PayPal 两个接入包；收款账号改为按业务身份配置的连接 | M4；12/11 前合并 | 支付演示脚本全过；对 `paypal-mock` 与 Stripe 测试模式各复演一遍；退款回到原收款提供方与连接（测试）；合并后在 staging 运行一周；原定 staging 期间保留一键切回旧实现的开关、运行无异常后由 MC 删除（2026-11-17 用户决定）；2026-11-21 用户决定 MC 提前，不等 staging 一周，上线前出问题用回退 PR 或热修（见 wave5「总控决定」W5-1） |
| AI2 影子模式与首批 L2 | 对达标动作开影子模式，出对比报告；由你决定升级：跟价、订单状态类回复、商品 Pin、评价自动通过、索赔提交、异常工单重试与换源 | AI1 运行满 30 天 | 每个动作有影子期报告（采纳率、与人工决定的差异）；升级操作有审计；自动降级条件各有一个测试 |
| AI3 限额内的钱与上新 | 小额补偿、物流异常的补发或退款、测款上架、滞销下架、付费推广 | AI2 稳定运行 | 每个动作的限额有测试（单笔、每日、每个买家）；超限转人工 |

## 波次 6：二期规划（只出设计）

| 任务 | 产出 |
|---|---|
| Z1 不停机上传与热重载 | 按 SPI 规范页「生命周期」里的二期规划表展开成设计：包签名、清单下发、多副本一致、灰度、回滚、类加载器泄漏测试方案 |
| Z2 Nacos 配置源 | `BizConfigSource` 的 Nacos 实现设计：命名空间、监听与校验、失败回退、与现有 Parameter Store 的分工 |
| Z3 进程外的包 | 同一契约的远程代理方案：适用条件、协议、超时与重试语义、部署方式 |

## 风险与应对

| 风险 | 影响 | 应对 |
|---|---|---|
| bmf 在 JDK 25 或 Spring 7 下不兼容 | 波次 1 的泳道 B 延误 | P2 最先做；不兼容点记入基线，在 B1 前修复 |
| 上线前改动交易链路 | 引入缺陷 | A 泳道只加列与传递，不加分支；每个任务后跑四套演示脚本；按总览的取舍规则，12/11 前未合并的整项推迟到上线稳定之后 |
| 事件加字段影响已登记未投递的事件 | 反序列化失败 | 新字段允许缺失（按空处理）；A3 的测试含「旧格式事件仍能消费」 |
| 包的类加载问题在生产才暴露 | 运行时找不到类 | R1 的隔离测试跑在真实的包目录结构上；镜像构建后的冒烟测试调用每个包的健康检查 |
| 并行任务改同一文件 | 合并冲突 | 按泳道图派工；事件类与根 `pom.xml` 的改动先合并先得，后者变基 |
| 外部账号未到位（CJ、聚合发布、PostHog） | 对应任务无法验收 | 先对本地模拟服务开发与验收，账号到位后复演；复演前不记为达成 |
| 支付迁移出问题 | 收不到款 | 放在渠道迁移的最后；12/11 前合并，staging 运行一周；保留切回开关 |

## 需要你处理的事项

- **bmf 制品分发**：远程仓库已配好（2026-11-15）。P4 确认仓库匿名可读，GitHub Actions 与镜像构建只需根 pom 的仓库声明，不需要仓库密钥（2026-11-16）。
- **业务身份树**：按本计划执行（2026-11-15 确认）。
- **冻结前的范围**：改动现有链路的工作全部在上线前完成（2026-11-15 确认）。
- **会计**：直发订单按采购单实际成本个别计价是否可行；第三方仓所在州是否构成税务关联。~~阻塞 S7~~ **用户 2026-11-21：按主流电商做法，不等会计**（S7 已按推荐落地，platform-spi #897）；改为上线前复核，改科目只需改常量。
- **律师**：隐私政策里对供应商、分析服务、AI 服务的披露；客服回复是否需标明 AI 生成。阻塞 K2 上生产与 AI2。
- **外部账号**：PostHog 项目（K2）、CJ 沙箱与生产账号（S5）、聚合发布服务选定并开通（G3）、Claude API 的预算上限（N1）。
- **限额初始值**：跟价幅度、毛利底线、小额补偿上限、测款每日个数、付费推广日预算。阻塞 AI2。
- **主工作区的分支**：2026-11-15 时 `~/works/shopping` 主工作区在分支 `feat/passport-staff-login` 上。本计划的任务一律在独立 worktree 里做，不动主工作区。
