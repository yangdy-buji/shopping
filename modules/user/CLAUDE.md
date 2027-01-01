# user — 用户（含风控与审计）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
用户（含风控与审计）。详见设计分页：01-用户、商家与权限。

## 包结构
- `com.yuanyuan.user.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.user` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.user.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `AuthApi`：邮箱验证码（发送 / 校验即登录或注册）、社交登录（身份已由 web-buyer 按 OIDC 校验）与同邮箱绑定确认、设备登录记录（新设备提醒、会话列表、远程登出、“不是我”链接）、员工登录（Argon2id + 强制 TOTP，首次绑定）与改密
- `InviteOnlyApi`（cn-#108）：邀约内测——`canOrder(userId)` 供交易判定下单，`notice()` 供站点公告；注册侧由 `application/InviteOnlyGate` 在 `UserAccounts` 兜底
- `BuyerApi`：买家资料、地址簿（最多 20 个，条件更新）、`addressForOrder`（交易写快照）、可选的地图位置（GCJ-02，中国站，保存时不带即清除，cn-#170）、`verifyAddress`（经 channel-logistics，渠道不可用时降级为提示核对）
- `AdminAccountApi`：员工账号、角色、权限点目录（`Permissions`，随代码发布、启动时同步）；停用与改角色立即清除其会话
- `StaffDirectoryApi`（变更 5-#785）：Passport 主体与本地影子账号的目录——`resolveForLogin(sub, email, name)`、`applyMember`、`findBySubject`；邮箱冲突抛 `USER_STAFF_SUBJECT_CONFLICT`，应急账号永不关联
- `PassportApi`：调用 Passport 服务接口（client_credentials 令牌缓存；目录登记、成员读取与单成员读取、外部 ID 回写、导入与激活）；失败抛 `PassportCallException`，日志不含令牌与密钥
- `StaffSessionQuery`：按会话号复核员工会话（只读、不续期），供请求线程之外的长连接用（B2B 坐席台 SSE）
- `StaffSessionRevoker`：先写删会话标记再删员工全部会话，供安全事件、对账、停用调用
- `StaffAuthProperties`（`shop.auth.staff.mode` = `LOCAL` / `PASSPORT`、`shop.auth.break-glass.*`）与 `PassportProperties`（`shop.passport.*`）：均在 api 包，user 与 web-admin 共读。切换步骤见 `docs/runbook/passport-staff-login.md`
- `AuditApi`：敏感操作审计（operation_log，只追加，按 requestId 幂等）
- `OpenApiKeyApi`（open-auth 一期：商家 API Key）：`create` / `revoke` / `rotate`（新旧并存 overlap）/ `list` / `authenticate`（web-open 调用）。Key 格式 `yy_live_<8 位>_<43 位>`，库里只存前缀与 HMAC-SHA256（`shop.security.hmac-key`），明文只在创建与轮换时返回一次；过期读时判定并置 EXPIRED，last_used_at 每分钟最多写一次；创建 / 吊销 / 轮换记审计（open:key:*）。放在 `user.api` 而非设计的 `user.api.open`（Modulith 命名接口不覆盖子包）
- 权限点新增 `open:manage`（发品协议 API Key，敏感）；迭代 2 切片 1 新增 `inventory:warehouse`（仓库与选仓规则）、`fulfillment:setting`（物流与发货设置）
- 权限点新增 `open:manage`（发品协议 API Key，敏感）
- `RiskApi`（迭代 2 最小风控，设计变更 iteration-2 #28、#70–#74）：`assess`（黑名单命中 → BLOCK；否则按场景规则在 Redis 固定窗口计频，超阈值 → CHALLENGE / BLOCK；requestId 幂等不重复计数；限时 `assess.timeout-ms` 默认 150ms，超时或故障按 ALLOW 降级、原因码 RISK_DEGRADED 并告警；判定以独立事务写 risk_decision）、`identityKeys`（HMAC，与同类黑名单 value_hash 相同）、`isBlocked`、`refundRisk`（迭代 2 恒 LOW）、`verifyChallenge`（迭代 2 恒 false）。attributes 键常量 `ATTR_PAYMENT_TYPE` / `ATTR_PAYMENT_HASH` / `ATTR_LOW_STOCK`
  - 迭代 2 处置口径（#72）：CHALLENGE 时 challengeProvider 为 null，调用方按“稍后再试”拒绝（RISK_CHALLENGE_REQUIRED，429），不得放行；BLOCK → RISK_BLOCKED（403）。用户模块自身由 `RiskGate` 处理 SEND_OTP（OtpService，替代迭代 1 的 IP 限流）与 SIGN_UP（验证码注册在消费验证码前、社交注册在建号前）。`RiskAssessment.retryAfterSeconds` = 触发的频率窗口剩余秒数（取最长），RiskGate 据此返回 retryAfterSeconds 与“请 N 分钟后再试”文案；重放判定没有该值时沿用 60 秒与“稍后再试”（UAT E22，变更 iteration-5 #754）
