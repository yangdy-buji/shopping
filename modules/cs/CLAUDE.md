# cs — 客服

> 迭代 3 切片 5 实现（站内工单基础、赔付审批与发券、外部客服工具通用适配）。规格以设计文档为准：`docs/design/01-总纲/`；偏差见 `docs/design-changes/iteration-3.md` #120–#137。

## 职责
客服。详见设计分页：13-客服（咨询、投诉与纠纷）。

## 包结构
- `com.yuanyuan.cs.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.cs` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.cs.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 3 切片 0 契约（实现随切片 5）。设计：13-客服 §2–§5；用户决定 #3（通用适配）；`docs/design-changes/iteration-3.md` #19、#20、#30、#32。
- `BuyerCaseApi`（web-buyer）：`createComplaint`、`createInquiry`、`listMyCases`、`caseDetail`、`addReply`、`withdraw`、`rate`、`switchCompensationToManual`、`myCompensations`
- `OpsCaseApi`（web-admin）：工单 `queue` / `detail` / `assign` / `transfer` / `addNote` / `changeStatus` / `resolve` / `reopen`；投诉与举报 `ruleComplaint` / `reviewNotice` / `takedown` / `recordCounterNotice` / `restoreOrUphold`；赔付 `createCompensation` / `approveCompensation`（approverMaxLevel）/ `registerPayout` / `getCompensation` / `listCompensations`；配置 `saveQueue` / `saveSlaPolicy` / `saveApprovalRules`
- `CsSidebarApi`（web-admin）：`lookupForTool`（经 channel-open 验签）、`lookupByCase`——只返回工单上下文；订单 / 物流 / 售后摘要由 web-admin 聚合并脱敏
- `CompensationApi`（售后，二期裁决用）：`createFromArbitration`；`CsCaseInternalApi`（售后）：`openSystemCase`
- `CsIntegrationApi`：`onTicketEvent`（cs 监听 ChannelTicketEvent 后调用，返回工单号）
- 共享 record：`CaseSummaryView`、`CaseDetailView`、`CaseEventView`、`ComplaintView`、`NoticeView`、`CompensationView`、`CreateCompensationCommand`、`CounterNoticeInput`（toString 掩码）
- 枚举：`CaseType`、`CaseChannel`、`RequesterType`、`Priority`、`CaseStatus`、`ComplaintTarget`、`Ruling`、`DispositionType`、`NoticeStage`、`CompensationSource`、`CompensationType`、`CompensationBearer`、`PayoutMethod`、`CompensationStatus`
- `CsError`（CS_）
- 事件（shop-events `events.cs`）：`CaseCreated`、`CaseResolved`、`ComplaintRuled`（`Disposition`）、`CompensationApproved`、`CompensationPaid`
- 订阅（设计）：ChannelTicketEvent（channel-open）、AftersaleStatusChanged（二期 DISPUTE_LINK）、ShipmentDelayed（服务承诺赔付，一期关闭）
- 切片 5 追加：`BuyerCaseApi.contactToken`（买家令牌，#127）、`OpsCaseApi.linkOrder` / `listApprovalRules`（#128）、`CsError.CS_FEATURE_UNAVAILABLE`（#121）、事件 `CaseReplied`（#125）

## 实现（迭代 3 切片 5）
- `domain`：`CaseTransitions`（§2 迁移表，不放宽；`pathTo` 供撤回 / 外部关闭走合法路径）、`CaseActionPolicy`（详情 actions 与写操作校验共用：坐席 ASSIGN / TRANSFER / NOTE / REPLY / WAIT_* / RESOLVE / CLOSE / REOPEN / COMPENSATE / LINK_ORDER，买家 REPLY / WITHDRAW / RATE，结案后 7 天窗口）、`CompensationOrder`（审批人规则、第 1 级自批、第 3 级双人复核、发券 / 打款 / 改人工打款）、`ApprovalPolicy`（阈值含边界、30 天安抚累计 > $100 升一级）、`BuyerToken`（HMAC 令牌）
- `application`：`CaseService`（建单 INSERT IGNORE 按 request_id 幂等、时间线、处理时限基础字段、结案 / 重开 / 撤回 / 评价、CaseCreated / CaseReplied / CaseResolved）、`CompensationService`（uk_source 幂等建单、审批、同事务调营销 issueCompensationCoupon、CompensationApproved / CompensationPaid 每单一次）、`BuyerCaseService` / `OpsCaseService` / `CsInternalService`（openSystemCase、createFromArbitration）/ `CsIntegrationService`（onTicketEvent、侧栏上下文，事务提交后 updateTicketFields 回写工单号）、`TicketEventListener`（ChannelTicketEvent，eventId 去重）、`CaseAutoCloseJob`（worker，`cs.case-auto-close`）
- 投诉判定、举报与侵权通知见下文“迭代 5 切片 5D”；CaseSlaJob 超时升级与自动分派属削减线 4

