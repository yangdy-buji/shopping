# 员工登录接入 Passport runbook

依据：Passport 规格 `docs/superpowers/specs/2026-11-14-app-rbac-design.md`（Passport 仓库）§7–§9，本仓库计划 `docs/plans/passport-sso-rbac.md`，变更 iteration-5 #785。

本页按顺序写：Passport 侧准备、目录登记、迁移命令（试运行、映射文件、正式导入、核对、激活邮件）、切换、回滚、清理本地 TOTP，最后是应急账号。

## 总览

| 步骤 | 做什么 | 回得去吗 |
|---|---|---|
| 1 | Passport 登记应用、客户端，启用 RBAC，打开导入开关 | 可以 |
| 2 | shopping 保持 `LOCAL`，以 `PASSPORT_CATALOG_SYNC=true` 启动一次，登记权限目录 | 可以 |
| 3 | `--dry-run`，处理重合名单，写映射文件 | 只读 |
| 4 | 在 Passport 停用本地已停用的人（见第 4 节第 1 步） | 可以 |
| 5 | `--execute`，然后 `--verify`，要求零差异 | 可以重跑 |
| 6 | 切换：`STAFF_AUTH_MODE=PASSPORT`，重启；`--send-activations`；Passport 关闭导入开关 | 30 天内可回滚 |
| 7 | 30 天后 `--clear-local-mfa` | 不可回滚到本地登录 |

每一步都先在 staging 演练（计划 Task 11 第 3 步），生产按同样命令执行，域名换成生产的。

## 1. Passport 侧准备（规格 §8 第 1 步）

由 Passport 全局管理员执行，请求示例见 Passport 仓库 `docs/app-rbac.md` 第 6 节。`{base}` 是本环境的基础域名，即 `SHOP_BASE_DOMAIN`（生产 `deploy/env/prod.env` 为 `vsmall.cc`；各环境的子域规则见 `docs/runbook/domains.md`）。登记前先在目标主机核对 `SHOP_BASE_DOMAIN`，回调、退出回跳和事件地址都按它写。

**命名（用户 2026-12-24 定）**：正式与测试各登记一套，不共用（共用会让成员与角色混在一起、权限目录互相覆盖、密钥出错波及线上）。

| 环境 | 应用键 `PASSPORT_APP_KEY` | 客户端 `PASSPORT_CLIENT_ID` |
|---|---|---|
| 美国站正式 | `shopping-us` | `shopping-admin-us` |
| 中国站正式 | `shopping-cn` | `shopping-admin-cn` |
| 美国站 staging | `shopping-staging`（重建时改 `shopping-us-staging`） | `shopping-admin-staging` |
| 中国站 staging | `shopping-cn-staging` | `shopping-admin-cn-staging` |

`PASSPORT_APP_KEY` 不设时缺省为 `shopping`，各环境都要显式设置。下文以美国站正式环境为例。重置密钥前核对弹窗里的客户端名：几个名字相近，点错会让另一个环境的后台登录失效。

1. 确认 Passport 已部署 Passport 计划的全部任务，**包括单成员接口** `GET /api/service/apps/{appKey}/members/{sub}`。shopping 收到安全事件时用它重新读成员状态；没有这个接口，事件处理全部失败，只能靠 15 分钟一次的对账兜底。
2. 确认 Passport 已配置 `PASSPORT_MFA_SECRET_KEY`。没有它不能把客户端设为 `mfaPolicy=REQUIRED`。
3. 登记应用 `shopping-us`。
4. 登记客户端 `shopping-admin-us`：
   - 授权方式：`authorization_code`（`requirePkce=true`）与 `client_credentials`；
   - scope：`openid profile email permissions rbac.catalog rbac.read rbac.import`；
   - 回调：`https://admin.{base}/api/admin/v1/auth/passport/callback`；
   - 退出回跳：`https://admin.{base}/login`；
   - `eventEndpoint`：`https://admin.{base}/api/admin/v1/auth/passport/events`；
   - `mfaPolicy=REQUIRED`，子账号策略保持 `DISABLED`。二次验证只由这个开关决定，后台不再自己检查（变更 5-#1050）：测试环境可在 Passport「客户端管理 → 该客户端 → 安全」改成“不要求”，前提是该环境已部署 #1050；正式环境保持“要求”。
   - 创建响应里的 `clientSecret` 只出现一次，立刻存进本环境的 secrets 文件 `~/.config/yuanyuan/<env>.secrets`，变量名 `PASSPORT_CLIENT_SECRET`。
5. 把客户端绑定到应用 `shopping-us`。
6. 启用 RBAC：`PUT /api/admin/apps/shopping-us/rbac`，请求体 `{"enabled":true,"requireMembership":true}`。shopping 仍是 `LOCAL` 模式，这一步不影响现有员工。
7. 打开导入开关 `PASSPORT_RBAC_IMPORT_ENABLED=true`，重启 Passport。只在迁移期间打开，切换后关闭（第 6 节）。关闭时导入和激活接口都返回 404。
8. 确认 Passport 主机能以 HTTPS 访问 `admin.{base}`，事件投递要用。

## 2. shopping 配置与目录登记（规格 §8 第 2 步）

1. 在 `deploy/env/<env>.env` 与 secrets 文件里写 Passport 配置。模式仍为 `LOCAL`：

   ```bash
   # deploy/env/<env>.env
   STAFF_AUTH_MODE=LOCAL
   PASSPORT_ISSUER=https://passport.yangdy.com
   PASSPORT_APP_KEY=shopping-us
   PASSPORT_CLIENT_ID=shopping-admin-us
   PASSPORT_REDIRECT_URI=https://admin.{base}/api/admin/v1/auth/passport/callback
   PASSPORT_POST_LOGOUT_REDIRECT_URI=https://admin.{base}/login
   PASSPORT_CONSOLE_URL=https://passport.yangdy.com
   PASSPORT_CATALOG_SYNC=true
   # ~/.config/yuanyuan/<env>.secrets
   PASSPORT_CLIENT_SECRET=<第 1 节第 4 步得到的 secret>
   ```

   `compose.yaml` 的 `backend-env` 把 `STAFF_AUTH_MODE`、`STAFF_BREAK_GLASS_*`、`PASSPORT_*` 和 `STAFF_IMPORT_REPORT_DIR` 传给 migrate、web、worker，生产经 `deploy/compose.prod.yaml` 的合并同样生效。部署前加载环境后执行 `docker compose config | grep -E 'PASSPORT_|STAFF_'` 核对，确认 `PASSPORT_CLIENT_SECRET` 非空，且来自 secrets 文件、不在仓库里。

