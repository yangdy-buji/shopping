# 管理后台员工登录与权限接入 Passport：shopping 侧实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让 admin-web 员工通过 Passport（OIDC）登录，权限取自 Passport 下发的 `authz` 声明，Passport 推送事件时立即删会话；保留本地登录作为可切回的 `LOCAL` 模式和应急账号；提供一次性迁移命令。

**Architecture:**
- web-admin 新增 OIDC 依赖方（参照 web-buyer 的 `OidcClient`），user 模块新增影子账号与 Passport 服务客户端 api。
- 会话主体 `SessionPrincipal` 不变，所以 372 处 `@RequirePermission`、7 处代码内判断、前端菜单都不改。
- 模式开关 `shop.auth.staff-mode`：`LOCAL` 为现状，`PASSPORT` 为新方式。

**Tech Stack:** JDK 25、Spring Boot 4、Spring Modulith、MyBatis、Flyway、Redis（Spring Session）、ShedLock、Nimbus JOSE（web-buyer 已用）、React + Vite + Ant Design，Testcontainers 集成测试。

**Spec:** `/Users/admin/works/passport/docs/superpowers/specs/2026-11-14-app-rbac-design.md`（以下简称"规格"）的 §7–§9 与 §12。Passport 侧计划：`/Users/admin/works/passport/docs/superpowers/plans/2026-11-14-app-rbac-passport-implementation.md`。本计划的 Task 3 及之后都依赖 Passport 侧 Task 5、6、9、10、11 已部署到对应环境。

**本仓库规则（必须遵守，见 `CLAUDE.md`）：**
- 设计文档是规格来源：本变更与 `docs/design/` 中"员工 SSO 为二期"、`adminSsoCallback` 等描述不一致，需要按 Task 1 回写设计变更。
- 模块之间只经对方 `api` 包交互，Modulith 与 ArchUnit 校验必须通过。
- 用户可见文案走 i18n 资源 key，不写字面量（semgrep 会拦）。
- 日志里不出现明文邮箱。
- 提交用 Conventional Commits，合并前跑 `scripts/ci/merge-check.sh`。

## Global Constraints

- `shop.auth.staff-mode`：`LOCAL`（默认）或 `PASSPORT`。`LOCAL` 下所有现有行为与测试保持不变。
- Passport 配置（`shop.passport.*`）：
  - `issuer`：如 `https://passport.yangdy.com`；
  - `client-id`、`client-secret`：放 Secrets；
  - `redirect-uri`：`https://admin.{base}/api/admin/v1/auth/passport/callback`；
  - `post-logout-redirect-uri`：`https://admin.{base}/login`；
  - `console-url`：`https://passport.yangdy.com`。
- 授权请求固定参数：`scope=openid profile email permissions`、`max_age=43200`，带 PKCE（S256）、`state`、`nonce`。
- ID Token 校验：
  - 签名用 JWKS，缓存 10 分钟，遇到未知 `kid` 时刷新一次；
  - 校验 `iss`、`aud`=client-id、`exp`（允许 60 秒时钟偏差）、`nonce`；
  - ~~`acr == "urn:passport:acr:mfa"`~~（变更 5-#1050 取消，由 Passport 决定）；
  - `now - auth_time <= 43200`；
  - 必须带 `authz`，且 `authz.app == "shopping"`、`authz.scope == "platform"`。
- 会话：空闲 30 分钟不变；绝对到期时间 `absoluteExpiresAt = auth_time + 12h`；应急账号的绝对时长为 2 小时。
- 事件：
  - SET 用 Passport JWKS 验签，`typ` 头为 `secevent+jwt`；
  - 校验 `iss`、`aud`=client-id，`iat` 与当前时间相差不超过 5 分钟；
  - `jti` 在 Redis 去重 48 小时，键 `admin-passport-set:<jti>`；
  - 删会话在事务提交之后执行。
- 对账：每 15 分钟一次，使用 ShedLock，`updatedSince` 取上次成功时间减 5 分钟。
- 影子账号的占位密码哈希：固定字符串 `!passport`，它永远匹配不上 Argon2。
- 应急账号：
  - `admin_account.break_glass`，TINYINT(1)，默认 0；
  - 开关 `shop.auth.break-glass.enabled`，默认 false；
  - 通知邮箱 `shop.auth.break-glass.notify`，逗号分隔。