- `RiskAdminApi`（web-admin 调用，权限 `risk:manage`）：黑名单增删查（INSERT IGNORE 先建行，已移除的重新激活）、阈值（risk_config，键 `velocity.{scene}`（窗口 1m / 10m / 1h / 24h；`B2B_INQUIRY` 默认 IP 10 分钟 5 次、24 小时 20 次，邮箱 24 小时 10 次）、`assess.timeout-ms`，本地缓存 30 秒）、判定记录；写操作与审计同事务（risk:block:add / remove、risk:config:update）
- 定时任务：`RiskDecisionPurgeJob`（worker，risk.purge-decisions，每日删 90 天前的判定记录）
- 实现 notification 的 `RecipientResolver`（`application/UserRecipientResolver`，迭代 2 切片 4）：买家未注销返回账号邮箱，员工 ACTIVE 返回登录邮箱；phone 为空、locale en-US
- 事件（shop-events `events.user`）：`UserRegistered`
- `CustomerLifecycleApi`（迭代 3 切片 2 最小实现，变更 iteration-3 #67）：`application/CustomerLifecycleService` 订阅 OrderPaid，customer_lifecycle 单条 upsert 转 ACTIVE、首单时间取较早者、已付单数只增不减；get / batchGet 无记录按 NEW；沉睡扫描与 CustomerLifecycleChanged 推后
- 授权迁移 V202612084203：自营运营追加 promotion:manage、promotion:issue

关键规则：验证码明文只出现在邮件中，库中存 HMAC；验证码校验不在外层事务内（失败计次必须落库）；登录态是服务端会话（会话在接口模块建立，本模块只记录 auth_session 并按 Spring Session 主体索引删除会话）。
风控规则：黑名单与身份键一律经 `domain/RiskValues` 规范化后取 HMAC（写入与判定同一套，ADDRESS 复用 AddressNormalizer）；库中不存原值，展示用脱敏值。
设计变更：iteration-1 #2（服务端会话）、#3（员工统一 admin_account）、#4（地址校验经物流渠道）、#5（OIDC 在 web-buyer）；iteration-2 #70–#74（风控）。
- 迭代 3 切片 0 契约：权限点追加 promotion:manage、promotion:issue、aftersale:inspect、aftersale:force_refund、cs:compensation、cs:compensation:approve、cs:compensation:payout、cs:complaint、fulfillment:risk_review（`docs/design-changes/iteration-3.md` #33，待用户确认）；`CustomerLifecycleApi`（get / batchGet，`CustomerStage`）只定义契约，实现归属待定（#29）；售后经 `RiskApi.refundRisk` 调用（#18）

- 迭代 3 切片 3：退款风险与滥用名单 `application/RefundRiskService`（表 refund_risk、refund_risk_event；监听 OrderPaid、AftersaleCreated(NOT_RECEIVED)、AftersaleRefunded、AftersaleStatusChanged(inspectResult = MISMATCH)；阈值 sys_config risk.refund.*）；RiskApi.refundRisk 读时判定；RiskAdminApi 追加 refundRisk / setRefundAbuse（审计 risk:refund-abuse:update）；授权迁移 V202612084302（aftersale:handle / aftersale:inspect 给自营运营、仓库、客服），变更 iteration-3 #85
- 迭代 4 切片 4 隐私（变更 iteration-4 #81、#84、#85）：`ConsentApi`（`record` 追加 consent_record 并 upsert consent_state，状态与文案版本不变时不追加；`current`；`mergeVisitor` 逐用途取更严格）与 `PrivacyRequestApi`（`submit`：游客只能 OPT_OUT_SALE（按访客 id，立即写 SALE_SHARING / ADVERTISING = DENIED 并完成，带 Sec-GPC 时来源 GPC），访问 / 导出 / 更正 / 删除须登录（登录态自动验证 VERIFIED → IN_PROGRESS，due_at = 收到 + 45 天），requestId 幂等（INSERT IGNORE），登录买家发 PRIVACY_REQUEST_RECEIVED 回执；`listMine`）。实现 `application/ConsentService`、`PrivacyRequestService`，规则 `domain/PrivacyRules`；表 privacy_request（迁移 V202612214002）。派发、回执、管理后台处理待排期

## 测试
- 单测：`application/AdminCredentialsTest`（员工登录 / 改密只做按列条件更新，比对期间停用或重置凭证时失败，2026-11-02）、`application/OtpServiceTest`（验证码先原子占用一次尝试再比对）、`domain/PrivacyRulesTest`（合并取严、访客 id / 文案版本 / 州码校验、45 天与洛杉矶日期）、`domain/RiskValuesTest`（各类型规范化、地址与地址簿哈希一致、掩码）、`domain/VelocityRulesTest`、`application/RiskUnitTest`（阈值缓存与校验、RiskGate 处置口径）
- 集成：app 的 `AccountFlowIntegrationTest#privacyChoicesConsentGpcAndRightsRequests`（同意留证、GPC、隐私请求）；`RiskIntegrationTest`；生命周期见 `PromotionIntegrationTest#newBuyerCouponFollowsLifecycle`

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、notification（sendNow 发验证码与账户安全提醒；实现 notification 的 `RecipientResolver`）、inventory（只读 `ShippingZoneQueryApi.stateOfZip`，地址簿 ZIP 与州一致性，iteration-5 #732）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: user）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）。唯一例外：Passport（内部身份提供方）由 `application/PassportServiceClient` 直接调用（变更 5-#785）

## 迭代 4 切片 2
- 权限点追加 `payment:dispute`（拒付跟进，敏感）、`payment:dispute:accept`（接受拒付复核，敏感）；迁移 V202612215004 授给预置财务角色（变更 iteration-4 #42）

## 迭代 4 上线前收尾 A（变更 iteration-4 #122）
- 退款率口径：AftersaleRefunded 的 `shippedBeforeRefund = false`（发货前取消：冷静期 / 申请取消、EFW、FTC 超期）记 refund_risk_event kind = CANCEL，不进分子并从分母实付中扣除；只统计发货后的退款。回归见 app `AftersaleFlowIntegrationTest#cancellationBeforeShipmentDoesNotCountTowardsRefundRate`