2. 重启 web。启动时登记目录：日志出现 `passport permission catalog registered` 即成功，出现 `passport permission catalog registration failed` 则看其中的 `status` / `error` 排查。在 Passport 控制台的 shopping 应用下应能看到权限码和预设角色。
3. 目录登记成功后可以把 `PASSPORT_CATALOG_SYNC` 改回 `false`。切换到 `PASSPORT` 后每次启动都会登记，不需要这个开关。

## 3. 迁移命令

命令就是 shopping 镜像以 Spring profile `staff-import` 启动，照 `migrate` 角色的方式运行：执行一个子命令后退出，退出码即结果。它不跑 Flyway，也不开端口；读本库的 `admin_account`、`admin_role`、`admin_account_role`，经服务令牌（scope `rbac.import`、`rbac.read`）调用 Passport。

| 子命令 | 作用 | 退出码 |
|---|---|---|
| `--dry-run [--decisions=<文件>]` | 试运行，写报告，不改两边任何数据 | 0；Passport 不可用为 1 |
| `--execute [--decisions=<文件>] [--allow-post-cutover]` | 正式导入并写回 `idp_subject`，记切换时间。`PASSPORT` 模式下必须加 `--allow-post-cutover`，否则拒绝 | 0；有未决名单（409）或 `idp_subject` 冲突为 1；`PASSPORT` 模式不带该参数为 2 |
| `--verify` | 核对，输出差异清单 | 零差异 0，否则 1 |
| `--send-activations [--decisions=<文件>]` | 给需要设置密码的成员发激活邮件 | 0；任一封失败为 1 |
| `--clear-local-mfa [--confirm=CLEAR] [--force-window]` | 回滚窗口结束后清空本地 TOTP | 0；被拒为 1 |

参数错误退出码为 2。一次只能给一个子命令。

导入请求（`--dry-run`、`--execute`）的读取超时是 2 分钟，其余调用 5 秒（变更 5-#787）。终端只打印 `passport call failed status=0 error=unavailable` 时是连不上或超时：先确认 Passport 可达，再看映射文件是否很长。

### 3.1 怎么运行

镜像的 `ENTRYPOINT` 是 `sh -c "exec java …"`，`docker compose run` 后面的参数传不进 Java，所以要覆盖入口。报告写到挂载目录，`--user` 让容器内的进程能写它：

```bash
set -a; . deploy/env/<env>.env; . ~/.config/yuanyuan/<env>.secrets; set +a
mkdir -p ~/staff-import && chmod 700 ~/staff-import

staff_import() {
  docker compose -p <project> run --rm --no-deps \
    --user "$(id -u):$(id -g)" \
    -v ~/staff-import:/staff-import \
    -e SPRING_PROFILES_ACTIVE=staff-import \
    --entrypoint sh migrate \
    -c 'exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher "$@"' staff-import "$@"
}

staff_import --dry-run
echo "exit=$?"
```

- 用 `migrate` 服务的镜像、库连接和密钥（`SHOP_DATA_KEY` 解密 TOTP 要用）。Passport 配置与报告目录（`STAFF_IMPORT_REPORT_DIR`，compose 默认 `/staff-import`）都来自 compose 的 `backend-env`；用不带这些变量的旧 compose 文件时，在 `run` 后逐个加 `-e STAFF_AUTH_MODE -e PASSPORT_ISSUER -e PASSPORT_CLIENT_ID -e PASSPORT_CLIENT_SECRET -e PASSPORT_APP_KEY -e STAFF_IMPORT_REPORT_DIR=/staff-import`（不带值的 `-e` 取当前 shell 的值）。
- 报告目录建为 700、报告文件为 600（文件系统不支持时记一条 WARN）。生产主机上把 `docker compose -p <project>` 换成 `scripts/deploy-prod.sh` 用的 `docker compose --profile app --profile obs`（见 `prod-docker.md`）。
- 报告在宿主机的 `~/staff-import/report-<UTC 时间>-<子命令>.json`。

### 3.2 敏感数据

- 导入请求里有密码哈希（Argon2 原串，Passport 加 `{argon2}` 前缀）和 TOTP 密钥。TOTP 密钥只在命令进程的内存里解密，经 TLS 直接发给 Passport。
- 密码哈希和 TOTP 密钥不写日志、终端和报告文件。
- 终端和日志里的邮箱一律掩码，因为容器 stdout 会进日志系统。
- 报告文件只含 Passport 返回的报告和本地计数，其中有**完整邮箱**，处理重合名单要用。报告目录权限保持 700，迁移结束后删除。

### 3.3 导入哪些账号

- 导入全部 `break_glass = 0` 的账号，包括已停用的。停用账号在 Passport 是 `SUSPENDED` 成员。
- 应急账号（`break_glass = 1`）不导入。
- Passport 登录时建的影子账号也不导入。它们的密码哈希是占位串 `!passport`，人本来就在 Passport。
- 角色导入全部 `admin_role`，权限取库里的生产原值。
  - id 1–8、29–31 对应 Passport 预设角色：1 `admin`、2 `self_ops`、3 `warehouse`、4 `cs`、5 `finance`、6 `compliance`、7 `cs_lead`、8 `ops`、29 `legal`、30 `technician`、31 `risk`。
  - 其他角色在 Passport 新建为自定义角色 `local-<id>`。
  - 本地权限并集里有 `system:account` 的人另得 `members_admin`，有 `system:role` 的另得 `roles_admin`。