- 审计动作新增：`system:auth:login`、`system:auth:logout`、`system:break-glass:login`、`system:account:sync`。
  - Task 10 追加：`system:account:import`（每次成功的 `--execute` 一条汇总）、`system:account:mfa-clear`（`--clear-local-mfa`，记清空数、`forceWindow`、切换时间）；操作者均为 SYSTEM / 0，目标 `ADMIN_ACCOUNT` / `all`。
- 预设角色稳定键：

  | id | 键 |
  |---|---|
  | 1 | `admin` |
  | 2 | `self_ops` |
  | 3 | `warehouse` |
  | 4 | `cs` |
  | 5 | `finance` |
  | 6 | `compliance` |
  | 7 | `cs_lead` |
  | 8 | `ops` |
  | 29 | `legal` |
  | 30 | `technician` |
  | 31 | `risk` |

- 本地员工 ID 不变，`admin_account.idp_subject` 存 Passport `sub`，加唯一索引。
- 回滚窗口内（切换后 30 天）`mfa_secret_enc` 与本地角色表不得清空；窗口结束后由 Task 10 的脚本清空，应急账号除外。

## Review Focus

1. **回调里的 `return` 开放重定向**：`return=//evil.com` 或 `return=https://evil.com` 必须退回 `/`（Task 3 测试）。
2. **事件比会话更早到**：员工正在登录的回调与停用事件并发，停用事件先提交，回调随后读到 `ACTIVE` 的旧缓存。回调必须重新读库确认 `status=ACTIVE`，并以库为准（Task 3、Task 5 测试）。
3. **`authz.permissions` 含 `*`**：会话 `permissions={"*"}` 时，所有现有 `*` 解释点（`SessionPrincipal`、`menu.tsx`、坐席反查）都按全部权限处理（Task 3、Task 7 测试）。
4. **LOCAL 模式完全不变**：两种模式共存的代码，在 `LOCAL` 下不调用任何 Passport 接口，启动时也不需要 Passport 可达（Task 2 测试）。
5. **同邮箱影子冲突**：Passport 新成员的邮箱等于一个已有 `idp_subject` 的本地账号的邮箱时，拒绝并告警，不能覆盖原账号的 `idp_subject`（Task 4 测试）。

---

## 文件结构

- `modules/user/src/main/java/com/yuanyuan/user/api/`：
  - 新增 `StaffDirectoryApi`：影子账号查找与同步。
  - 新增 `PassportApi`：服务端调用 Passport 的目录登记、成员查询、外部 ID 回写、导入。
  - 修改 `AdminAccountApi`：`PASSPORT` 模式下写操作拒绝。
- `modules/user/src/main/java/com/yuanyuan/user/application/`：`StaffDirectoryService`、`PassportServiceClient`（client_credentials 令牌缓存）、`StaffReconcileJob`、`BreakGlassPolicy`、`StaffImportCommand`。
- `modules/user/src/main/java/com/yuanyuan/user/domain/`：`PresetRoles`（预设角色定义常量）。
- `web/web-admin/src/main/java/com/yuanyuan/web/admin/auth/`：`PassportLoginController`（start、callback、logout）、`PassportOidc`（授权 URL、换令牌、ID Token 校验）、`PassportEventController`、`PassportProperties`。
- `common/src/main/java/com/yuanyuan/common/web/auth/CsrfFilter.java`：豁免两个新路径。
- `db/migration/`：
  - `V<下一个序号>__user__admin_account_passport.sql`：`idp_subject` 唯一索引、`break_glass` 列；
  - `V<再下一个>__user__auth_audit_actions.sql`：仅当审计动作需要登记表时才建，先查 `auditActions` 的来源。
- `frontend/admin-web/src/`：`pages/LoginPage.tsx`、`layout/AdminLayout.tsx`（应急告警条）、`menu.tsx`（两项改为外链）、`pages/system/AccountsPage.tsx` 和 `RolesPage.tsx`（`PASSPORT` 模式下改为跳转提示）、`ChangePasswordPage.tsx`；`frontend/api-client/src/http.ts`（401 跳转）。
- 文档：
  - `docs/design-changes/iteration-5.md`（新条目）；
  - `docs/design/01-总纲/01-用户、商家与权限.md`、`docs/design/01-总纲/16-工程与规范/02-API 与鉴权规范.md`、`docs/design/02-角色与交互/02-管理后台（一期）.md`；
  - `docs/runbook/passport-staff-login.md`（新建）；
  - `modules/user/CLAUDE.md`、`web/web-admin` 的 `CLAUDE.md`（若有）。

---

### Task 1: 设计变更登记与配置骨架

