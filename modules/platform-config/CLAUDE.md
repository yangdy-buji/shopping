# platform-config — 平台配置

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
平台配置。详见设计分页：专题“模型扩展与打标”；工程与交付规范 §4、§8。

## 包结构
- `com.yuanyuan.config.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.config` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.config.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `ConfigAdminApi`（调用方：web-admin，一期收尾切片 F，变更 iteration-4 #396）：`listConfigs`、`listFlags`、`updateConfig`、`updateFlag`。只改已登记的键；sys_config 按 value_type 校验（`domain/ConfigValues`）；开关规则须能解析为 `FlagRule`（未知字段拒绝）；条件更新 WHERE version（0 行 → CONFIG_VERSION_CONFLICT）；事务提交后清空本实例快照并经 common 的 `LocalCacheInvalidation` 广播（主题 `sys-config` / `feature-flag`，负载不带内容），其他实例收到即重载，广播丢失时 ≤ 30 秒；敏感键（secret / password / token / api-key）值掩码。审计由 web-admin 与修改同一事务记录（本模块不依赖用户模块）
- `ConfigError`（CONFIG_）：CONFIG_KEY_NOT_FOUND、CONFIG_VALUE_INVALID（变体 CONFIG_VALUE_INVALID.*）、CONFIG_VERSION_CONFLICT
- 实现：`application/DbSysConfig`、`DbFeatureFlags`（common 的 SysConfig / FeatureFlags，30 秒快照）、`ConfigAdminService`
- 测试：`domain/ConfigValuesTest`、`application/DbConfigTest`；app `AccountFlowIntegrationTest#staffLoginRequiresTotpAndPermissionsAreEnforced`（后台参数与开关）

## 依赖的模块
按总纲 §3“模块间 api 调用矩阵”。

## 归属的表
登记在 `db/table-owners.yml`（module: config）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）

## 切片 U3（定时任务，变更 iteration-5 #240–#242）
- `JobOpsApi`（调用方：web-admin、shop-app 的 worker）：大盘 listJobs、运行记录 listRuns、登记手动执行 requestRun（锁任务行，只允许一个排队或执行中）；worker 侧 register、recordFinished（独立事务）、pendingRuns、claimRun、finishRun、expireStaleRuns、purgeRuns
- 表 job_status、job_run（V202612224701）；错误码 CONFIG_JOB_NOT_FOUND / MANUAL_FORBIDDEN / RUN_CONFLICT
- 测试：app `AdminContentOpsIntegrationTest`（表上状态流转）、`app/ops/ManualJobRunnerTest`（worker 侧）

## 功能收尾 C（变更 iteration-5 #350、#375）
- `ExtDefinitionAdminApi`、`ExtDefinitionQueryApi`（30 秒快照）、`ExtDefinitionView`、`ExtValues`（值校验）；`domain/ExtDefinitionRules`；表 ext_definition、ext_capability_bit；事件 ExtDefinitionChanged
- 测试 `domain/ExtDefinitionRulesTest`；app `TagsRulesSlaIntegrationTest`

## 一期剩余功能 G（变更 iteration-5 #524、#532、#545）
- `application/TermsVersionListener`：CmsPagePublished(terms) 生效时把 site.legal.terms-version 改为生效日（只前进）
- job_status 追加 processed_today、last_processed、items_failed_today（V202612225805）；`JobOpsApi.JobFinished` 追加处理量（6 参构造器保留）；`JobStatusView` 追加三项
- 待办 `application/JobTodoCounts`：JOB_FAILING；错误码 CONFIG_JOB_REPLAY_UNSUPPORTED

## 平台 SPI 计划 A2（业务身份，变更 platform-spi #4–#8）
- `BizIdentityApi`（调用方：交易 A3 起、web-admin）：`resolve(sellerId, fulfillmentType, shipNodeType)` 返回 shop-spi-base 的 `BizIdentity`；`exists(code)`（不论状态）；`list()`（`BizIdentityView`，根在前）。30 秒快照
- 规则 `domain/BizIdentityRules`：商家段 1 → self、其余 s<id>；VOUCHER → voucher、CREDENTIAL → credential、`ShipNodeType.SUPPLIER` → dropship（券与凭证优先，上门服务不加段）；站点与模式固定 vsmall.2c；未登记逐级回落；命中 DISABLED 抛 CONFIG_BIZ_IDENTITY_DISABLED，不越级
- `ShipNodeType`（api）：SELF_OPERATED / THIRD_PARTY / SELLER_SITE 与 warehouse.type 同名，SUPPLIER 预留给供应链 S1
- 表 biz_identity（V202612229001，预置 6 个身份）；依赖 shop-spi-base（只依赖 JDK 与 common-core）
- 测试 `domain/BizIdentityRulesTest`、`application/BizIdentityServiceTest`；app `AdminGovernanceHttpIntegrationTest#bizIdentityRegistryIsSeededListedAndResolvable`

## 平台 SPI 计划 R6（变更 platform-spi #272、#276）
- `BizIdentityApi.create` / `setStatus`：父身份由编码推出，须已登记且启用；有启用中的子身份不能停用、父身份停用时不能启用；条件更新 WHERE version；提交后清本实例快照。错误码 CONFIG_BIZ_IDENTITY_NOT_FOUND / INVALID / EXISTS / ILLEGAL_STATE。规则 `domain/BizIdentityRules.createViolation`、`statusViolation`
- `SpiPackageStateApi`（`application/SpiPackageStateService`）：SPI 包停用清单 sys_config `spi.packages.disabled`（V202612229305），`setDisabled` 条件更新、提交后清本实例 sys_config 快照。该键是 `ConfigAdminService.RESERVED_KEYS`：参数页不列出、`updateConfig` 报 CONFIG_KEY_NOT_FOUND
- 测试 `domain/BizIdentityRulesTest#createAndStatusChangesFollowTheTree`；app `spi/SpiAdminHttpIntegrationTest`

## 中国站 C0-1（变更 cn-#3）
- `BizIdentityRules.siteAndMode()`（原常量 `SITE_AND_MODE`）读 `SiteIdentity.code()`；`BizIdentityApi.forExtensions` 商家未知时回落站点身份

## 会员标与测试标（变更 iteration-5 #1056，专题“模型扩展与打标”末节）
- 定义加 `audienceTag`（受众）与适用实体 USER；`api/ExtAudience` 是能不能看、能不能买的唯一判定，也提供 `isTest`；预置 `plat.test` 不能废弃
- 测试 `api/ExtAudienceTest`、`domain/ExtDefinitionRulesTest`

## 有专用页面的键（变更 cn-#126）
- `ConfigAdminApi.LOGISTICS_PROVIDER`（当前物流提供方）在 `RESERVED_KEYS`：参数页不列出、`updateConfig` 拒绝；经 `dedicatedConfig` / `updateDedicatedConfig` 读写，取值由专用页面的接口先校验