## 4. 试运行与映射文件（规格 §8 第 3–4 步）

1. **先处理本地已停用的人。** 切换后，对账以 Passport 为准：Passport 里是 `ACTIVE` 的成员会被同步成本地 `ACTIVE`。
   - 列出本地停用账号：`SELECT id, status, idp_subject FROM admin_account WHERE status = 'DISABLED' AND break_glass = 0;`。
   - 新建的账号会照本地状态导入为 `SUSPENDED`。
   - 要**关联到已有 Passport 账号**的人（`link`），导入只把成员资格设为 `SUSPENDED`，不动其 Passport 账号。导入后在 Passport 控制台核对：这些人的 shopping 成员资格必须是 `SUSPENDED`。
2. 试运行：

   ```bash
   staff_import --dry-run
   ```

   终端输出各类人数和未决名单（邮箱已掩码），完整名单看报告文件的 `passport` 部分：
   - `wouldCreate`、`wouldLink`、`wouldUpdate`：将新建、关联、更新（已导入过）的账号；
   - `collisions`：邮箱与已有 Passport 账号重合的人，`existingAdmin=true` 表示对方是 Passport 全局管理员，关联前须当面确认；
   - `invalid`：不合法的账号及原因，例如 `bad_password_hash`、`invalid_email`，或邮箱太长不能作用户名；
   - `undecided`：上面两类里还没决定的，正式导入会拒绝；
   - `presetDiffs`：各预设角色的生产权限与代码定义的差异，导入时以生产为准；
   - `presetProblems`：Passport 里找不到的预设键，说明目录没登记，回第 2 节；
   - `roleMapping`：本地角色 → Passport 角色键；
   - `needsActivation`：没有可用密码的人。`must_change_password = 1` 的不导入临时密码，切换时发激活邮件。
3. 写映射文件 `~/staff-import/decisions.txt`，每个未决邮箱一行：

   ```text
   # 同一人，关联到其已有 Passport 账号
   alice@example.com link alice
   # 暂不迁移，之后人工处理
   bob@example.com skip
   # 邮箱不能作用户名时指定用户名
   very.long.address@example.com rename vlong
   ```

   空行和 `#` 开头的行忽略；同一邮箱出现两次、动作不认识时，命令退出码为 2。
4. 带映射文件再试运行，直到 `undecided=0`、`presetProblems=0`：

   ```bash
   staff_import --dry-run --decisions=/staff-import/decisions.txt
   ```

## 5. 正式导入与核对（规格 §8 第 5–6 步）

1. 正式导入：

   ```bash
   staff_import --execute --decisions=/staff-import/decisions.txt
   ```

   - Passport 返回 409（有未决名单）时什么都不写，终端列出未决名单，退出码 1。回第 4 节补映射文件。
   - 成功后按返回的 `externalId → sub` 写本地 `admin_account.idp_subject`。
   - 导入可以重跑。Passport 按 `externalId` 幂等；本地已写的相同 `sub` 跳过。
   - 本地已有**不同**的 `sub`，或该 `sub` 已属别的账号时，记为冲突，不覆盖，退出码 1。终端列出账号 ID，人工查明后再重跑。
   - 没有冲突时，把本次时间记为切换时间（`staff_reconcile_state` 中 `job = 'user.staff-import.cutover'`），回滚窗口从它算起。**每次成功的 `--execute` 都会刷新这个时间**，所以切换当天要按第 6 节第 1 步再跑一次。
   - **切换之后（`STAFF_AUTH_MODE=PASSPORT`）不要再随手 `--execute`。** 导入以本地冻结的快照为准：切换后在 Passport 做的角色和成员状态变更会被覆盖回去，切换时间也被刷新成现在（30 天回滚窗口重新计、`--clear-local-mfa` 随之推迟）。命令在 `PASSPORT` 模式下默认拒绝（退出码 2），确需重导时先在 Passport 导出这段时间的变更，再加 `--allow-post-cutover` 执行，事后补做那些变更。
2. 核对：

   ```bash
   staff_import --verify
   ```

   对每个已关联（`idp_subject` 非空）的本地账号，查 Passport 单成员接口，比较四项（不是 Passport 成员的记为差异 `membership`）：
   - `status`：Passport 账号启用且成员资格 `ACTIVE` 记为 `ACTIVE`，其余记为 `DISABLED`（与对账规则相同），与本地比较；
   - `email`：忽略大小写；
   - `roles`：本地角色按第 3.3 节映射出的角色键，与 Passport 成员的角色键比较；
   - `permissions`：Passport 侧并集与本地并集比较。

   Passport 的服务接口只返回成员的角色键，不返回权限，所以 Passport 侧并集是用成员的角色键反查本地角色权限算出来的。导入时 Passport 用本地生产权限原值写入了这些角色，因此这样算是成立的。

   预设角色内容另做检查：导入开关打开时，命令再做一次只含角色的试运行，任一预设角色的 `presetDiffs` 不为空就记为差异。导入开关关闭时这项跳过，终端显示 `presetContent=skipped`。

   两边人数：命令翻页取 Passport 上 shopping 的全部成员（终端 `passportMembers=`）。`sub` 不是任何本地账号 `idp_subject` 的成员记为差异 `passport_only`，只显示 `sub` 前 8 位。这些人切换后能进后台，本地却没有对应的人，须在 Passport 控制台查明后移除，或确认后在本地补账号。启用 RBAC 不会自动加成员，正常迁移后不应有这类差异。

   未关联的本地账号（`skip` 的人）只计数，不算差异。

   终端每条差异一行，格式为 `account=<ID> <项>: local=… passport=…`，同时写进报告。**必须零差异（退出码 0）才能切换。**