**Files:**
- Modify：`docs/design-changes/iteration-5.md`，追加下一个编号的条目"员工登录与权限接入 Passport"。内容包括：
  - 决定 R1–R10 摘要，见规格 §4；
  - 与原设计"员工 SSO 二期""`adminSsoCallback`""JWT + 网关"的差异；
  - 本地应急账号；
  - 标注"主文档（Claude Docs）待同步，请用户复核"。
- 同步修改 `docs/design/` 中三个分页的相应段落：员工认证改为 Passport OIDC + 强验证，权限来源改为 Passport，应急账号。
- Create：`web/web-admin/src/main/java/com/yuanyuan/web/admin/auth/PassportProperties.java`，即 `@ConfigurationProperties("shop.passport")`，以及 `shop.auth` 的 `StaffAuthProperties`（`staffMode`、`breakGlass.enabled`、`breakGlass.notify`），放在 user 模块 api 或 common 中，确保 web-admin 和 user 都能读到。
- Modify：`app/src/main/resources/application.yml`，加默认值，`staff-mode: LOCAL`；在 `deploy/env/*.env` 的注释中说明新变量。
- Test：`app/src/test/java/com/yuanyuan/app/StaffAuthPropertiesTest.java`

- [ ] **Step 1：写失败测试** `StaffAuthPropertiesTest`：
  - 默认 `staffMode == LOCAL`、`breakGlass.enabled == false`。
  - `staffMode=PASSPORT` 但 `shop.passport.issuer` 为空时，启动失败并给出明确信息。
- [ ] **Step 2–4**：实现、运行（`./mvnw -pl app test -Dtest=StaffAuthPropertiesTest`）、通过。
- [ ] **Step 5**：提交 `feat(auth): staff auth mode switch and passport properties`，设计文档变更一并提交。

### Task 2: 预设角色定义与权限目录登记

**Files:**
- Create：`modules/user/src/main/java/com/yuanyuan/user/domain/PresetRoles.java`。内容是 11 个预设角色的稳定键、名称和权限码集合，按现有迁移脚本的最终状态整理。
- Create：`modules/user/src/main/java/com/yuanyuan/user/api/PassportApi.java`、`application/PassportServiceClient.java`、`application/CatalogRegistration.java`（`ApplicationReadyEvent` 监听）
- Test：`modules/user/src/test/java/.../PresetRolesTest.java`、`app/src/test/java/com/yuanyuan/PassportCatalogIntegrationTest.java`

**整理预设角色定义的来源：**
- 迁移脚本：`V202611090902:66-72`、`V202612217503`、`V202612222403`、`V202612223702`、`V202612228402`；
- 客服主管等于当时客服的权限，再加上它自己的追加码。

**Interfaces:**
- `PresetRoles.ALL`：返回 `List<PresetRole(long localId, String key, String name, Set<String> permissions)>`。
- `PassportApi`：
  - `void registerCatalog(String version)`；
  - `Page<PassportMember> members(Instant updatedSince, String permission, String status, int page, int size)`；
  - `void putExternalId(String sub, long localId)`；
  - `ImportReport importStaff(ImportRequest req, boolean dryRun)`。
  - `PassportMember(String sub, String username, String email, String name, boolean accountEnabled, String status, String externalId, List<String> roles, Instant updatedAt)`。
- `PassportServiceClient`：
  - 用 `client_credentials` 向 `{issuer}/oauth2/token` 取令牌，scope 为 `rbac.catalog rbac.read`，导入时为 `rbac.import`；
  - 令牌缓存到过期前 60 秒；
  - HTTP 超时 5 秒。
- 登记请求体按 Passport 计划 Task 6：
  - `permissions` 来自 `Permissions.java`，`PASSPORT` 模式下不含 `system:account`、`system:role`；
  - `presetRoles` 来自 `PresetRoles`，`admin` 不发送；
  - `version` 取 `shop.build.version` 加提交号，若无则用 `Permissions` 内容的 SHA-256 前 12 位。
- 只在 `PASSPORT` 模式，或配置 `shop.passport.catalog-sync=true` 时登记。后者用于切换前把目录先送进 Passport，见规格 §8 第 2 步。失败只记 WARN，不阻止启动。

- [ ] **Step 1：写失败测试** `PresetRolesTest`：
  - 在 Testcontainers MySQL 上跑完全部 Flyway 迁移后，读 `admin_role` 中 id 为 2–8、29–31 的行，断言其权限集合与 `PresetRoles` 一致，忽略顺序。`admin`（id 1）为 `*`。
  - 这样以后有人改了迁移却没改常量，测试会失败。