## 迭代 4 上线前收尾 B（拒付风控打标，变更 iteration-4 #133）
- `application/ChargebackRiskService` 订阅 DisputeOpened / EarlyFraudWarningReceived（带 userId 时）写 chargeback_risk_event（V202612217402）；`RiskService.evaluate` 在 CONFIRM_PAYMENT 且有买家 id 时按 `domain/ChargebackRiskRules` 读时计分（每父单取最重：拒付 60、预警 35，封顶 100；≥ 75 BLOCK、≥ 65 CHALLENGE），原因码 CHARGEBACK_HISTORY；参数 sys_config risk.chargeback.*（dispute-weight、efw-weight、window-days、challenge-score、block-score）
- 测试 `domain/ChargebackRiskRulesTest`；app `RiskIntegrationTest#chargebackHistoryRaisesPaymentRisk`

## 2026-11-02 core 组 review
- 员工账号写库不再整行 `updateById`：登录（last_login_at，以 ACTIVE 为条件）、绑定 TOTP（mfa_secret_enc IS NULL 且 ACTIVE）、改密（以读到的旧哈希为条件）、停用 / 启用 / 重置凭证都用 UpdateWrapper 只写相关列并 version + 1
- 验证码校验：`UPDATE … attempts = attempts + 1 WHERE attempts < max_attempts` 占用一次后再比对，成功消费时退回该次计次（attempts 仍为失败次数）
- 状态枚举 `domain/AdminStatus`、`BuyerStatus`、`ApiKeyStatus`（库里存枚举名）
- 远程登出 / 全部登出改为单条条件 UPDATE

## review 跟进 C（2026-11-02，变更 iteration-4 #197）
- 风控计数 `RiskCounters.incrementOnce`：同一 Lua 内先 `SET risk:req:{requestId} NX EX 600`，占到才 INCR，没占到只读计数；同一 requestId 并发判定只计一次
- 测试 app `RiskIntegrationTest#concurrentAssessWithTheSameRequestIdCountsOnce`

## 一期收尾 · 切片 P（变更 iteration-4 #361、#364）
- 权限点追加 payment:read（支付与退款查看）、payment:refund:manage（退款重试与线下退款）、payment:reconcile（渠道对账与差异处置）；迁移 V202612222003 授给预置角色财务

## 一期收尾切片 U（变更 iteration-4 #300–#325）
- 依赖追加 channel-open（人机验证 `HumanVerificationApi`）；本节以上“依赖的模块”中 config、notification、channel-logistics 不变
- 人机验证（#300、#301）：`RiskService.verifyChallenge` 启用时经 channel-open 校验令牌并条件回写 challenge_passed；CHALLENGE 在启用时带 challengeProvider = TURNSTILE；`RiskApi.challengeConfig()`；`RiskGate.require(request, challengeToken)`（SEND_OTP、SIGN_UP 带令牌通过即放行）；`AuthApi.SendOtpCommand` / `VerifyOtpCommand` 追加 challengeToken
- 风控信号（#320–#324，`application/RiskSignals`、`domain/RiskSignalRules`）：未付关单 / 付款失败小时桶计数（OrderCreated 登记父单 → 买家）、一次性邮箱（`resources/risk/disposable-email-domains.txt` + sys_config risk.disposable-domains）、注册时长；只有人机验证启用时才升 CHALLENGE。退款风险按合并身份统计（表 risk_identity_link，判定落库时登记，`RefundRiskService.linkedAccounts`）
- 隐私请求派发（#305–#309、#318、#319）：表 privacy_task、data_inventory（预置清单）、legal_hold；`PrivacyDispatcher`（提交同一事务登记任务、发布 `PrivacyRequestCreated`）、`UserPrivacyHandler`（user + notification 任务；删除执行器 `erase` 供删除请求与注销共用：先发 ACCOUNT_CLOSED 再去标识化）、`PrivacyTaskService`（`PrivacyTaskApi.reportTask`、`LegalHoldApi`；回执先锁请求行，结清判断用锁定读）、`PrivacyAdminService`（`PrivacyAdminApi`：列表、详情、延期、驳回、重派、标记、完成、法律保留、同意查询、数据清单，审计 privacy:*）、`PrivacyMails`、`PrivacyStore`；`PrivacyRequestApi.exportData`（访问 / 导出完成后 30 天内）；退出请求同一主体合并（#303）
- 定时任务（worker）：`user.privacy-due-reminder`（每小时，到期前 7 天提醒运营一次，延期后按新截止再提醒）、`user.privacy-retention`（每日，验证码 / 改邮箱记录 30 天、设备记录、风控合并身份、同意证据、隐私请求）
- 改邮箱（#314、#315）：表 email_change_request；`EmailChangeApi`（start → confirmCurrent → confirmNew → revert），`LoginSessions.revokeOthers`
- `BuyerLookupApi.buyerIdByEmailHash`（#310，`user.email_hash` 生成列）
- 错误码追加 PRIVACY_REQUEST_NOT_FOUND / STATE / ALREADY_EXTENDED / TASKS_PENDING / EXPORT_UNAVAILABLE / HOLD_NOT_FOUND / INPUT_INVALID、AUTH_REAUTH_REQUIRED、USER_CLOSURE_BLOCKED、USER_EMAIL_CHANGE_INVALID、USER_EMAIL_TAKEN
- 迁移：V202612222302（email_hash）、V202612222304（隐私派发）、V202612222306（改邮箱）、V202612222307（合并身份）
- 工作台待办 `application/PrivacyTodoCounts`（TodoCountApi：PRIVACY_REQUEST_DUE_SOON，#326）
- 测试：`domain/PhaseOneUserRulesTest`、`application/RiskUnitTest`（令牌放行）；app `PrivacyRightsIntegrationTest`、`RiskIntegrationTest#signalsOnlyRecordReasonsWhenHumanVerificationIsOff`