## 6. 切换（规格 §8 第 7 步、§9）

选低峰时段，提前通知员工："需要重新登录一次，用原来的邮箱、密码和验证器"。

1. 切换前再跑一次导入和核对，把切换时间刷新到当天：

   ```bash
   staff_import --execute --decisions=/staff-import/decisions.txt && staff_import --verify
   ```

2. 设 `STAFF_AUTH_MODE=PASSPORT`，重新部署 web 与 worker。生产用 `scripts/deploy-prod.sh`；dev 和 staging 用 `docker compose … up -d --no-build --force-recreate web worker`。
   - 切换前建的本地会话不再有效：会话存在 Redis，重新部署不会清掉它们，由 web 在每个 `/api/admin` 请求上复核会话的登录方式——`PASSPORT` 模式下只认 Passport 会话和应急会话，其余的本地会话（包括本分支之前建的、没有登录方式标记的会话）在下一次请求时被吊销并返回 401，员工经 Passport 重新登录一次。迁移时 `skip` 的人因此也进不来了，要先在 Passport 补上。
   - 日志里会看到 `staff session from another sign-in mode revoked`，每个仍在线的旧会话一条。
   - 本地 `admin_account`、`admin_role`、`admin_account_role` 从此冻结，后台的账号和角色写操作返回 409，改动都去 Passport 做。
3. 核对：`curl -s https://admin.{base}/api/admin/v1/auth/config` 返回 `"mode":"PASSPORT"`；找一个员工走一遍登录和主要菜单；在 Passport 停用一个测试成员，确认其会话立即失效。
4. 给需要设置密码的人发激活邮件，这一步必须在导入开关关闭之前做：

   ```bash
   staff_import --send-activations --decisions=/staff-import/decisions.txt
   ```

   - 命令先做一次不带密钥的试运行，取 `needsActivation` 名单，再逐个调用 `POST …/members/{sub}/activation`。
   - Passport 回答 `activation_not_needed` 的计为已处理。
   - 可以重跑。
5. 关闭 Passport 导入开关：`PASSPORT_RBAC_IMPORT_ENABLED=false`，然后重启 Passport。
6. 记录切换时间、`--verify` 的报告文件名，写到运维台账。

**切换后的注意事项**

- 对账每 15 分钟一次，以 Passport 为准。在 Passport 停用的人，本地也会被停用。反过来，本地已停用、而 Passport 里仍为 `ACTIVE` 的人会被同步回 `ACTIVE`（见第 4 节第 1 步）。
- 关闭应急开关不会结束正在进行的应急会话（见下文"应急账号"第 1、4 节）。要立刻让应急会话下线，先对该账号"重置凭证"（"应急账号"第 2 节：后台"员工账号"页的"应急账号"一节）。

## 7. 回滚（30 天内）

回滚就是切回本地登录，只在回滚窗口内（最后一次成功的 `--execute` 之后 30 天）可用。

1. 设 `STAFF_AUTH_MODE=LOCAL`，按第 6 节第 2 步的方式重新部署 web 与 worker。员工立即可以用原密码和原验证器在本地登录。
   - 仍在线的 Passport 会话在下一次请求时被吊销并返回 401（权限来自 Passport 授权，而回滚后事件接收与对账都已停止），员工在本地重新登录。应急会话在 `LOCAL` 模式下也是本地会话，不受影响。
2. 代价：
   - 本地角色是切换时的快照，切换后在 Passport 做的角色变更不会带回来；
   - 切换后新加的员工没有本地密码，要由管理员在本地"重置凭证"；
   - 在 Passport 改过密码的员工，回滚后要用旧密码。
3. `idp_subject` 保留不动。重新切到 `PASSPORT` 时，从第 5 节第 1 步重来：先 `--execute`，再 `--verify`。
   - 第 6 节第 5 步已关闭导入开关，重跑前要在 Passport 重新打开 `PASSPORT_RBAC_IMPORT_ENABLED=true` 并重启，否则导入返回 404。用完再关。
   - 重跑 `--execute` 以本地为准：切换期间在 Passport 改过的成员角色和成员状态，会被本地快照覆盖回去。重跑前先在 Passport 导出这段时间的变更，切回后再补做。此时已是 `LOCAL` 模式，不需要 `--allow-post-cutover`。

## 8. 清理本地 TOTP（30 天后）

窗口结束后，清空所有 `break_glass = 0` 账号的 `mfa_secret_enc`。应急账号的 TOTP 保留，角色表不动。**清理之后不能再回滚到本地登录。**

清理范围包括没有迁移的账号（映射文件里 `skip` 的人，`idp_subject` 为空）：他们的本地 TOTP 同样被清空，之后在 Passport 迁移他们时没有 TOTP 可导入，首次登录 Passport 时重新绑定。需要保留的，先迁移完再清理。

切换后补迁 `skip` 的人，优先在 Passport 控制台直接邀请或添加（他们首次登录时按邮箱关联到本地账号）。**不要为此重跑 `--execute`**：那会按本地冻结快照重导全部人，覆盖切换后在 Passport 做的角色与状态变更，并把切换时间刷新成现在，30 天窗口重新计、本节的清理随之推迟。命令在 `PASSPORT` 模式下默认拒绝 `--execute`；确需重导时见第 5 节第 1 步的 `--allow-post-cutover` 说明。

命令执行时写一条审计 `system:account:mfa-clear`（操作者 SYSTEM，`detail` 含清空的账号数、`forceWindow` 与切换时间），与清空在同一事务内。每次成功的 `--execute` 也写一条汇总审计 `system:account:import`（新建、关联、更新、跳过的人数与 `idp_subject` 写入情况）。在后台"系统设置 / 审计日志"按动作查。

```bash
# 交互：命令先显示记录的切换时间，提示后输入 CLEAR
staff_import --clear-local-mfa
# 非交互
staff_import --clear-local-mfa --confirm=CLEAR
```

以下情况命令拒绝执行，退出码为 1：