- [ ] **Step 2：写失败测试** `PassportCatalogIntegrationTest`，用 WireMock 或 `MockWebServer` 模拟 Passport 的 token 和 catalog 端点：
  - `localModeNeverCallsPassport`：Review Focus 4。
  - `passportModeRegistersCatalogWithoutDeprecatedCodes`。
  - `catalogFailureDoesNotBlockStartup`。
  - `tokenIsCachedUntilNearExpiry`。
- [ ] **Step 3–4**：实现、运行、通过。
- [ ] **Step 5**：提交 `feat(user): preset role definitions and passport catalog registration`。

### Task 3: OIDC 登录、会话建立、退出

**Files:**
- Create：`web/web-admin/src/main/java/com/yuanyuan/web/admin/auth/PassportOidc.java`、`PassportLoginController.java`
- Modify：`common/.../web/auth/CsrfFilter.java`（豁免 `^/api/admin/v1/auth/passport/(callback|events)$`）、`AdminAuthController.java`（`PASSPORT` 模式下 `/auth/login`、`/auth/mfa/enroll`、`/auth/password` 返回 404，应急账号除外，见 Task 8；`/session` 的 `StaffSession` 增加 `breakGlass`、`authMode`）
- Test：`app/src/test/java/com/yuanyuan/PassportLoginIntegrationTest.java`。模拟身份提供方的写法参照 `SocialLoginIntegrationTest`：本地签发 RS256 ID Token，提供 JWKS 和 token 端点。

**Interfaces:**
- `GET /api/admin/v1/auth/passport/start?return=`（`@PublicEndpoint`）：
  - 返回 302。
  - `state`、`nonce`、`codeVerifier`、`return` 存进 Redis，键 `admin-oidc:<state>`，TTL 10 分钟，一次性。存储方式参照 `OidcStateStore`。
  - `return` 只接受匹配 `^/(?!/)[^\s]*$` 的路径，否则改为 `/`。
- `GET /api/admin/v1/auth/passport/callback?code&state`（`@PublicEndpoint`）：
  - 成功：302 到 `return`。
  - 失败：302 到 `/login?error=<code>`，`code` 取值为 `state_invalid`、`token_invalid`、`mfa_required`、`not_member`、`account_disabled`、`passport_unavailable`；Task 5 追加 `session_revoked`（登录过程中收到该员工的安全事件）。
- `POST /api/admin/v1/auth/passport/logout`（`@StaffOnly`）：
  - 删除本地会话，写审计 `system:auth:logout`；
  - 返回 `{endSessionUrl}`：Passport 的 `{issuer}/connect/logout?id_token_hint=…&post_logout_redirect_uri=…`，由前端跳转。
- 会话建立：与 `AdminAuthController.respond` 相同，用 `SessionLogin.rotate`、`auth.recordLogin`、`SessionLogin.bind`。
  - `SessionPrincipal`：`accountType` 为 `ADMIN`；`accountId` 为影子账号的本地 ID；`sellerId` 为 `MerchantApi.SELF_SELLER_ID`；`displayName` 为影子账号的姓名；`permissions` 取 `authz.permissions`；`authenticatedAt` 取 `auth_time`；`absoluteExpiresAt = auth_time + 12h`。
  - ID Token 存进会话属性 `shop.passport.idToken`。
- 影子账号解析：调用 Task 4 的 `StaffDirectoryApi.resolveForLogin(sub, email, name)`，返回本地 ID 和 `status`，并重新读库，见 Review Focus 2。

- [ ] **Step 1：写失败测试** `PassportLoginIntegrationTest`：
  - `fullLoginBuildsSessionWithPassportPermissions`：`/session` 返回的 `permissions` 等于 `authz.permissions`。
  - `starPermissionGrantsEverything`：任取一个需要 `trade:order:read` 的接口返回 200。
  - `stateIsSingleUse`。
  - `nonceMismatchRejected`。
  - `wrongAudienceRejected`。
  - `basicAcrRejectedAsMfaRequired`。
  - `authTimeOlderThan12hRejected`。
  - `missingAuthzRejectedAsNotMember`。
  - `absoluteExpiryIsAuthTimePlus12h`：登录时 `auth_time` 为 11 小时前，会话 1 小时后到期。
  - `openRedirectReturnFallsBackToRoot`：分别用 `//evil.com`、`https://evil.com`、`/\evil`。
  - `disabledShadowAccountRejected`。
  - `localLoginEndpoints404InPassportMode`。
  - `localModeUnchanged`：现有 `AccountFlowIntegrationTest` 不改即可通过。
  - `loginIsAudited`。
  - `logoutReturnsEndSessionUrlAndClearsSession`。