## 一期收尾跟进（2026-11-03，变更 iteration-4 #393）
- 合并身份关联类型 `shop.risk.identity-link.types`（缺省 ADDRESS,DEVICE,CARD；compose `RISK_IDENTITY_LINK_TYPES`，dev / staging 为 ADDRESS,DEVICE，因测试卡指纹相同：stripe-mock 如此，Stripe 沙盒里同一张测试卡对同一账号也是同一指纹）；测试 `application/RiskIdentityLinkTypesTest`

## 一期收尾切片 F（2026-11-03，变更 iteration-4 #397–#399）
- 隐私派发：`PrivacyStore.HANDLER_MODULES` 追加 payment（访问 / 导出与删除各一条 PENDING 任务，不再登记 NOT_APPLICABLE；回执由支付处理器经 PrivacyTaskApi）；data_inventory 补登 47 saved_payment_method、48 pay_customer（V202612222402）
- 预置角色 id 8 “运维”：system:config + system:audit（V202612222403）

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- `StepUpApi`（`application/StepUpService`）：查看数字凭证前邮箱验证码（purpose VIEW_CREDENTIAL）→ 10 分钟验证令牌（common-core `SignedTokens`，用途 step-up:VIEW_CREDENTIAL）
- 权限点 fulfillment:voucher:redeem、fulfillment:credential（敏感）、merchant:store；V202612223263 授给自营运营（核销台另授客服）

## 迭代 5 切片 5B 评价（变更 iteration-5 #46、#48）
- 权限点追加 review:moderate（评价审核）、review:reply（评价回复）；`PrivacyStore.HANDLER_MODULES` 追加 product（评价处理器）；data_inventory 补登评价各表（id 270–276）与预置角色授权（V202612223304）

## 迭代 5 切片 5D（变更 iteration-5 #91、#95）
- 权限点追加 `cs:ip_notice`（侵权通知，敏感）；V202612223702：cs:complaint 授给客服（4）与客服主管（7），预置角色“法务”（id 29：cs:case、cs:complaint、cs:ip_notice）；data_inventory 2901 complaint、2902 report_notice

## 波次 1 遗留修复 W1F（变更 iteration-5 #183）
- 权限点追加 inventory:opening-balance（期初库存录入，敏感）；V202612224203 授给预置角色财务（id 5）

## 迭代 6 切片 6B（变更 iteration-5 #150、#151、#162）
- `ConsentService.record` 与注册（`UserAccounts`）发布 `ConsentChanged`；`ConsentApi.canSendMarketing`；`application/UserMarketingConsentGateway` 实现 notification 的 `MarketingConsentGateway`（退订记 WITHDRAWN，来源 FORM / UNSUBSCRIBE_LINK）
- data_inventory 4001 notification_preference（V202612224303）；隐私处理的通知任务条数含偏好

## 迭代 6 切片 6A（变更 iteration-5 #135）
- 权限点 fulfillment:service:provider / dispatch / technician；V202612224405 授自营运营（技师端不进预置角色）并登记 data_inventory 3901–3903（RETAINED）

## 波次 3 切片 U1 买家资产（变更 iteration-5 #200–#213）
- `BuyerAssetApi`（`application/BuyerAssetService`）：收藏（上限 1000）、最近浏览（`domain/BuyerAssetRules`：90 天、200 条、合并规则；未拒绝分析类同意才记录）、到货通知（等待上限 200、90 天、重新订阅复用行）；同步监听 `ConsentChanged`：拒绝分析 → 清空最近浏览，撤回营销邮件 → 取消等待中的到货通知
- `application/StockAlertDispatcher`：监听 StockChanged（stock_alert_wave 防乱序），按订阅顺序分批发布 `StockAlertTriggered`；`StockAlertProductSource`（api，商品模块实现）
- `application/BuyerAssetJobs`（worker）：user.stock-alert-dispatch（每分钟）、user.buyer-asset-retention（每日）
- 隐私：`UserPrivacyHandler` 计数与删除三张表；data_inventory 4501–4503
- 依赖方向不变（notification api：`PreferenceKey.BACK_IN_STOCK_EMAIL`）
- 表 favorite、browse_history、stock_alert、stock_alert_wave（V202612224501）；sys_config user.stock-alert.batch-size（V202612224503）
- 错误码 USER_FAVORITE_LIMIT、USER_STOCK_ALERT_LIMIT、USER_STOCK_ALERT_NOT_AVAILABLE
- 测试 `domain/BuyerAssetRulesTest`；app `BuyerAssetIntegrationTest`

## 波次 3 切片 U2（变更 iteration-5 #236）
- 新权限 `search:ops`（搜索运营），迁移 V202612224602 授予预置“自营运营”（角色 id 2）

## 波次 3 切片 U4（变更 iteration-5 #273、#276）
- 权限点 `listing:skill:release`（敏感，V202612224802 授自营运营）
- `application/OpenApiKeyHousekeeping` + `OpenApiKeyJobs`（worker，user.open-api-key-housekeeping，每日）：到期置 EXPIRED；未使用提醒 OPEN_API_KEY_UNUSED 发给创建人（退到 ops-email），每个闲置期一次（unused_reminded_at）；sys_config open.api-key.idle-reminder-days；`ApiKeys.idle` 与后台列表 `ApiKeyView.idle` 同一判定
- 测试 `application/OpenApiKeyHousekeepingTest`、`domain/ApiKeysTest`