## 测试
- 单测：`domain/CaseStateTest`（迁移表、SLA 暂停、合法路径、动作与窗口）、`domain/CompensationRulesTest`（阈值边界 20.00 / 20.01 / 200.00 / 200.01、30 天升级、审批人规则、改人工打款、买家令牌）、`application/CsApplicationTest`（赔付建单校验、改人工打款拒绝分支、自动关单任务）
- 集成：app 的 `CsFlowIntegrationTest`

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、trade、fulfillment、user、product、promotion、channel-open（外部客服工具，设计变更 C2）。实际调用：交易 BuyerOrderApi（订单归属、最近订单）、营销 PromotionAdminApi（issueCompensationCoupon / voidCoupon / listCoupons）、channel-open SupportToolApi。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: cs）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）

## 全面 review（2026-11-02，分支 refactor/review-reverse）
- 拆分：`CaseService` 保留建单、坐席操作、结案 / 重开、迁移与时间线；`RequesterCaseService`（买家 / 外部工具回复、撤回、评价、外部关闭结案、坐席外部回复、自动关单）、`CaseQueries`（我的工单、统一队列）
- 枚举：`domain.CaseVisibility`（时间线可见范围）、`domain.ResolutionCode`（结案码）；库里仍存枚举名

## review 跟进 D（2026-11-02，变更 iteration-4 #205）
- `CompensationService.findCoupon` 按 PageQuery 上限 100 翻页，扫描范围仍为 2000 张

## 提示文案 I18N 第二阶段 · Y 组（变更 iteration-4 #270、#271）
- 错误文案改为 `MessageText.variant`；`CsSupport.invalid(field, MessageText)`；测试 `application/CsSupportMessageTest`、`application/CsMessageTextTest`

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #386）
- `CsTodoCounts`（common `TodoCountApi`）：CASE_UNASSIGNED、CASE_SLA_BREACHING（2 小时内到时限，含已超时）、COMPENSATION_PENDING_APPROVAL
## 一期收尾切片 U（变更 iteration-4 #304、#306、#308、#310）
- 依赖追加 notification（游客受理回执 sendNow），以上“依赖的模块”其余不变
- `GuestContactApi`（submit：GUEST 工单 + cs_contact 密文 + 不含正文的回执；revealContact）→ `application/GuestContactService`、`GuestContacts`（cs_contact 读写，密文读取用 JdbcClient）
- 外部客服工具：没有买家令牌时按邮箱哈希经 user `BuyerLookupApi` 识别买家；未识别的 GUEST 工单写 cs_contact
- 隐私：`application/CsPrivacyHandler` 消费 PrivacyRequestCreated（EXPORT 统计；DELETE 匿名化买家与同邮箱哈希站外工单、删 cs_contact、提交后通知外部工具删会话；法律保留跳过）经 `PrivacyTaskApi.reportTask` 回执
- 定时任务 `cs.retention-anonymize`（worker，每日：结案 2 年的工单匿名化）
- 测试：app `PrivacyRightsIntegrationTest`（游客表单、注销匿名化、留存任务）