- [ ] **Step 2–4**：实现、运行（`./mvnw -pl app verify -Dit.test=PassportLoginIntegrationTest`，具体参数照项目已有的单测与集成测试命令）、通过。
- [ ] **Step 5**：提交 `feat(web-admin): passport oidc staff login`。

### Task 4: 影子账号目录

**Files:**
- Create：`db/migration/V<下一个序号>__user__admin_account_passport.sql`。序号接在当前最大的 `V202612228502` 之后，文件命名规则照 `docs/design/01-总纲/16-工程与规范/` 与现有文件。迁移内容：
  - `ALTER TABLE admin_account ADD COLUMN break_glass TINYINT(1) NOT NULL DEFAULT 0`；
  - `CREATE UNIQUE INDEX uk_admin_account_idp_subject ON admin_account (idp_subject)`。MySQL 的唯一索引允许多个 NULL。
- Create：`modules/user/src/main/java/com/yuanyuan/user/api/StaffDirectoryApi.java`、`application/StaffDirectoryService.java`；`infrastructure/AdminAccountMapper` 增加按 `idp_subject` 和按邮箱的查询与更新语句。
- Modify：`application/AdminAccountService.java`，`PASSPORT` 模式下 `createAccount`、`assignRoles`、`saveRole`、`resetCredentials`、`disable`、`enable` 抛 `BizException("USER_MANAGED_BY_PASSPORT")`，HTTP 409，加 i18n key；应急账号的本地重置除外。
- Test：`modules/user/src/test/java/.../StaffDirectoryServiceTest.java`，或放到 app 集成测试中，以项目惯例为准。

**Interfaces:**
- `StaffDirectoryApi.resolveForLogin(String sub, String email, String name)`：返回 `Staff(long accountId, String status, String name)`。规则：
  - 按 `idp_subject` 找；
  - 找不到时，若同邮箱的本地账号 `idp_subject` 为空，则关联它；
  - 若同邮箱账号已有别的 `idp_subject`，抛 `USER_STAFF_SUBJECT_CONFLICT`，写 ERROR 日志，日志只含掩码邮箱和两个 sub 的前 8 位，见 Review Focus 5；
  - 都没有则新建：`password_hash='!passport'`、`status=ACTIVE`、`must_change_password=0`、`mfa_secret_enc=NULL`；
  - 解析出本地 ID 后，通过 `PassportApi.putExternalId` 回写（异步，失败只告警）。
- `StaffDirectoryApi.applyMember(PassportMember m)`：返回 `Change(long accountId, boolean statusChanged, String newStatus)`。
  - `status` 规则：`accountEnabled && status==ACTIVE` 时为 `ACTIVE`，否则为 `DISABLED`；
  - 同时更新 `login_email`、`name`；
  - 状态变化时写审计 `system:account:sync`。
- `StaffDirectoryApi.findBySubject(String sub)`：返回 `Optional<Staff>`。

- [ ] **Step 1：写失败测试**：
  - `resolveCreatesShadowWithUnusablePassword`：本地登录用任何密码都失败。
  - `resolveLinksPreMigrationAccountByEmailOnce`。
  - `resolveRejectsEmailOwnedByAnotherSubject`。
  - `applyMemberMapsSuspendedAndDisabledToDisabled`。
  - `localWritesRejectedInPassportMode`：409，文案走 key。
  - `uniqueIndexAllowsManyNullSubjects`。
- [ ] **Step 2–4**：实现、运行、通过；`python3 scripts/check-table-owners.py` 通过。
- [ ] **Step 5**：提交 `feat(user): staff shadow accounts keyed by passport subject`。

### Task 5: 事件接收

**Files:**
- Create：`web/web-admin/src/main/java/com/yuanyuan/web/admin/auth/PassportEventController.java`；`PassportOidc` 增加 SET 校验方法
- Test：`app/src/test/java/com/yuanyuan/PassportEventIntegrationTest.java`

**Interfaces:**
- `POST /api/admin/v1/auth/passport/events`（`@PublicEndpoint`）：
  - `Content-Type` 为 `application/secevent+jwt`，请求体是 JWT 字符串；
  - 成功返回 202；签名、`iss`、`aud`、`iat` 不合格返回 400；重复的 `jti` 返回 202，不重复处理；其他错误返回 500。