## 波次 2 遗留修复 W2F（变更 iteration-5 #280、#284、#285）
- completion_note 加长到 VARCHAR(4000)（V202612224901）；`PrivacyTaskService.summaryOf` 按整条原因汇总，不出现半句
- `PrivacyStore.HANDLER_MODULES` 追加 fulfillment（完工照片）；data_inventory 3902 改由 fulfillment 处理（V202612224902）；履约的保留原因改由处理器回执

## 验收修复 B（变更 iteration-5 #320–#349）
- `AuthApi.listSocialIdentities` / `unbindSocial`（模板 AUTH_SOCIAL_UNBOUND）；权限点 product:offer:capability（敏感，授自营运营）；`PrivacyStore.HANDLER_MODULES` 追加 trade；data_inventory 改正与补登（V202612225103）；`OpenApiKeyHousekeeping` 发信前查映射（OpenApiKeyIdle）

## 一期剩余功能 G（变更 iteration-5 #525、#530、#547）
- 实现 notification 的 `BuyerDirectory`（`application/UserBuyerDirectory`：未注销、有邮箱，按 id 翻页）
- 权限点 notification:log（V202612225804 授合规、客服主管、运维）
- 审计日志留存：`domain/AuditRetentionPolicy`（1 年 / 7 年 / 未分类按 7 年；`AuditRetentionPolicyTest` 扫源码守护每个 action 已分类）+ `application/AuditRetentionJob`（user.audit-retention，worker，洛杉矶 04:53，法律保留跳过，不可手动）；app `user/application/AuditRetentionIntegrationTest`

## 买家封禁与资料（2026-11-11，变更 iteration-5 #700–#707）
- `BuyerAdminApi`（`application/BuyerAdminService`，web-admin 调用）：`search`（完整邮箱经 email_hash 精确匹配 / 买家 id / 状态，邮箱 `PiiMasker` 掩码）、`get`（含审计 targetType USER 的最近 20 条操作记录）、`ban`（NORMAL / FROZEN → BANNED）、`unban`（BANNED → NORMAL）：条件更新 status + version，0 行 409 `USER_BUYER_STATUS_CONFLICT`；已在目标状态幂等返回、不重复审计；原因必填 ≤ 255（`USER_BAN_REASON_REQUIRED`）；审计 `user:buyer:ban` / `user:buyer:unban` 与状态更新同一事务；**封禁在事务提交后**才 `LoginSessions.revokeAll`（提交前吊销会被并发登录绕过）
- `AuthApi.refreshBuyerSession(userId)`：设计 refresh 的等价物（一期没有刷新令牌）。可登录返回显示名；BANNED / CLOSED / 不存在时 `revokeAll` 并返回空。调用方 web-buyer `auth/BuyerSessionRecheck`
- 登录与会话复核共用 `domain/BuyerStatus.canSignIn`（只有 NORMAL / FROZEN 可登录）；`canBeBanned` / `canBeUnbanned`
- `BuyerApi.updateProfile(userId, UpdateProfileCommand(nickname, avatarUrl))`：`domain/BuyerProfileRules`（去首尾空白、合并空白，1–50 码点，拒绝控制 / 格式 / 分隔 / 私用 / 未分配字符；`USER_PROFILE_INVALID` + variant）；相同不写库；条件更新 version 且未注销；头像（cn-#160）见 `application/BuyerAvatars`：私有前缀直传 → 重新编码 → 公开前缀 `assets/avatar/`，avatarUrl 传上传 key、null 不变、空串清空，换头像与注销时删旧文件；测试 `application/BuyerAvatarsTest`、app `ReviewFlowIntegrationTest#buyerAvatarOverHttp`
- 权限点 `user:ban`（敏感），迁移 V202612226901 授客服主管（7），查看沿用 `user:read`
- 测试：`domain/BuyerProfileAndStatusRulesTest`、`application/BuyerAdminServiceTest`；app `RiskIntegrationTest#bannedBuyerSessionsDieImmediatelyAndUnbanRestoresSignIn`
- 买家封禁 / 解封（UAT E31，变更 iteration-5 #750）：状态不允许 → USER_BUYER_STATUS_CONFLICT；运营提交的版本已旧或条件更新 0 行 → COMMON_CONFLICT（数据已更新，请刷新后重试），后台据此刷新详情

## 结算与浏览体验 C1（变更 iteration-5 #732–#733）
- `BuyerService.validate`（saveAddress 新建 / 编辑与 verifyAddress 共用）：州与 ZIP 格式通过后按 `ShippingZoneQueryApi.stateOfZip` 推导所属州，不一致 → 400 `fields.postalCode` = `user.address.zipStateMismatch`；未知前缀放行；`addressForOrder` 不校验（存量地址下单不拦）
- 测试 `application/BuyerAddressZipStateTest`；app `AccountFlowIntegrationTest`（CA + 10001）