- `STAFF_AUTH_MODE` 不是 `PASSPORT`。`LOCAL` 模式下清空 TOTP，等于让任何知道密码的人重新绑定验证器。
- 没有切换时间记录，或距最后一次成功的 `--execute` 不满 30 天。
- 确认字样不是 `CLEAR`。

`--force-window` 跳过 30 天检查，只在切换时间记录丢失时使用（例如在另一个库上执行过导入），并须先核对第 6 节第 6 步台账里的切换时间。

清理后核对：

```sql
SELECT break_glass, COUNT(*) AS total, SUM(mfa_secret_enc IS NOT NULL) AS with_totp
FROM admin_account GROUP BY break_glass;
```

应为：`break_glass = 0` 的 `with_totp` 为 0；应急账号的不变。最后删除 `~/staff-import` 下的报告与映射文件。

## 美国站正式环境（5-#1060，2026-12-27）

用户 2026-12-27 决定正式后台在彩排阶段就切到 Passport。此时没有员工账号，**不做第 3–5 节的导入**，也不打开 Passport 的导入开关。非密钥项已在 `prod.env`。

1. **登记**（Passport 全局管理员本人）：登录 https://passport.yangdy.com ，在该页面的开发者工具控制台粘贴执行。它登记应用和客户端（要求二次验证，不开一键登录）、绑定并启用权限管理，弹窗显示一次客户端密钥。

   ```js
   (async () => {
     const csrf = await (await fetch('/api/csrf')).json();
     const send = async (method, path, body) => {
       const r = await fetch(path, { method, headers: { 'Content-Type': 'application/json', [csrf.headerName]: csrf.token }, body: JSON.stringify(body) });
       const j = await r.json().catch(() => ({}));
       if (!r.ok) throw new Error(`${path} ${r.status} ${j.error || ''} ${j.message || ''}`);
       return j;
     };
     const app = 'shopping-us', client = 'shopping-admin-us', admin = 'https://admin.vsgoods.com';
     const apps = await (await fetch('/api/admin/applications')).json();
     if (!apps.some((a) => a.appKey === app)) {
       await send('POST', '/api/admin/applications', { appKey: app, name: '美国站正式后台', schemaKey: 'empty-v1', enabled: true });
     }
     const created = await send('POST', '/api/admin/clients', {
       name: client, type: 'CONFIDENTIAL_WEB', requirePkce: true, mfaPolicy: 'REQUIRED',
       authorizationGrantTypes: ['authorization_code', 'client_credentials'],
       scopes: ['openid', 'profile', 'email', 'permissions', 'rbac.catalog', 'rbac.read'],
       redirectUris: [`${admin}/api/admin/v1/auth/passport/callback`],
       postLogoutRedirectUris: [`${admin}/login`],
       eventEndpoint: `${admin}/api/admin/v1/auth/passport/events`,
     });
     prompt('登记成功。复制这个密钥（只显示一次）', created.clientSecret);
     await send('PUT', `/api/admin/clients/${client}/profile-policy`, { appKey: app, readableFields: [], legacyChunfeng: false });
     await send('PUT', `/api/admin/apps/${app}/rbac`, { enabled: true, requireMembership: true });
     console.log('全部完成');
   })().catch((e) => console.error('没有完成：', e.message));
   ```

2. **存密钥**（本人，在 vs 的终端）：密钥不进仓库、不发到聊天里。

   ```bash
   ssh -t shop@shop-prod 'bash -c "read -rsp 粘贴密钥后回车: s; { echo; echo PASSPORT_CLIENT_SECRET=\$s; } >> ~/.config/yuanyuan/prod.secrets; echo; echo 已保存"'
   ```

3. **应急账号**：切换前按“应急账号”第 1 节把 `ops@vsgoods.com` 设为 `break_glass = 1`。
4. **Cloudflare Access**：`admin.vsgoods.com` 在彩排期间由 Access 挡住，要给路径 `/api/admin/v1/auth/passport/events` 单独放行，否则账号变更推送进不来，只能靠 15 分钟对账。
5. **切换**：在主机 `prod.secrets` 追加 `STAFF_AUTH_MODE=PASSPORT`，用含 5-#1060 的版本重新部署。web 日志出现 `passport permission catalog registered` 即权限目录已登记。
6. **加成员**：在 Passport 控制台的“美国站正式后台”应用下把员工加为成员并给角色，再从 https://admin.vsgoods.com/login 登录。
7. **退回**：删掉 `STAFF_AUTH_MODE` 那一行，重新部署。

彩排结束清空数据库后，第 3、5 步要重做；Passport 里的应用、客户端和成员不受影响。

## 应急账号

`PASSPORT` 模式下，员工统一经 Passport 登录。Passport 不可用时，最后的手段是本地应急账号（规格 §7.8）：

- 开关：`shop.auth.break-glass.enabled`，环境变量 `STAFF_BREAK_GLASS_ENABLED`，默认 `false`。
- 开关关闭时，本地 `/auth/login`、`/auth/mfa/enroll`、`/auth/password` 对所有人返回 404。
- 开关开启后，本地登录只接受 `admin_account.break_glass = 1` 的账号，仍要求密码 + TOTP。
  - 其他账号即使密码与 TOTP 都正确，也得到与密码错误相同的 `AUTH_LOGIN_FAILED`，不会暴露谁是应急账号。
- 会话绝对时长 2 小时，空闲 30 分钟。到时须重新登录。
- `/session` 返回 `breakGlass: true`，后台顶部持续显示红色告警条。
- 权限来自本地 `admin_role` 与 `admin_account_role`。切换到 Passport 后这两张表冻结，只为应急账号保留。
- 每次应急登录（含首次绑定 TOTP 即登录）都会：
  - 写审计 `operation_log`，动作 `system:break-glass:login`，目标为该账号，带来源 IP；
  - 给 `shop.auth.break-glass.notify`（环境变量 `STAFF_BREAK_GLASS_NOTIFY`，逗号分隔）的每个邮箱发一封邮件，模板 `BREAK_GLASS_LOGIN`。
    - 内容：时间（UTC 与洛杉矶）、账号掩码与账号 ID、来源 IP。
    - 通知邮箱为空时不发信，只在日志中记一条 WARN（`break-glass login without notification recipients`）。生产环境必须配置。