- 处理：
  1. 从 `sub_id.sub` 取主体，从 `events` 取唯一键，值含 `status`、`accountEnabled`。
  2. 调用 `StaffDirectoryApi.applyMember`。事件里没有邮箱和姓名，所以只按 `status` 和 `accountEnabled` 更新；邮箱和姓名由对账或下次登录补上。
  3. 事务提交后调用 `AuthApi.revokeAll(ADMIN, accountId)`。不论状态是否变化都删会话，因为角色变化也要重新取权限。
- 主体在本地没有影子账号时：返回 202，不建账号，由对账处理。

- [ ] **Step 1：写失败测试**：
  - `validEventRevokesAllSessionsOfThatStaff`：两个浏览器会话都返回 401，其他员工不受影响。
  - `suspendedEventDisablesShadow`：之后的登录回调被拒，见 Review Focus 2。
  - `badSignatureRejected`。
  - `wrongAudienceRejected`。
  - `staleIatRejected`。
  - `replayedJtiIgnored`。
  - `unknownSubjectAccepted`。
  - `revokeHappensAfterCommit`：模拟提交失败时会话不被删。做法参照买家封禁的提交后删会话测试。
  - `noCsrfNeeded`。
- [ ] **Step 2–4**：实现、运行、通过。
- [ ] **Step 5**：提交 `feat(web-admin): receive passport security events`。

### Task 6: 对账任务

**Files:**
- Create：`modules/user/src/main/java/com/yuanyuan/user/application/StaffReconcileJob.java`。照现有 ShedLock 任务的写法；上次成功时间存 `sys_config` 或任务自身的状态表，用法同现有任务。
- Test：`app/src/test/java/com/yuanyuan/StaffReconcileIntegrationTest.java`

**行为：**
- `PASSPORT` 模式且角色为 worker（或项目里调度任务实际运行的角色）时，每 15 分钟一次。
- 分页拉取 `members(updatedSince=上次成功时间-5分钟)`，逐个处理：
  - 对每个成员调用 `applyMember`；
  - 没有影子账号的，用 `resolveForLogin` 的同一套规则建影子账号，并回写外部 ID；
  - 状态从 `ACTIVE` 变为 `DISABLED` 的，删除会话。
- 全部页处理成功后才更新上次成功时间。
- 第一次运行（没有上次时间）做全量拉取。

- [ ] **Step 1：写失败测试**：
  - `newMemberGetsShadowBeforeFirstLogin`：随后客服设置页的坐席列表里能看到他，配合 Task 7。
  - `missedSuspensionIsCaughtAndSessionsRevoked`。
  - `emailAndNameSynced`。
  - `partialFailureDoesNotAdvanceCursor`。
  - `localModeDoesNotRun`。
- [ ] **Step 2–4**：实现、运行、通过。
- [ ] **Step 5**：提交 `feat(user): reconcile staff with passport`。

### Task 7: 依赖本地员工数据的两处

**Files:**
- Modify：`web/web-admin/src/main/java/com/yuanyuan/web/admin/cs/CsSettingsAdminController.java:123-131`
- Test：在现有客服设置的集成测试里加 `PASSPORT` 模式用例；同时确认 `CaseSlaService:218` 的现有测试在 `PASSPORT` 模式下由影子账号状态驱动

**行为：**
- `PASSPORT` 模式下，可分派坐席从 `PassportApi.members(permission="cs:case", status="ACTIVE")` 分页取全。
- 结果映射到影子账号，缺失的用 `resolveForLogin` 规则即时创建；只保留本地 `status=ACTIVE` 的。
- `LOCAL` 模式保持原逻辑，包括 100 人的限制。不在本任务修改 LOCAL 的老逻辑，避免扩大范围。
- Passport 不可用时返回 503，错误码为新的 i18n key `USER_PASSPORT_UNAVAILABLE`。

- [ ] **Step 1：写失败测试**：
  - `agentsComeFromPassportIncludingStarHolders`。
  - `moreThanHundredAgentsListed`。
  - `suspendedInPassportNotListed`。
  - `passportDown503`。
- [ ] **Step 2–4**：实现、运行、通过。
- [ ] **Step 5**：提交 `feat(cs): eligible agents from passport`。

### Task 8: 应急账号

**Files:**
- Create：`modules/user/src/main/java/com/yuanyuan/user/application/BreakGlassPolicy.java`
- Modify：
  - `AdminCredentials`：`PASSPORT` 模式下只接受 `break_glass=1` 且开关开启的账号。
  - `AdminAuthController`：应急会话 `absoluteExpiresAt = now + 2h`；会话属性 `shop.breakGlass=true`；`/session` 返回 `breakGlass`。
  - 通知：经现有邮件出口发送，参照 `RecipientResolver` 和通知模块的 api，不在 user 模块直接发 SMTP；内容含时间、账号掩码和 IP。
  - 审计：写 `system:break-glass:login`。