## 员工登录接入 Passport · Task 2（变更 5-#785）
- `api/PassportProperties`（`shop.passport.*`，由 web-admin 移入 user api，web-admin 与 user 共读；新增 `app-key` 默认 shopping；toString 不输出 client_secret）；`application/PassportConfiguration` 在本模块注册 `StaffAuthProperties`、`PassportProperties`
- `domain/PresetRoles`：11 个预设角色（本地 id → Passport 稳定键、名称、权限码），按全部迁移后的 admin_role 预置行整理；app `user/PresetRolesTest` 跑完全部迁移后逐行比对（改授权迁移须同步本类）
- `PassportApi`（`application/PassportServiceClient`）：client_credentials 取令牌（Basic 认证，scope `rbac.catalog rbac.read`，导入与激活 `rbac.import`），按 scope 缓存到过期前 60 秒（expires_in < 120 秒时只缓存一半，缺失不缓存）、401 或 403 insufficient_scope 时丢弃重取一次；响应解析失败抛 `PassportCallException(invalid_response)`；DTO 的 toString 邮箱一律掩码；HTTP 连接与读取超时 5 秒；失败抛 `PassportCallException(status, error)`；日志与异常不含令牌与 client_secret。**例外**：本模块直接调用外部系统（Passport），由实施计划指定，不经 channel 模块
- `application/CatalogRegistration`（web 角色，ApplicationReadyEvent 后虚拟线程执行）：PASSPORT 模式或 `shop.passport.catalog-sync=true` 时登记目录，失败只记 WARN；LOCAL 且未开 catalog-sync 不访问 Passport。请求体 `application/PassportCatalog`：PASSPORT 模式不含 system:account、system:role，不发 admin 预设；版本 = `shop.build.version`+`shop.build.commit`.`<内容摘要 12 位>`（未配构建信息时只用摘要；摘要覆盖权限与预设，模式切换时版本随之变化）
- 测试：`application/PassportCatalogTest`、`application/PassportServiceClientTest`（令牌缓存时长、导入报告与 Passport ImportDtos 的 JSON 往返、邮箱掩码）；app `PassportCatalogIntegrationTest`、`user/PresetRolesTest`

## 员工身份接入 Passport · 影子账号（变更 5-#785，计划 Task 4，规格 §7.3）
- `StaffDirectoryApi`（`application/StaffDirectoryService`）：`resolveForLogin(sub, email, name)` 按 `idp_subject` 找；找不到时同邮箱且 `idp_subject` 为空的本地账号按条件更新关联；同邮箱已有别的 sub 抛 `USER_STAFF_SUBJECT_CONFLICT`（409）并记 ERROR（掩码邮箱、sub 前 8 位），不覆盖；都没有则建影子账号（`password_hash='!passport'`、ACTIVE、不要求改密、无 TOTP）。唯一键冲突（并发首次登录）后重读（库为 READ COMMITTED）。`applyMember` 同步邮箱、姓名、状态（`accountEnabled && ACTIVE` 为 ACTIVE，否则 DISABLED），状态变化记审计 `system:account:sync`（SYSTEM / 0），不删会话（调用方按 `Change.statusChanged` 处理）；`findBySubject`
- 外部 ID 回写 `PassportApi.putExternalId`：事务提交后（无事务时立即）在虚拟线程里发起，失败只记 WARN；`resolveForLogin` 每次都回写，`applyMember` 只在 externalId 不一致时回写
- PASSPORT 模式下 `AdminAccountService` 的 createAccount / assignRoles / saveRole / resetCredentials / disable / enable 抛 `USER_MANAGED_BY_PASSPORT`（409）；`break_glass = 1` 的账号仍可本地重置，重置时经 `BreakGlassPolicy.notifyReset` 给 notify 邮箱发 `BREAK_GLASS_RESET`（每次一个请求号）；`listBreakGlassAccounts` 供后台“员工账号 / 应急账号”一节
- 应急账号（`break_glass = 1`）永不按邮箱关联到 Passport sub：同邮箱登录或同步按 `USER_STAFF_SUBJECT_CONFLICT` 拒绝（`linkSubject` 也带 `break_glass = 0` 条件）；`applyMember` 自开事务，遇死锁 / 锁等待超时整笔重试一次（调用方已在事务中时不重试）
- 迁移 V202612228801：`admin_account.break_glass`、唯一索引 `uk_admin_account_idp_subject`
- 测试：app `StaffDirectoryIntegrationTest`

## 员工身份接入 Passport · 对账（变更 5-#785，计划 Task 6，规格 §7.7）
- `application/StaffReconcileJob`（worker，`user.staff-reconcile`，每 15 分钟 `0 11/15 * * * *`，ShedLock，可手动执行）：PASSPORT 模式下按 `updatedSince = 上次成功时间 - 5 分钟`（无记录则全量）先拉完全部页（每页 500）再逐个 `applyMember`；映射为 DISABLED 的（不论本轮状态是否变化，删会话幂等）在 applyMember 提交后 `StaffSessionRevoker.revoke`（先写删会话标记再删会话），删会话失败记 ERROR、继续处理但本轮不推进游标（下一轮补删）；翻页上限 200 页，超过记 ERROR 并抛出；LOCAL 模式不访问 Passport，只报心跳
- 角色变更：`applyMember` 比较影子账号上的“角色键（排序去重）+ 映射后状态”SHA-256 指纹 `passport_access_fp`（迁移 V202612228951），结果在 `Change.accessChanged`；还没有基线时只记基线（登录回调按 ID Token `authz.roles` 调 `baselineAccess`，已有基线不覆盖）。指纹变化时对账、事件、客服坐席列表都删会话，删成功后才 `acknowledgeAccess` 记新指纹（删失败下一轮还能看到）；只是 updatedAt 变化不删。角色内容（某角色的权限）变更不改成员 updatedAt，对账看不到，只靠事件
- 游标表 `staff_reconcile_state`（迁移 V202612228851）：记本轮开始时间；拉取失败或非业务异常时抛出、不推进；单个成员的 `BizException`（如邮箱冲突）记 ERROR（sub 前 8 位 + 错误码）、计逐条失败，退而 `applyStatus` 只同步状态（停用照删会话、指纹照比较，同事件路径），游标照常推进；删会话失败压住游标时本轮最后抛出（不报心跳成功）
- 测试：app `StaffReconcileIntegrationTest`