- 每次重置应急账号的凭证（见第 2 节）也给同一组邮箱发一封邮件，模板 `BREAK_GLASS_RESET`：时间、账号掩码与账号 ID、操作人 ID、来源 IP。重置人拿到初始密码后可以自己绑定 TOTP，这个凭证在 Passport 管控之外，所以每次都通知。
- 应急账号不迁移到 Passport，也不会被关联到 Passport 主体（`idp_subject` 保持为空）。`LOCAL` 模式下应急账号与普通账号没有区别。

建议保留 1 到 2 个应急账号，由不同的人保管，人选由用户确定（计划 Task 10 记入 `docs/handoff.md`）。

### 1. 指定应急账号

只能通过运维 SQL 设置（后台没有入口）。在生产库执行前，先在 staging 演练一遍。

1. 选定账号。优先用切换前就在用、已绑定 TOTP 的本地账号；新建账号须在切换前、`LOCAL` 模式下建好并完成首次登录。

   ```sql
   SELECT id, login_email, status, idp_subject, break_glass, mfa_secret_enc IS NOT NULL AS has_totp
   FROM admin_account WHERE login_email = '<应急账号邮箱>';
   ```

   要求 `status = 'ACTIVE'` 且 `idp_subject IS NULL`。已关联 Passport 的账号不要设为应急账号，应另建一个。

2. 设为应急账号：

   ```sql
   UPDATE admin_account
   SET break_glass = 1, updated_at = UTC_TIMESTAMP(3), version = version + 1
   WHERE id = <账号 ID> AND idp_subject IS NULL;
   ```

3. 给它本地角色。应急时通常需要能处理订单、支付与配置，按最小够用原则选择：

   ```sql
   -- 角色列表
   SELECT id, name, permissions FROM admin_role ORDER BY id;
   -- 授予（account_id, role_id 为主键，重复执行无害）
   INSERT IGNORE INTO admin_account_role (account_id, role_id) VALUES (<账号 ID>, <角色 ID>);
   -- 核对
   SELECT r.id, r.name FROM admin_account_role ar JOIN admin_role r ON r.id = ar.role_id WHERE ar.account_id = <账号 ID>;
   ```

   `PASSPORT` 模式下后台的角色分配接口返回 409，只能用 SQL 改。改完后该账号须重新登录才拿到新权限。

4. 记录到运维台账：账号 ID、保管人、角色、设置日期。

取消应急账号：`UPDATE admin_account SET break_glass = 0, updated_at = UTC_TIMESTAMP(3), version = version + 1 WHERE id = <账号 ID>;`。这条 SQL 不会清除它已登录的会话，会话最迟 2 小时到期。需要立即下线时，先按第 2 节在后台对它"重置凭证"（同时清除其全部会话），再执行这条 SQL。取消标记后就不能再在 `PASSPORT` 模式下本地重置它。

### 2. 凭证

- 应急账号仍要密码 + TOTP。凭证丢失时，在后台"员工账号"页（`https://admin.{base}/system/accounts`）的"应急账号"一节对该账号点"重置"（接口 `POST /api/admin/v1/system/accounts/{id}/reset`）。
  - 谁能做：会话权限里有 `system:account` 或 `*` 的人。`PASSPORT` 模式下 Passport 目录里没有 `system:account`，所以实际是 Passport 上 shopping 的 `admin` 角色（`*`）成员，或本地角色带 `system:account` 的应急会话（如本地"超级管理员"角色）。
  - 怎么进页：`PASSPORT` 模式下菜单"系统设置 / 员工账号"跳到 Passport 控制台；直接打开上面的地址，页面上方是"已迁到 Passport 管理"说明，下方是"应急账号"一节（只列 `break_glass = 1` 的账号）。没有上述权限的人看不到这一节。
  - `PASSPORT` 模式下，只有应急账号允许本地重置，其他账号返回 409。
  - 每次重置都给 notify 邮箱发 `BREAK_GLASS_RESET` 邮件（见上文）。
- 重置后，保管人用初始密码登录，先绑定 TOTP（绑定成功即登录，也算一次应急登录），再按提示修改密码。
  - 应急会话可以使用本地改密（`/auth/password`），非应急会话在 `PASSPORT` 模式下仍为 404。
- 密码与 TOTP 恢复方式由保管人各自保管，不放在共享位置。

### 3. 开启（Passport 不可用时）

1. 确认 Passport 确实不可用，并在值班群说明原因（按 `oncall.md` 开事件）。
2. 修改所在环境的配置：

   ```bash
   # deploy/env/<env>.env（或宿主机的 ~/.config/yuanyuan/<env>.secrets）
   STAFF_BREAK_GLASS_ENABLED=true
   STAFF_BREAK_GLASS_NOTIFY=security@<域名>,oncall@<域名>   # 生产必须非空
   ```

3. 重启 web 使配置生效。开关只在启动时读取，没有在线开关：
   - 生产 Docker 主机：重新部署当前版本（`scripts/deploy-prod.sh`，见 `prod-docker.md`）；
   - dev / staging：先加载环境（`set -a; . deploy/env/<env>.env; . ~/.config/yuanyuan/<env>.secrets; set +a`），再执行 `docker compose -p <project> --profile app up -d --no-build --no-deps --force-recreate web`。
4. 核对：`curl -s https://admin.<域名>/api/admin/v1/auth/config`，应返回 `"mode":"PASSPORT"` 且 `"breakGlass":true`；登录页出现"应急登录"表单。
5. 保管人用应急账号登录。通知邮箱应在一分钟内收到 `Break-glass sign-in` 邮件。