- Create：`docs/runbook/passport-staff-login.md` 的"应急账号"一节：
  - 如何指定应急账号：运维 SQL 设 `break_glass=1`，并在本地 `admin_account_role` 中给它角色；
  - 如何开启：改配置并重启；
  - 每季度演练的步骤。
- Test：`app/src/test/java/com/yuanyuan/BreakGlassIntegrationTest.java`

- [ ] **Step 1：写失败测试**：
  - `disabledByDefaultEvenForBreakGlassAccount`。
  - `enabledAllowsOnlyBreakGlassAccounts`。
  - `stillRequiresTotp`。
  - `sessionLastsTwoHours`。
  - `sessionFlagged`。
  - `loginAuditedAndNotified`。
  - `breakGlassPermissionsFromLocalRoles`。
- [ ] **Step 2–4**：实现、运行、通过。
- [ ] **Step 5**：提交 `feat(auth): break-glass local staff login`。

### Task 9: 前端（admin-web 与 api-client）

**Files:**
- Modify：
  - `frontend/admin-web/src/pages/LoginPage.tsx`：读 `/api/admin/v1/auth/config`。这是新增的 `@PublicEndpoint` 接口，返回 `{mode, breakGlass}`，在 Task 3 的控制器里加。
    - `PASSPORT` 模式显示"使用 Passport 登录"按钮，跳 `start?return=` 当前目标；
    - `breakGlass=true` 时另显示折叠的"应急登录"表单，即现有表单；
    - `?error=` 显示对应文案。
  - `frontend/api-client/src/http.ts`：admin 侧 401 时，`PASSPORT` 模式跳 `/api/admin/v1/auth/passport/start?return=<当前路径>`，`LOCAL` 模式保持现状。
  - `layout/AdminLayout.tsx`：`breakGlass` 会话顶部显示红色告警条。
  - `menu.tsx`：员工账号和角色与权限在 `PASSPORT` 模式下改为外链 `{consoleUrl}/apps/shopping/members` 和 `/roles`，权限码分别为 `passport:members:manage`、`passport:roles:manage`。`consoleUrl` 由 `auth/config` 返回。
  - `pages/system/AccountsPage.tsx`、`RolesPage.tsx`：`PASSPORT` 模式下显示"已迁到 Passport 管理"和跳转按钮。
  - `ChangePasswordPage.tsx`：`PASSPORT` 模式下跳 Passport 个人安全页。
  - 退出：调用 `/auth/passport/logout`，再跳转到返回的 `endSessionUrl`。
  - i18n 文案中英文都加。
- Modify：`app/src/test/java/com/yuanyuan/app/ops/MenuPermissionAlignmentTest.java`，允许 `passport:` 前缀的码不在 `Permissions.java` 中。
- Test：`frontend/admin-web/src/pages/auth.test.tsx` 增加用例；`MenuPermissionAlignmentTest`。

- [ ] **Step 1：写失败测试**：
  - `passport mode shows single sign-on button`。
  - `break-glass form only when enabled`。
  - `error query shows message`。
  - `401 redirects to start with return path`（api-client 测试）。
  - `break-glass banner`。
  - `system menu links to passport console`。
- [ ] **Step 2–4**：实现；运行 `cd frontend && npm test -w admin-web`、`npm run build -w admin-web` 通过；`MenuPermissionAlignmentTest` 通过。
- [ ] **Step 5**：提交 `feat(admin-web): passport sign-in and break-glass ui`。

### Task 10: 迁移命令、核对与清理

**Files:**
- Create：`modules/user/src/main/java/com/yuanyuan/user/application/StaffImportCommand.java`。以 Spring profile `staff-import` 启动的一次性命令，照现有 `MigrateProfileTest` 所测的 migrate profile 写法。参数：
  - `--dry-run`：输出报告到 `target/staff-import/report-<时间>.json` 和终端摘要；
  - `--decisions=<文件>`：映射文件，每行 `邮箱 link <Passport 用户名>`、`邮箱 skip` 或 `邮箱 rename <用户名>`；
  - `--execute`：正式导入；
  - `--verify`：核对；
  - `--send-activations`：给 `needsActivation` 的账号逐个调用 Passport `POST /api/service/apps/shopping/members/{sub}/activation`（Passport 计划 Task 11），`PassportApi` 增加 `sendActivation(String sub)`。
  - `--clear-local-mfa`：回滚窗口结束后执行，清空所有 `break_glass=0` 账号的 `mfa_secret_enc`。命令要求输入确认字样 `CLEAR`。