## 员工身份接入 Passport · 应急账号（变更 5-#785，计划 Task 8，规格 §7.8）
- `application/BreakGlassPolicy`：LOCAL 模式本地登录照常（应急账号无区别）；PASSPORT 模式开关 `shop.auth.break-glass.enabled` 开启时 `AdminCredentials.login / enroll` 只接受 `break_glass = 1`，其余账号在 Argon2 比对之后、绑定 TOTP 之前按 `AUTH_LOGIN_FAILED`（与密码错相同，不暴露谁是应急账号）；开关每次现读
- `AdminLoginResult.breakGlass` 为 true 时接口层改用 `AuthApi.recordBreakGlassLogin`（`@Transactional`：复核仍是 ACTIVE 应急账号 → auth_session → 审计 `system:break-glass:login` → 给 `shop.auth.break-glass.notify` 每个邮箱 sendNow `BREAK_GLASS_LOGIN`，提交后发送；requestId 按收件人邮箱哈希区分，因 recipientId 为 0）；通知列表为空只记 WARN。会话 2 小时与 `shop.breakGlass` 属性在 web-admin `AdminAuthController`
- 运维：`docs/runbook/passport-staff-login.md`“应急账号”；测试 app `BreakGlassIntegrationTest`、`application/AdminCredentialsTest`

## 平台 SPI 计划 R6（变更 platform-spi #275、#277）
- 权限码 `spi:read`、`spi:manage`、`biz-identity:manage`（`Permissions`）；迁移 V202612229306 给运维（id 8）追加 spi:read、spi:manage，`PresetRoles` 同步；biz-identity:manage 只有管理员
- `AuditRetentionPolicy`：`spi:`、`biz-identity:` 归 7 年

## 中国站 C0-5 地址（变更 cn-#24）
- `BuyerApi.Address` 末尾加 `district`、`regionCode`（8 参构造器保留）；`user_address` 加 `district`、`region_code`（V202612229601）
- 表 `geo_region`（code CHAR(6) 主键、name、level、parent_code、sort_order、enabled；数据待种入）与 `api/GeoRegionApi`（`children(parent)`、`path(code)`，实现 `application/GeoRegionService`）
- `BuyerService.validate` 按站点国家分支（`SiteContext.country()`，构造器可注入）：只收本站国家；中国地址走 `domain/ChinaAddressRules`（手机号、邮编、区划码）与 `geo_region` 校验（启用的末级），名称以表为准；`verifyAddress` 中国地址不调外部校验
- `domain/AddressNormalizer`：中国地址哈希 `CN|区划码|街道`，美国不变
- 测试 `domain/ChinaAddressRulesTest`、`application/BuyerChinaAddressTest`

## 中国站 C2-1 手机号验证码登录（变更 cn-#27）
- 站点登录方式 `application/LoginMethods`（`shop.auth.login-methods`，逗号分隔：`email-otp`、`phone-otp`、`password`、`google`、`apple`、`wechat`；不认识或为空启动失败）：`enabled()` 给站点设置接口，`require()` 在 `AuthService` 的发码、验码、社交登录入口拒绝（`AUTH_LOGIN_METHOD_DISABLED`，403）。不要写成 YAML 列表（`@Value` 读不到带下标的键，会回落缺省）
- `AuthApi.sendPhoneOtp` / `verifyPhoneOtp`（只在 `SiteContext.chinaSite()`）；`domain/PhoneNumbers`（中国站只收大陆手机号 → E.164；`mask` 为 `138****8000`）
- `OtpService.sendSms` / `verifySms`：`otp_challenge.channel = SMS`，地址哈希 `OtpService.phoneHash`（`sha256("phone:"+E.164)`），验码时校验渠道；风控频率按属性 `phoneHash`
- `UserAccounts.findByPhone` / `registerByPhone`（`register_source=SMS`，同意记录 TERMS、PRIVACY 已同意、MARKETING_SMS 拒绝，发 `UserRegistered`；欢迎邮件跳过无邮箱账号）
- 只有手机号的账号：`StepUpService` 走短信；`UserPrivacyHandler` 同时删手机号的验证码记录
- 测试 `application/OtpSmsTest`、`application/LoginMethodsTest`、`domain/PhoneNumbersTest`；整链 app `cnsite.CnSiteIntegrationTest#phoneCodeSignsUpThroughAliyunSmsAndEmailCodeIsRefused`

## 中国站 C2-2 微信登录（变更 cn-#28）
- 对外 api `WechatAuthApi`：`login(app, appId, openid, unionid, …)` → 已有账号 `LOGGED_IN`，否则 `PHONE_REQUIRED` + 绑定令牌（Redis `auth:wechat-bind:<sha256>`，10 分钟，成功后删）；`bindPhone`（`phoneVerified` 只在 web-buyer 向微信换到号时为真，否则校验短信验证码）→ 手机号已有账号则合并，否则 `registerByPhone(…, SOURCE_WECHAT, …)`
- 查找：unionid 有则 `user_identity`（WECHAT）优先，否则 `user_wechat_openid`（app_id, openid）；不造假 unionid；unionid / openid 属于别的账号或账号已有别的 unionid → `AUTH_WECHAT_ALREADY_BOUND`（409），不替换；`AUTH_WECHAT_FAILED`（503）给 web-buyer 换码失败用
- 新表 `user_wechat_openid`（迁移 `V202612229640`，data_inventory 6001），解绑 WECHAT 时一并删；`UserPrivacyHandler` 导出计数与删除覆盖
- `LoginMethods` 加 `wechat`；`AuthService.unbindSocial` 对无邮箱账号不发提醒
- 测试 `WechatAuthServiceTest`