### 4. 用完关闭

1. 处理完毕后，应急账号退出登录。关闭开关**不会**结束已登录的应急会话（它们最迟 2 小时到期）；保管人没能退出登录时，先按第 2 节在后台"员工账号 / 应急账号"对该账号"重置凭证"，清除它的全部会话。
2. 把 `STAFF_BREAK_GLASS_ENABLED` 改回 `false`，并按第 3 节第 3 步重启 web。
3. 核对 `/api/admin/v1/auth/config` 返回 `"breakGlass":false`，本地 `/api/admin/v1/auth/login` 返回 404。
4. 在后台"系统设置 / 审计日志"按动作 `system:break-glass:login` 查本次的登录记录，并查该账号期间的操作，写进事件复盘（`oncall.md`，3 个工作日内）。
5. 若密码或 TOTP 在处理中经过他人之手，按第 2 节在后台"员工账号 / 应急账号"重置凭证，把初始密码交给保管人重新绑定。

### 5. 每季度演练

每季度在 staging 演练一次，确认账号、凭证、开关与通知都可用。记录写到 `docs/uat/break-glass-drill-<日期>.md`。

1. 核对台账中的应急账号仍为 `ACTIVE`、`break_glass = 1`、`idp_subject IS NULL`，角色符合预期（第 1 节的查询）。
2. 确认 staging 的 `STAFF_BREAK_GLASS_NOTIFY` 指向演练接收邮箱。
3. 开关关闭时，用应急账号尝试本地登录：应为 404。
4. 按第 3 节开启并重启，核对 `/auth/config`。
5. 用一个普通（非应急）账号尝试本地登录：应为 `AUTH_LOGIN_FAILED`。
6. 每个保管人用自己的应急账号登录，分别核对：
   - 页面顶部显示红色告警条，`/api/admin/v1/session` 返回 `breakGlass: true`；
   - 权限与本地角色一致；
   - 审计日志有一条 `system:break-glass:login`，IP 正确；
   - 每个通知邮箱收到邮件，时间、账号掩码、IP 正确，邮件里没有完整邮箱；
   - `auth_session.expires_at` 为登录时间加 2 小时：
     `SELECT created_at, expires_at FROM auth_session WHERE account_type = 'ADMIN' AND account_id = <账号 ID> ORDER BY id DESC LIMIT 1;`。
7. 走一遍重置路径：用一个持 `*` 的 Passport 会话（或第 6 步里带本地管理员角色的应急会话）打开 `/system/accounts`，确认"应急账号"一节列出且只列出台账中的应急账号；对演练专用的应急账号点"重置"，确认它的会话立即失效、每个通知邮箱收到 `Break-glass credentials reset` 邮件（操作人 ID、IP 正确，无完整邮箱），然后由保管人用初始密码重新绑定。
8. 按第 4 节关闭并重启，确认本地登录恢复为 404。
9. 记录结论、问题与后续行动。凭证失效的，当场按第 2 节重置。

生产环境不做演练。每次发布前核对生产配置：`STAFF_BREAK_GLASS_NOTIFY` 非空，`STAFF_BREAK_GLASS_ENABLED` 为 `false`。

## 9. 预发演练清单（计划 Task 11 第 3 步）

前提：Passport 预发已部署 Passport 计划的全部任务（含单成员接口），且本仓库本分支已部署到 staging。**部署 staging 须用户批准。** 域名换成 staging，各步命令见上文相应章节。记录写到 `docs/uat/passport-staff-login-<日期>.md`（模板 `docs/uat/passport-staff-login-2026-11-15.md`，状态“待执行”）。

1. 登记客户端（第 1 节），回调、退出回跳、事件地址用 staging 域名。
2. 以 `PASSPORT_CATALOG_SYNC=true` 启动一次，登记目录（第 2 节）。
3. 迁移：`--dry-run`；决定重合名单；`--execute`；`--verify`，要求零差异（第 4–5 节）。
4. 切换到 `PASSPORT`（第 6 节）。
5. 按 `docs/uat/role-walk-2026-11-14.md` 把每个预设角色走一遍。
6. 在 Passport 改一个人的角色，确认他 1 分钟内被要求重新登录且菜单变化。
7. 关掉事件地址，再在 Passport 停用一人，确认 20 分钟内对账生效；同样在事件关闭时改另一个人的角色（成员的角色键），确认 20 分钟内他被要求重新登录且菜单变化。改**角色内容**（某个角色的权限）在事件关闭时不会生效，见下文"已知限制"第 1 条。
8. 开启应急模式，用应急账号登录（“应急账号”第 3 节），确认红色告警条、审计与通知邮件；用完关闭。
9. 切回 `LOCAL`，确认员工能用原凭证登录（第 7 节）；再切回 `PASSPORT`。

## 已知限制