- Test：`app/src/test/java/com/yuanyuan/StaffImportIntegrationTest.java`，模拟 Passport 导入接口。
- Modify：`docs/runbook/passport-staff-login.md`，写完整的迁移、切换、回滚和清理步骤，对应规格 §8–§9。

**导入请求组装（字段见 Passport 计划 Task 11）：**
- `roles`：全部 `admin_role`。
- `presetIds`：Global Constraints 中的对照表。
- `accounts`：全部 `break_glass=0` 的账号，各字段来源：
  - `active` 取 `status=ACTIVE`；
  - `mustChangePassword` 取同名列；
  - `passwordHash` 原样传 Argon2 串，命令侧不加前缀，由 Passport 加 `{argon2}`；
  - `totpSecret` 用现有 `SecretCipher` 在内存中解密，不写日志，也不写进报告文件；
  - `roleLocalIds` 取 `admin_account_role`；
  - `permissions` 用 `AdminPermissions` 计算的并集。
- `decisions`：映射文件。

**执行与核对：**
- 正式导入成功后，按返回的 `externalId → sub` 写 `idp_subject`。可以重跑：已写的跳过，不同的报错。
- `--verify`：对每个已关联账号调用 `members` 接口，比较三项：Passport 计算的权限并集与本地 `AdminPermissions` 并集、`status`、邮箱。输出差异清单；零差异时退出码为 0，否则为 1。

- [ ] **Step 1：写失败测试**：
  - `dryRunWritesReportWithoutSecrets`：报告文件里搜不到任何 TOTP 明文和哈希。
  - `executeWritesIdpSubjects`。
  - `rerunIsSafe`。
  - `verifyDetectsPermissionDiff`。
  - `breakGlassAccountsExcluded`。
  - `clearLocalMfaKeepsBreakGlass`。
  - `undecidedCollisionStopsExecute`：Passport 返回 409 时命令以非 0 退出，并打印未决名单。
- [ ] **Step 2–4**：实现、运行、通过。
- [ ] **Step 5**：提交 `feat(user): staff import command for passport migration`。

### Task 11: 文档、全量门禁与预发演练

- [ ] **Step 1**：更新文档，按本仓库的"当前进度"写法：
  - `modules/user/CLAUDE.md`：对外 api 新增 `StaffDirectoryApi`、`PassportApi`；
  - `web/web-admin` 的说明；
  - `docs/handoff.md`：待用户事项，包括 Claude Docs 主文档同步、生产密钥、应急账号人选；
  - 根 `CLAUDE.md` 的"当前进度"追加一条。
- [ ] **Step 2**：跑本地门禁 `scripts/ci/merge-check.sh`，以 `target/local-ci/summary.md` 全部"通过"为准。
- [ ] **Step 3：预发演练**，按 runbook。staging 环境要求 Passport 预发已部署 Passport 计划的全部任务。
  1. 登记客户端：参数见规格 §8 第 1 步，域名换成 staging。
  2. 用 `shop.passport.catalog-sync=true` 启动，登记目录。
  3. 迁移：`--dry-run`，然后决定名单，然后 `--execute`，然后 `--verify`，要求零差异。
  4. 切换到 `PASSPORT`。
  5. 按 `docs/uat/role-walk-2026-11-14.md` 每个预设角色走一遍。
  6. 在 Passport 改一个人的角色，确认他 1 分钟内被要求重新登录且菜单变化。
  7. 关掉事件地址，再停用一人，确认 20 分钟内对账生效。
  8. 开启应急模式，用应急账号登录。
  9. 切回 `LOCAL`，确认员工能用原凭证登录；再切回 `PASSPORT`。
  记录写到 `docs/uat/passport-staff-login-<日期>.md`。
- [ ] **Step 4**：提交 `docs: passport staff login runbook and staging record`。

---

## 任务依赖

- 1 → 2 → 4 → 3 → 5 ‖ 6 ‖ 7 → 8 → 9 → 10 → 11。
- 4 在 3 之前，因为回调依赖影子账号目录。
- 5、6、7 互相独立，可以在独立工作树中并行。
- 依赖 Passport 的部分用模拟 Passport 测试，可以先于 Passport 上线开发；Task 11 的预发演练必须等 Passport 侧全部完成并部署到预发。