## 中国站 C3-1c（变更 cn-#31）
- `WechatAuthApi.openidOf(userId, appId)`：微信支付 JSAPI 的付款人 openid（`UserAccounts.openidOf`）；openid 不进日志
- 测试 `WechatAuthServiceTest#openidOfLooksUpByUserAndAppId`
- 小程序对接（C5-3，cn-#56）：`BuyerApi.BuyerView` 末尾加 `phoneMasked`（4 参构造器保留）；`BuyerProfileRules.maskPhone`：大陆手机号 `138****1234`，带其他国际区号或非大陆号码 `***` + 末两位，没有或不足 4 位为 null；资料接口不下发明文手机号。

## 中国站注册登录分离（cn-#97）
- `LoginMethods.PASSWORD`（`password`）打开后：`AuthService` 的手机号发码 / 验码对未注册手机号抛 `AUTH_PHONE_NOT_REGISTERED`（`SendPhoneOtpCommand.wechatBind` 为真时照发，绑定时建账号）
- 对外 api `BuyerPasswordApi`（`BuyerPasswordService`）：注册、密码登录、找回、设置 / 修改；验证码用途 `REGISTER`、`RESET_PASSWORD` 与 `LOGIN` 互不通用
- `infrastructure/BuyerPasswordStore`：`user.password_hash` 只经它按条件更新
- `domain/BuyerPasswordRules`：密码强度；浏览器即时提示在 buyer-web `lib/password.ts`，两边一起改
- `SmsQuota`：手机号每小时 / 每天、全站每天的短信条数（`user.sms.*`），`OtpService` 发短信前占用
- 测试 `BuyerPasswordServiceTest`、`BuyerPasswordRulesTest`、`SmsQuotaTest`、`LoginSessionsNewDeviceTest`；整链 `cnsite.CnSiteIntegrationTest`
- 人机验证（cn-#98）：`RiskGate.requireHuman` 不看风控判定、站点启用时一律要求；用在发登录 / 注册 / 找回短信（查手机号之前）与密码错满 5 次之后。令牌一次性，通过后把结果传给 `OtpService.sendSms(…, humanVerified)`，不要再拿同一令牌校验

## 中国站支付宝登录（cn-#122）
- 对外 api `AlipayAuthApi`（`AlipayAuthService`）：`login(subject)` → `LOGGED_IN` 或 `PHONE_REQUIRED` + 绑定令牌（Redis `auth:alipay-bind:<sha256>`，10 分钟）；`bindPhone` 用短信验证码或已有账号的密码；`link(userId, subject)` 给已登录买家绑定。换标识在 web-buyer，user 模块不访问支付宝
- 标识存 `user_identity`（ALIPAY），不进日志；支付宝属于别的账号或账号已绑另一个 → `AUTH_ALIPAY_ALREADY_BOUND`（409），不替换
- 测试 `AlipayAuthServiceTest`；整链 app `CnSiteIntegrationTest#alipaySignsInAfterLinkingAPhoneOnceAndCanBeLinkedFromTheAccount`

## 指纹 / 面容登录（通行密钥，cn-#152）
- 对外 api `PasskeyApi`（`PasskeyService`）：登录、列表、短信确认本人、开启、删除；只有库、Redis 与校验，Cookie 与二进制编码在 web-buyer `PasskeyController`
- `PasskeySite`：域名与来源是否可用的唯一判定，不合格就整体不开放；`PasskeyCeremonies`：只有它碰 webauthn4j，必须带本人确认（UV）
- 表 `user_passkey` 只经 `PasskeyStore`；上限靠锁用户行后计数；签名计数按旧值条件更新，影响 0 行即拒绝
- 挑战用 GETDEL 取一次；登录挑战绑浏览器 Cookie，开启挑战绑用户与会话，两者互不通用；短信用途 `PASSKEY_MANAGE` 不能拿去登录
- 登录失败一律 `AUTH_PASSKEY_FAILED`，不区分原因；原因只进日志
- 测试 `PasskeyServiceTest`（真实签名，设备用 shop-common 测试包 `SoftAuthenticator`）；整链 app `CnSiteIntegrationTest#passkeySignsInOnAnotherBrowserAfterTheTextCodeConfirmsTheOwner`

## 会员标与测试标（变更 iteration-5 #1056，专题“模型扩展与打标”末节）
- 表 user_tag；`api/UserTagApi`（`activeCodes` 每次读库、不缓存）、`application/UserTagService`；注销时由 `UserPrivacyHandler` 删除；`RefundRiskService` 不计测试单
- 测试 `application/UserTagServiceTest`；app `TradeChainIntegrationTest` Order 11

## 电脑网页微信扫码（cn-#129）
- `WechatAuthApi` 加 app `web`、`bindByPassword`（已有账号的密码确认，不开事务：密码错的计次要落库）、`link(userId, cmd)`（账户页绑定，必须有 unionid）；与小程序共用绑定令牌和 `user_identity`（WECHAT）
- 测试 `WechatAuthServiceTest`；整链 app `CnSiteIntegrationTest#wechatScanSignsInAfterLinkingAPhoneOnceAndCanBeLinkedFromTheAccount`

## 测试账号（cn-#157）
- `TestAccountApi.save`（`TestAccountService`）：只由 app 的命令角色 `test-account` 调用，只接受 142 号段（`PhoneNumbers.isTestNumber`）；`OtpService.sendSms` 对该号段一律不发
- 测试 `TestAccountServiceTest`、`OtpSmsTest`；整链 app `CnSiteIntegrationTest#testAccountSignsInByPasswordAndNeverGetsATextMessage`