## 迭代 5 切片 5D 投诉与举报（变更 iteration-5 #80–#99）
- 表 complaint、report_notice（V202612223701，另补 REPORT / IP_NOTICE 队列与时限）；依赖的模块不变（实际追加调用 product `CatalogAdminApi.banOffers / unbanOffers`）
- api：`BuyerCaseApi.createComplaint` 实现；`OpsCaseApi.ruleComplaint` / `reviewNotice` / `takedown` / `recordCounterNotice` / `restoreOrUphold` 实现，追加 `markRightsHolderAction`、`revealCounterContact`（`CounterContactView`）、`releaseLegalHold`；新增 `ReportNoticeApi.submit`（公开举报与侵权通知）；`CounterNoticeInput` 追加 §512(g)(3) 要素；`NoticeView` / `ComplaintView` 扩展；`GuestContactApi.ContactView` 追加 phone / address；`CsError` 删除 CS_FEATURE_UNAVAILABLE，追加 CS_RESTORE_NOT_DUE / CS_RESTORE_BLOCKED / CS_TAKEDOWN_FAILED
- `domain/ComplaintRules`（原因、优先级、RULE 动作、处置组合、结案码）、`domain/NoticeRules`（阶段迁移、通知动作与恢复阻断、§512 要素、工作日等待期）——详情 actions 与写操作共用；`ResolutionCode` 追加 TAKEN_DOWN、RESTORED
- `application/ComplaintService`（建单查重、证据键前缀 cs/complaint/{买家}/、判定：赔付 → 下架 → 裁决 → ComplaintRuled → 结案）（判定后结案经 `CaseService.resolveVia`：工单还没有处理人时把判定人记为处理人，通知处置同样，变更 5-#795）、`NoticeService`（实现 ReportNoticeApi；判定、下架只记本通知封禁成功的 offer、反通知联系方式密文、恢复只解封这些、站外请求方邮件 sendNow）、`NoticeRestoreDueJob`（worker，`cs.notice-restore-due`，每日提醒一次，不自动恢复）
- `CaseService`：`OpenSpec.offerId`、`legalHold`（IP_NOTICE 自动保留）、`resolveVia`（经合法中间状态结案）；`CompensationService`：COMPLAINT_RULING 须 sourceNo = caseNo；`CsTodoCounts` 追加 COMPLAINT_PENDING_RULING、NOTICE_PENDING_REVIEW、NOTICE_RESTORE_DUE；`CsPrivacyHandler.anonymizeCase` 覆盖 complaint / report_notice
- 测试：`domain/ComplaintAndNoticeRulesTest`；app `ComplaintReportIntegrationTest`

## 波次 1 遗留修复 W1F（变更 iteration-5 #185）
- `CsPrivacyHandler.anonymizeCase`（删除请求与 2 年留存共用）事务提交后删除投诉证据对象（ObjectStorage.delete，只删 cs/complaint/ 前缀，失败只记日志）；法律保留的工单不动

## 功能收尾 C（变更 iteration-5 #362–#365）
- `domain/BusinessCalendar`、`domain/SlaRules`；`application/CaseSla`（策略、截止、暂停恢复）、`CaseSlaService`（升级、分派，实现 `api/CsSettingsApi`）、`CaseSlaJob`（cs.case-sla）、`CaseAutoAssignListener`；事件 CaseSlaEscalated；表 cs_queue_member，cs_case.sla_escalated_at；待办 CASE_ESCALATED；sys_config cs.sla.holidays、cs.sla.re-escalate-minutes。上文“CaseSlaJob 属削减线 4”不再成立
- 测试 `domain/SlaRulesTest`；app `TagsRulesSlaIntegrationTest`

## 小功能收尾 F2（变更 iteration-5 #491–#493）
- 表 cs_agent_presence、cs_queue_member.skills（V202612225702）；sys_config cs.assign.require-online、cs.assign.online-window-minutes、cs.sla.peak（V202612225703）
- `SlaRules.eligible`（在线且有技能 → 在线任意 → 没有）、`SlaRules.peakMinutes`；`CaseSla.peakAdjusted`；`CsSettingsApi.heartbeat` / `setPresence` / `saveMemberSkills`
- **没人在线不分派**：工单留在队列，`cs.case-sla` 任务的 assignPending 在有人上线后接手
- 测试 `domain/SlaAssignRulesTest`、`application/CaseSlaPeakTest`；app `TagsRulesSlaIntegrationTest` Order 22、23

## 一期剩余功能 G（变更 iteration-5 #551）
- `GuestContactApi.reply`：游客工单系统内回复（时间线 REQUESTER 可见 + CS_GUEST_REPLY 发到 cs_contact 地址；requestId 幂等，表 cs_guest_reply，V202612225806）；在事务外调用以拿到发送结果

## 平台 SPI 计划 A6（2026-11-17，变更 platform-spi #50–#54）
- 表 `cs_case.biz_code`（V202612229060）：关联订单的业务身份；没有关联订单的工单为空串。`CaseService.bizCodeOf(orderNo, parentOrderNo)` 经交易 `OrderBizCodeQueryApi` 查（子单优先），`open` 建单与 `linkOrder`（优先用订单详情的 bizCode）写入，`updateGuarded` 一并写
- 7 个客服事件末尾加 `bizCode`（取工单行；赔付事件有订单号按订单查，否则取工单），原签名构造器已在 A7 删除
- 回填：`application/CaseBizCodeBackfillJob`（worker，`cs.biz-code-backfill`，启动 1 分钟后一次、之后每天，可手动执行）只扫关联了订单的空串工单，不动 version 与 updated_at
- 测试：app `SettlementCsBizCodeIntegrationTest`；`CsApplicationTest` 构造参数加交易查询替身