1. **角色内容的变更只经事件生效（偏离规格 §12 第 4 条）。** 对账按成员的 `updatedAt` 增量拉取，并比较影子账号上记下的"角色键 + 状态"指纹（`admin_account.passport_access_fp`）：停用、恢复、改成员的角色键，事件关闭时也在 20 分钟内删会话；只是 `updatedAt` 变化（如外部 ID 回写）不删。但在 Passport 编辑一个角色的权限（`role.update`）不改成员的 `updated_at`，对账看不到，事件推送关闭或积压时，持有该角色的人在会话到期前（最长 12 小时）仍按旧权限。事件不可用期间不要编辑角色内容；必须编辑时，编辑后在 Passport 把受影响成员的角色改动一次（或暂停再恢复），或等事件恢复。
2. **指纹基线。** 登录时按 ID Token 的 `authz.roles` 记基线（已有基线不覆盖）；对账第一次看到某成员时只记基线、不删会话。迁移 `V202612228951` 清掉了对账游标，上线后第一轮全量拉取给所有影子账号记上基线。基线建立之前发生的角色变更（例如 ID Token 不带 `authz.roles` 的登录之后、下一轮对账之前）在事件关闭时会漏掉，直到下次登录。
3. **首次登录与事件的竞争（M2）。** 某人第一次经 Passport 登录、影子账号还没建好时到达的安全事件找不到影子账号，按"留给对账"处理（202，不写删会话标记）。若这个事件是停用，对账 15–20 分钟内补上；若只是改角色，这次登录建的会话保持旧权限，直到下次登录（最长 12 小时）。窗口只有换令牌加取 userinfo 的时间。
4. **`PASSPORT` 模式下的初始管理员（M4）。** 空库启动时 `bootstrapIfEmpty` 仍会建本地管理员账号（role 1）。它在 `PASSPORT` 模式下不能本地登录，之后若同邮箱的人经 Passport 登录会按邮箱关联到它，权限仍只来自 Passport 授权，无害；新环境如不需要，切换后可用 SQL 停用。
5. **登录页依赖 `/auth/config`（M6）。** 本分支起后台登录页（含 `LOCAL` 模式）先读 `/api/admin/v1/auth/config` 决定显示哪种登录；读不到时显示错误而不是表单。后端与前端必须一起发布，发布说明里注明。
6. **会话按登录方式复核。** 切换或回滚之后，另一种登录方式建的会话在下一次请求时被吊销（第 6 节第 2 步、第 7 节第 1 步）；`LOCAL` 模式下应急标记没有意义，应急会话就是本地会话。
7. **合并前的编号整理（I1、I6，2026-11-15 已完成）。** 合并到上游时本分支设计变更为 `5-#785`，本地 main 的 vsmall.cc 变更改为 `5-#786`（上游 #781–#784 已占）；本地提交以 cherry-pick 逐片合入（squash），不带 merge 提交。迁移已改为 `V202612228801` / `8851` / `8901` / `8951`（上游已用 8601、8602）；已执行过旧版本号（8601、8651、8701）的库（本机 compose、共享 dev）要 `flyway repair` 或重建。


## 脚本登录（PASSPORT 模式下的自动化，2026-11-27）

切到 `PASSPORT` 后本地 `/auth/login` 返回 404，靠本地口令 + TOTP 登录后台的脚本都会失败。每日合成流量（`scripts/ops/synthetic-traffic.py`）、B2B 验收（`scripts/b2b/b2b_flows.py`）、站点发布演示（`scripts/demo/b2b/catalog_publish.py`）与演示数据（`scripts/ops/seed-demo-catalog.py`，键 `SEED_PASSPORT_ACCOUNT`）已改为：后台 `/auth/config` 是 `PASSPORT` 时，用 `scripts/lib/passport_login.py` 经授权码流程登录（口令 → TOTP → 回调），不需要浏览器。

- **测试员工**：在 Passport 建，用户名 `walk-<角色>`，邮箱 `walk-<角色>@voyageseekllc.com`，加入本环境应用（staging 为 `shopping-staging`）并各给一个预设角色；B2B 验收另需 `walk-b2b-sales2`（第二个业务员）。加敏感角色时 Passport 要求操作人 5 分钟内重新认证（口令 + 动态码或通行密钥）。
- **首次绑定 TOTP 要在浏览器里做一次**（Passport 不允许脚本自己绑定第一个二次验证因素）：用该账号登录一次后台，按提示绑定验证器并确认恢复码，把密钥写回账号文件。
- **账号文件**：缺省 `~/.config/yuanyuan/staging-walk-staff.json`（环境变量 `PASSPORT_STAFF_FILE` 可改），权限 600，格式 `{"<键>": {"username", "password", "totp", "email"}}`，键为角色名（`admin`、`cs`、`b2b_sales`、`b2b_sales2`、`b2b_lead` 等）。合成流量在 vs 上执行，vs 上同样放一份。
- **选哪个账号**：合成流量用 `SYNTHETIC_PASSPORT_ACCOUNT`（缺省 `admin`），B2B 两个脚本用 `B2B_PASSPORT_ADMIN`（缺省 `admin`）；`b2b_flows.py` 的「建员工」一步在 PASSPORT 模式下改用 `b2b_sales`、`b2b_sales2`、`b2b_lead` 三个现成账号，不在后台建号、结束不停用。
- **未改的**：`scripts/b2b/chat_walk.mjs`、`browser_walk.mjs`（浏览器走查）与 `scripts/ops/` 下的初始化、对账修复、清理脚本仍用本地登录，只能在 LOCAL 模式（dev）用；生产切 Passport 前要改（见 `docs/handoff.md`）。
- **一键登录测试账号（用户 2026-12-24 要求，取代原先“不做扮演令牌”的决定）**：Passport 管理员在“用户管理”里点“一键登录”，以打开了“测试账号”开关的员工（如 `walk-admin`）登录测试站后台，不用其密码和动态码。只对打开了开关的客户端有效，正式环境的客户端不要打开；ID Token 带 `act`（操作的管理员），Passport 每次登录写审计。规则见 Passport 仓库 `docs/app-rbac.md` 第 4.5 节，中国站测试站的设置步骤见 `docs/runbook/cn-staging-m6.md` 第 1.4 节第 6 步。脚本登录仍用上面的方式。

## 权限快照与新员工（变更 5-#788）

PASSPORT 模式下本地角色表冻结。员工每次经 Passport 登录时，后台把 ID Token 的权限记在 `admin_account.passport_permissions`；B2B 商机分派与转交、聊天坐席、客服队列成员、引流负责人、AI 日报收件人等“按权限找员工”的地方读这份快照。

- **新员工要先登录一次**才会出现在这些名单里（在 Passport 加入应用并分配角色后，请他登录一次后台）。
- **改了角色**：对账（15 分钟）或安全事件发现后删会话并把快照置为空，重新登录后按新角色重写；这期间他不会被分派。
- 迁移导入、切换后还没登录过的人沿用导入时的本地角色；应急账号始终用本地角色。

