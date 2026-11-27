# B2B 站点（VoyageSeek）运行手册

## 站点与构建

- 仓库 `yangdy-buji/voyageseek`，Pages 项目 `voyageseek`，生产分支 `master`，其他分支都是预览；`b2b` 分支固定地址 `https://b2b.voyageseek.pages.dev`（预览带 `x-robots-tag: noindex`）。
- 构建命令 `sh build.sh`（2026-11-24 起；此前是 `mkdir -p dist && cp *.html robots.txt sitemap.xml dist/ && cp -R assets zh dist/`，站点提交 `0ee3403` 的 `build.sh` 内容与它相同）。输出目录 `dist`。每个分支用自己的 `build.sh`，白名单拷贝，`*.md`、`*.json` 源文件不上线。
- 回退构建命令：先确认目标分支没有 `build.sh` 依赖，再在 Pages 设置里改回旧命令。
- 站点仓库每次推 `master` 先问用户。
- 站点构建按分支核对环境前缀：`master` 必须 `SNAPSHOT_PREFIX=prod/`，其他分支不得用 `prod/`，否则构建失败（线上保持上一版）。

### 构建额度

账号套餐用接口查不到（`subscriptions` 返回 403），按 **Free 档**安排：Pages 每月 500 次构建（整个账号所有项目合计，每次发布、预览推送都算一次）、同时只有 1 个构建，其余排队。正式站与 staging 预览在同一个项目里，共用这 500 次。

- 每次自动或手动发布是一次完整构建（重新下载并重编码全部图片，约 25 秒到几分钟）。自动发布有 5 分钟去抖，分散修改一天 20–30 次就会用掉当月额度；做演示、批量改内容时先攒着一起保存。本月用量看 Cloudflare 控制台 Workers & Pages → 项目 → Deployments。
- **额度用完的表现**：hook 仍返回 200，但没有新部署；所有发布 30 分钟后 `NOT_LIVE`（补触发也没用），随后可能有 `B2B_SITE_DRIFT`；召回的强制发布同样出不去，直到下月或升级。
- **额度用完时怎么办**：有召回要下架的，先到 Pages 控制台把站点**回退（Rollback）到不含该商品的部署**（回退不占构建额度，立即生效），没有这样的部署就在控制台加一条重定向规则把该商品页指到目录页；然后升级套餐或等下月，恢复后在后台手动发布一次，让站点回到库里的内容。没有召回的，关掉 `b2b.site-publish` 停止白等的重试，恢复后再打开。
- 升级到多并发（付费档）之前先确认：旧构建可能读到旧 `latest.json` 却晚于新构建完成、覆盖线上。10 分钟一次的漂移核对会告警，但升级前要评估。

## R2 与密钥（2026-11-24 建）

- 桶 `voyageseek-site`（ENAM）给 staging 与本机用，键带环境前缀 `staging/` 等。**正式用单独的桶 `voyageseek-site-prod`（上线时建）**，键仍带前缀 `prod/`：R2 令牌是桶级的，分开后 staging 的读写令牌写不到正式内容。上线时：建桶 → 建两个只限该桶的令牌（后端读写、Pages 只读）→ 后端值写 `prod.secrets`，Pages **生产**环境变量配 `R2_BUCKET=voyageseek-site-prod`、`SNAPSHOT_PREFIX=prod/` 与只读令牌。
- 前缀防呆三道：后端 `SHOP_ENV` 不是 `prod` 时用 `prod/` 前缀启动失败；`deploy-prod.sh --profile b2b` 预检要求 `prod/`；站点构建按分支核对（见上一节）。
- 两个账号令牌，都只限这个桶：`voyageseek-site backend rw`（读写，后端用）、`voyageseek-site pages ro`（只读，Pages 构建用）。
- 后端密钥与 deploy hook 地址在本机 `~/.config/yuanyuan/b2b-site.staging.secrets`（600）；Pages **预览**环境变量：`R2_ENDPOINT`、`R2_BUCKET`、`SNAPSHOT_PREFIX=staging/`、`R2_ACCESS_KEY_ID`、`R2_SECRET_ACCESS_KEY`（后两个为加密变量）。Pages **生产**环境变量还没有配，上线时再配（`R2_BUCKET=voyageseek-site-prod`、`SNAPSHOT_PREFIX=prod/`，另建密钥）。
- 轮换：在 Cloudflare 账号令牌页滚动对应令牌，R2 的 secret = 令牌值的 SHA-256 十六进制，access key = 令牌 id。

## Deploy hook

- `b2b-preview`（分支 `b2b`）。2026-11-24 实测：POST 返回 200，25 秒后 `https://b2b.voyageseek.pages.dev/build-info.json` 更新，`https://voyageseekllc.com/build-info.json` 仍为 404（未受影响）。
- 生产 hook（分支 `master`）上线时再建。地址等同密钥，不进仓库、日志与数据库。

## 后端配置（发布）

| 环境变量 | 说明 |
| --- | --- |
| `B2B_SITE_S3_ENDPOINT` | R2 的 S3 端点；为空 = 没配，后台发布报 `B2B_PUBLISH_DISABLED`，不影响启动 |
| `B2B_SITE_S3_PREFIX` | 环境前缀，staging 用 `staging/`、正式用 `prod/`；配了端点而它为空、或 `SHOP_ENV` 不是 `prod` 而它是 `prod/`，**启动失败**（防止不同环境写到一起） |
| `B2B_SITE_S3_ACCESS_KEY` / `B2B_SITE_S3_SECRET_KEY` | 只限本环境那个桶的读写令牌；配了端点而它为空则启动失败 |
| `B2B_SITE_S3_BUCKET` / `B2B_SITE_S3_REGION` | 缺省 `voyageseek-site` / `auto`；正式 `voyageseek-site-prod`（`deploy/env/prod-b2b.env`） |
| `B2B_SITE_URL` | 站点地址（staging 为 `https://b2b.voyageseek.pages.dev`），发布后读 `{地址}/build-info.json` 确认上线。**必须是最终地址**：探测不跟随重定向，填了会跳转的主机名（如 `www` 跳根域、http 跳 https）每次发布都会 `NOT_LIVE`；填之前 `curl -sI {地址}/build-info.json` 看到 200 而不是 301 / 308 |
| `B2B_PUBLIC_URL` | 给采购商的邮件链接（登录、确认）用的站点地址；空 = 用 `B2B_SITE_URL` |
| `SITE_DEPLOY_HOOK_VOYAGESEEK` | Pages deploy hook 地址，等同密钥 |

- 值放部署主机的 `~/.config/yuanyuan/{env}.secrets`（staging 在 vs 上，从 `b2b-site.staging.secrets` 抄过去，再加 `B2B_SITE_URL`），compose 透传给 web 与 worker：web 只用来判断“能不能发布”，上传与触发构建只在 worker。
- 功能开关 `b2b.site-publish` 默认关；参数 `b2b.publish.debounce-seconds`（300）、`b2b.publish.live-timeout-seconds`（900）。
- 真实 R2 冒烟（只写随机子前缀 `{prefix}_smoke-…/`，结束删除）：`set -a; . ~/.config/yuanyuan/b2b-site.staging.secrets; set +a; ./mvnw -pl modules/b2b -am package -Dtest=R2SiteStorageSmoke -Dsurefire.failIfNoSpecifiedTests=false`。升级 AWS SDK 后重跑（校验和行为会变；2026-11-24 用 SDK 2.57.4 通过，不需要改校验和设置）。

## 发布怎么走

1. 后台点“发布”只登记一条 `b2b_publish_run`（BUILDING、`building_at` 为空）；改了内容会自动排队：最后一次修改后安静 300 秒就发，一直在改时最早一次修改起 600 秒也发。线上商品的产品封禁（召回）是**强制发布**：不等去抖、不受回滚影响，失败后 5 分钟再试（后台状态 `forced`，库里 `b2b_publish_request.force_reason`）。
2. worker 每 30 秒一轮（任务 `b2b.site-publish`，可在「定时任务」手动执行）：一个只读事务里读完内容 → 生成快照并按站点契约校验 → 内容没变记 SKIPPED → 传图片与 `snapshots/{版本}.json` → 记下快照涉及的产品 → 更新 `latest.json`（记 `latest_at`）→ 调 deploy hook → WAITING_LIVE。钩子失败由同一条记录再试，共 3 次（隔 1、2 分钟），期间状态仍是 BUILDING，不从库里重建。
3. 任务 `b2b.site-live-check` 每分钟（有等待上线的发布时）读站点 `build-info.json`：版本一致 LIVE；进入等待上线 15 分钟后仍不一致，先自动补触发一次构建并重新计时，再过 15 分钟记 FAILED（NOT_LIVE）。记了失败的，只要 `latest.json` 还指着它，24 小时内上线了仍改成 LIVE。
4. 等待上线期间可以再发；新的写完 `latest.json` 后旧的记 FAILED（SUPERSEDED），不告警。
5. 回滚只能回到曾经上线过的快照版本：把 `latest.json` 指回旧快照并重新构建，库里的内容不变。旧快照涉及的产品里有封禁的、已查不到的、或不清楚涉及哪些的，回滚被拒（被拒不影响积压的自动发布）。`latest.json` 一切换就算数：清掉回滚执行前积压的待发布标记，钩子失败或进程中断也不会自动撤销。站点停在旧快照，直到：有会影响站点内容的修改（含封禁强制发布），或手动点“发布”——届时发出库里的全部最新内容，所以先改好内容再做别的修改。知识库草稿、停用或不完整的类目等不上站的修改不会撤销回滚（内容与回滚时相同，记 SKIPPED）。

## 发布失败

告警 `shop-b2b-site-publish-failed`（P2，worker 日志 `B2B_SITE_PUBLISH_FAILED run=… trigger=… reason=…`）。线上**可能**仍是上一版（`latest.json` 已切换而没确认上线的，也可能稍后上线），官网不受影响。**先看有没有封禁的产品等着下架**（后台状态 `forced`，或下面第二条查询 `force_reason` 非空）：有就是召回没生效，按本节末尾立即处理。然后看后台「B2B → 站点发布」的发布记录，或查库：

```sql
SELECT id, trigger_type, status, snapshot_version, fail_reason, latest_at, hook_attempts, requested_at, building_at, waiting_at FROM b2b_publish_run ORDER BY id DESC LIMIT 10;
SELECT dirty, dirty_since, force_reason, generation, updated_at FROM b2b_publish_request;
```

| 分类 | 含义 | 处理 |
| --- | --- | --- |
| `EMPTY_CATEGORIES` / `EMPTY_LISTINGS` | 没有启用且完整的类目 / 没有可上站的商品 | 站点拒绝空目录，所以不发；补内容后会自动再发。**从没发布过的站点记 SKIPPED，不算失败、不告警**（首次导入、只有草稿时属正常）。唯一的商品被封禁时站点上仍是它，按本节末尾处理 |
| `MEDIA_UNAVAILABLE` | 图片对象读不到、超过 15 MB 或上传中变了（说明里是对象 key） | 核对对象存储；换图后自动再发 |
| `MEDIA_INVALID` | 文件真实类型不是 webp / jpg / png | 重新上传正确的图片 |
| `INVALID_SNAPSHOT` | 不符合站点契约（说明里是字段或规则，如 slug 重复、跳转撞页面）或超过 20 MB | 改对应内容；契约在站点仓库 `contract/`，`modules/b2b/src/main/resources/b2b/` 是原样拷贝 |
| `STORAGE_FAILED` | R2 读写失败（说明里是操作、异常类名与状态码） | 403 查令牌是否被轮换或过期；超时查网络。15 分钟后自动再试，或手动发布。说明是 `latest.json unknown`：写 `latest.json` 报错又核对不了，记录留在 BUILDING，桶能读之后自动核对并继续（或记中断） |
| `HOOK_FAILED` | `latest.json` 已更新，触发构建 3 次都失败（`recheck-failed` = 切换后核对产品时数据库出错，没有触发） | 404 = hook 被删或地址错，到 Pages 项目重建并更新 `SITE_DEPLOY_HOOK_VOYAGESEEK`；手动发布会重发（不会被“内容没变”跳过）。失败的是回滚：修好后再登记一次回滚，或直接到 Pages 控制台重新部署该分支（`latest.json` 已指向回滚版本）。站点上还有封禁产品时会自动重新强制发布（发出库里的最新内容，回滚因此作废） |
| `NOT_LIVE` | 补触发过一次构建，到时限站点还不是这个版本 | 看 Pages 该分支的部署日志：快照校验失败（站点自己的静态页或 `public/_redirects` 撞上快照里的跳转，平台看不到）、环境前缀与分支不符、R2 只读令牌、构建超时；没有新部署就是额度用完（见“构建额度”）。`B2B_SITE_URL` 填了会跳转的地址也是这个表现。修好后手动发布；不想等就回滚到上一版 |
| `BUILD_TIMEOUT` / `INTERRUPTED` | 构建超过 8 分钟 / 进程中断 | 看 worker 是否重启、到 R2 的带宽；已传的图片不会重传。中断的记录要等任务锁到期（最长 15 分钟）且构建开始满 10 分钟，之后的第一轮才判定：已切 `latest.json` 的接着触发构建，没切的记失败；期间后台发布报 `B2B_PUBLISH_RUNNING` |
| `SNAPSHOT_MISSING` / `ROLLBACK_BLOCKED_PRODUCT` / `ROLLBACK_PRODUCTS_UNKNOWN` | 回滚目标的快照不在桶里 / 里面有已封禁的产品 / 涉及的产品不清楚或已查不到 | 换一个版本回滚，或直接改内容再发布 |
| `ROLLED_BACK_HASH_UNKNOWN`（记录是 SKIPPED） | 站点停在回滚版本，而回滚时没能记下库里的内容（读取出错、进程中断），分不清待发布的是回滚之前的还是之后的修改；没有自动发，待发布标记留着 | 核对库里内容：要上站就点“发布”（发出库里全部最新内容）；不要就不管，之后内容再变会自动发布。只告警一次 |
| `INTERNAL_ERROR` | 其他异常 | 看 worker 日志里同一时间的堆栈 |

自动发布失败后：内容问题（EMPTY、MEDIA_INVALID、INVALID_SNAPSHOT）等下一次修改才会再试；其余隔 15 分钟；强制发布一律隔 5 分钟。**有封禁产品等着下架而发布一直失败**：先按分类修内容；来不及就到 Pages 控制台回退到不含该商品的部署。

召回后**旧部署仍可访问**：Pages 的历史部署地址（`https://<hash>.voyageseek.pages.dev`）还能打开含该商品的旧页面，R2 里的旧快照与图片也保留着（桶是私有的，对外看不到）。需要彻底撤下时，到 Pages 控制台删掉召回之前含该商品的部署（保留一个不含它的用于回退）；必要时再删桶里对应的图片。

## 开关关闭时召回不生效

告警 `shop-b2b-site-publish-unavailable`（P2，worker 日志 `B2B_SITE_PUBLISH_UNAVAILABLE reason=disabled|not-configured …`，限频 10 分钟一次，问题在就一直有）。发布不可用（开关 `b2b.site-publish` 关着，或站点存储 / 部署钩子 / 站点地址没配）时：

- `forced=true`：有线上商品的产品被封禁（召回），后台商品显示已下架，但**站点上还显示着**，强制发布一直等着。
- `run=…`：有一条发布已（或可能已）更新 `latest.json`、还没触发构建成功，卡在 BUILDING；手动发布会一直报 `B2B_PUBLISH_RUNNING`。

处理：

1. `reason=disabled`：确认为什么关的，打开 `b2b.site-publish`，30 秒内强制发布会自动执行；不能打开（例如正在排查发布故障）就到 Pages 控制台回退到不含该商品的部署（打开之后会由库里的最新内容覆盖）。**不要把这个开关当“暂停发布”长期关着**，召回会跟着停；关之前先看后台「站点发布」有没有 `forced`。
2. `reason=not-configured`：核对部署主机 secrets 里的 `B2B_SITE_S3_*`、`B2B_SITE_URL`、`SITE_DEPLOY_HOOK_VOYAGESEEK` 有没有漏（改环境文件、重建容器后最容易漏），补上重新部署。
3. 恢复后看发布记录走到 LIVE，强制标记 `force_reason` 清空。

从没发布过的站点不告警（站点上没有可撤的内容）；没有召回的普通积压也不告警，后台「站点发布」页会显示开关没开。

## 站点漂移

告警 `shop-b2b-site-drift`（P2，worker 日志 `B2B_SITE_DRIFT expected=… live=… run=…`）。任务 `b2b.site-live-check` 每 10 分钟读一次 `build-info.json`，没有进行中的发布、最近一次发布也结束 10 分钟以上，而站点版本不是最近写进 `latest.json` 的快照，就告警一次（恢复一致之前不重复，worker 重启后会再报一次）。只告警，不改发布状态、不触发构建；发布关着、从没发布过、`build-info.json` 读不到都不核对。可能的原因：

| 原因 | 怎么看 | 处理 |
| --- | --- | --- |
| 有人在 Pages 控制台回退 / 重新部署 | Deployments 里最新生效的不是最近一次 | 有意的（如应急撤下召回商品）就记下来，处理完在后台手动发布；误操作则控制台切回，或后台手动发布 |
| 构建额度用完或构建失败（此前多半有 `NOT_LIVE`） | 没有对应的新部署，或部署失败 | 见“构建额度”与“发布失败” |
| 旧构建晚完成（付费档多并发） | 较早提交的部署完成时间更晚 | 立刻手动发布一次；**有召回商品的先控制台回退** |
| 环境变量配错（前缀、桶、分支） | Pages 环境变量与 `SNAPSHOT_PREFIX` | 改回后重新部署 |

先看线上有没有召回的商品：有就按“发布失败”末尾处理。

**告警恢复（resolved）不等于站点已经正确**：同一次漂移只打一次日志，10 分钟窗口过去告警就自动恢复，站点可能还是错的；要到站点与最近发布一致之后再漂移才会重新告警。处理完一定自己核对：`curl -s {B2B_SITE_URL}/build-info.json` 的 `catalogVersion` 等于后台最近一次发布的版本。

## B2B 部署档（正式环境，T12）

正式环境的 B2B 站先于零售上线（设计 22 §10）：同一主机、同一 compose 项目 `shop-prod`、同一份 `~/.config/yuanyuan/prod.secrets`，只是预检与环境文件换成 B2B 档。

```bash
scripts/deploy-prod.sh --profile b2b --check          # 预检（缺省读 deploy/env/prod-b2b.env）
scripts/deploy-prod.sh --profile b2b --sha <完整 sha>  # 部署；--rollback 同理加 --profile b2b
```

- `deploy/env/prod-b2b.env` 不放密钥，与 `prod.env` 的差异只有：`STRIPE_API_KEY=`、`EASYPOST_API_KEY=` 显式置空（compose 的 `${VAR-默认}`：已设置但为空时原样传入，未设置才用模拟占位值，所以 dev / staging 不受影响）、`ADDRESS_VERIFIER=stub`（easypost 且 key 为空会启动失败）、`B2B_SITE_S3_PREFIX=prod/`、`B2B_SITE_S3_BUCKET=voyageseek-site-prod`、`B2B_SITE_URL=https://voyageseekllc.com`，以及 YouTube / Ayrshare / Zernio 的官方地址（compose 对它们的缺省是模拟服务）。
- `--profile b2b` 的预检**不要求** Stripe 三项、EasyPost 两项、`ADDRESS_VERIFIER=easypost`、三个支付 / 物流端点必须是真实地址；**仍要求**邮件 SMTP、`BOOTSTRAP_ADMIN_EMAIL`、内部随机密钥（数据加密 / HMAC 密钥、数据库、Redis、MinIO 等，首次部署自动生成）、证书覆盖 admin、b2b-api 与 media 主机名，另要求 `ADDRESS_VERIFIER=stub`、`B2B_SITE_S3_PREFIX=prod/`、`B2B_SITE_S3_ENDPOINT` / `ACCESS_KEY` / `SECRET_KEY`、`B2B_SITE_URL`、`SITE_DEPLOY_HOOK_VOYAGESEEK`，以及官网接口 b2b-api 的配置：`B2B_EDGE_KEYS`（边缘密钥，最多 2 把轮换，每把至少 32 字符）、`TURNSTILE_ENABLED=true` 与 `TURNSTILE_SITE_KEY` / `TURNSTILE_SECRET_KEY`、`B2B_MAIL_HOST` / `B2B_MAIL_USERNAME` / `B2B_MAIL_PASSWORD` / `B2B_MAIL_FROM`（官网邮件的独立 SES 连接）、`B2B_ALLOWED_ORIGINS`（https 来源白名单）。`TURNSTILE_ENABLED`、`B2B_ALLOWED_ORIGINS`、`B2B_MAIL_FROM`、`B2B_MAIL_PORT` 写在 `prod-b2b.env`，其余在 `prod.secrets`。
- 预检最后核对**渲染后的 compose 配置**：出现任何 `*-mock` 服务、`mailpit`、`-mock` 或 `localhost:121xx` 地址即拒绝部署（`COMPOSE_FILE` 里多叠一个文件、环境变量覆盖都会被发现）。默认档不做这项检查，输出与改动前逐字相同。
- 密钥写在 `prod.secrets`：`B2B_SITE_S3_ENDPOINT`、`B2B_SITE_S3_ACCESS_KEY`、`B2B_SITE_S3_SECRET_KEY`（正式环境另建令牌，不与 staging 共用）、`SITE_DEPLOY_HOOK_VOYAGESEEK`（Pages 生产分支 hook）。Pages 生产环境变量 `SNAPSHOT_PREFIX=prod/` 与只读令牌同时配。
- 零售上线：去掉 `--profile b2b`，换回 `prod.env`，补齐 Stripe / EasyPost 密钥，同一主机同一数据库，零售任务无需补跑。**先把 `prod-b2b.env` 里的 `B2B_SITE_S3_PREFIX`、`B2B_SITE_S3_BUCKET`、`B2B_SITE_S3_REGION`、`B2B_SITE_URL` 四行带到 `prod.env`**：`prod.env` 现在没有它们，端点来自 secrets 而前缀为空会启动失败。
- **网关与冒烟（步骤 2–4 任务 4）**：网关模板仍渲染全部主机名（www / open / hooks / static / go 也会在网关上响应；对外靠 Cloudflare 不建这些记录，B2B 档只建 admin / b2b-api / media）。新增 `b2b-api.{base}` 虚拟主机：只放 `/api/b2b/`（其余 404）、`/healthz`，请求体 12m，聊天事件流关闭缓冲且读超时 900s；`X-Edge-Key` 与 `X-Edge-Client-IP` 只在该主机透传，其他主机与旧端口一律清空。B2B 档的 `wait_healthz` 走 b2b-api 的 `/healthz`，`smoke` 改为只读检查 admin 首页 200、b2b-api 就绪 200、b2b-api 根路径 404、无边缘密钥访问 `/api/b2b/` 为 404（503 表示后端没读到密钥），不用 www。本机网关回归：`scripts/ops/gateway-domain-check.sh`（新增 b2b-api 与边缘头检查，全量 145 项，2026-11-24 全过）。

## 空密钥启动与空跑任务（2026-11-24 实测，T12）

B2B 部署档不配 Stripe、EasyPost 密钥（`STRIPE_API_KEY=`、`EASYPOST_API_KEY=` 置空，`ADDRESS_VERIFIER=stub`，B2B 站点存储不配）。用 `prod-b2b.env` 渲染出的 web / worker 环境、17 个业务包（含场景包）、新库全量迁移，在一次性容器（MySQL 8.4、Redis、OpenSearch、MinIO，用完已删）上以 `-Xmx768m` 启动：

- web 与 worker 都在约 18 秒内启动，`/actuator/health` 为 UP，就绪探针 UP；启动日志没有 ERROR / WARN（只有与密钥无关的既有噪声：CGLIB 代理 final 方法提示、两个 MyBatis-Plus 行类缺主键提示、springdoc 提示）。
- 17 个业务包全部 `active`，包括标了 `critical=true` 的 `payment-stripe`、`payment-paypal`：空密钥时照常加载，不崩；没有密钥时只是不发请求。**没有需要改成非关键加载的包，没有改任何包的 `critical`。**
- **本次启动 B2B 站点存储没有配置**（`B2B_SITE_S3_ENDPOINT` 为空 = 发布不可用，不影响启动）。带 R2（`prod/` 前缀与令牌）的 b2b 档启动没有观察过：那条路径（前缀或密钥为空则启动失败）由 T13 在 staging 观察。上一节“预检要求 R2”指部署时的预检（缺 R2 或 hook 拒绝部署），与这里不矛盾：预检要求正式部署时必须配齐，本次实测只是在没有 R2 时验证空密钥的零售接入包不挡启动。
- 没有启动任何 `*-mock` 服务；支付、物流端点是真实地址，没有密钥不会被调用。
- worker 空闲运行约 40 分钟（13:43–14:23 UTC）：登记的 122 个任务里 65 个到点执行过（全部每分钟 / 每 5 分钟 / 每小时一类，含 `payment.event-backfill`、`payment.pending-txn-query`、`payment.pending-refund-query`、`payment.channel-event-retry`、`trade.tax-recalc`、`notification.abandoned-cart`、`supply.*` 的小时级任务、`fulfillment.*` 的分钟级任务），**全部成功，失败数 0；worker 日志无 ERROR / WARN**。库里没有零售单据，这些任务空跑直接返回。
- 其余 57 个是每日 / 每周 / 每 6 小时的任务，本次没有到点（如 `payment.reconcile`（UTC 03:00）、`fulfillment.tracking-poll`、`agent.patrol`、`agent.daily-digest`、`selection.pipeline`、`growth.metrics-pull`、`search.merchant-feed-*`），没有实跑。依赖外部渠道的这几项由功能开关保持关闭，全部默认关（库里 `feature_flag`）：`payment.reconcile`、`payment.reconcile.paypal`、`supply.enabled`、`selection.enabled`、`growth.enabled`、`growth.publish`、`agent.ai`、`agent.patrol`、`agent.daily-digest`、`tax.stripe`、`search.merchant-feed`、`analytics.posthog`。不要在 B2B 环境打开它们，除非先配好对应密钥；打开后第一轮的报错在上线检查里逐个看。
- 未验证：`/actuator/health/spiPlugins` 在本次运行返回 404（包状态以启动日志 `SPI package … active` 核对）；每日任务没有实跑；没有对 Stripe / EasyPost 真实发过请求。上线后第二天看一眼「定时任务」页与 worker 日志的 ERROR / WARN。
- 告警：B2B 环境没有零售流量，与零售交易有关的告警（支付失败率、对账等）在该环境预期没有数据；步骤 5 再按 `b2b-api` 主机名补 B2B 专属告警。
- **未观察的部署流程**：整条 `deploy-prod.sh --profile b2b --sha …` 没有跑过（镜像构建含空 `STRIPE_PUBLISHABLE_KEY` 的 buyer-web、migrate、gateway 启动、冒烟），首次在步骤 5 / 买服务器后执行；之前只跑过 `--check` 与上面的 jar 级启动。

## 步 1 验收演示脚本（T13）

`scripts/demo/b2b/catalog_publish.py`（只用标准库，自测 `python3 -I scripts/test_demo_b2b_catalog_publish.py`，随 script-tests 门禁跑）。只对 staging 与预览站运行：管理后台或站点地址是生产（`voyageseekllc.com` 及子域、`admin.*`、`voyageseek.pages.dev` 本体）时拒绝，退出码 2。

```bash
export B2B_DEMO_ADMIN_URL=http://vs.lykoi-qilin.ts.net:9001           # staging 后台
export B2B_DEMO_SITE_URL=https://b2b.voyageseek.pages.dev            # 缺省即此值
export DEMO_ADMIN_EMAIL=… DEMO_ADMIN_PASSWORD=…                       # 账号需 b2b:publish、b2b:listing、b2b:kb；封禁步另需 product:review
export DEMO_ADMIN_TOTP_SECRET=…    # 或 --totp-file ~/.config/yuanyuan/staging-admin-totp
git -C ~/works/voyageseek show master:sitemap.xml > "$TMPDIR/master-sitemap.xml"   # 旧地址 70 条
python3 -u scripts/demo/b2b/catalog_publish.py --old-urls "$TMPDIR/master-sitemap.xml" --allow-block --report docs/demos/b2b-step1/run-1
python3 -u scripts/demo/b2b/catalog_publish.py --only backend_down --backend-down --report docs/demos/b2b-step1/run-1-backend-down   # 另跑：见下
```

- 步骤：`preflight`、`old_urls`、`edit_title`、`unpublish`、`manual_noop`、`rollback`、`block`、`backend_down`（序号 1–8，`--only` / `--skip` 取名字或序号，逗号分隔；执行顺序固定）。**回滚必须在封禁之前**：封禁后，之前的快照里含已封禁产品，回滚会被拒（`ROLLBACK_BLOCKED_PRODUCT`）；回滚或发布记录 FAILED 时脚本立刻报 `failCode`，不等超时。重复整套跑时，上一轮留下的已封禁演示商品可能进了“上一个 LIVE 版本”，回滚步会报这个码：此时到后台手动发布一次让新版本成为上一个，再跑。每步打印 PASS / FAIL / SKIPPED 与秒数，写 `<报告路径>.json` 与 `.md`，任一步 FAIL 退出码 1。每步改动的内容在 finally 里还原，还原失败也记 FAIL。凭据与完整地址不进输出和报告（报告只有站点与后台的主机名）。缺密码或 TOTP 来源时开跑前就退出（2）；会话过期（401）自动重新登录一次。管理员验证码每 30 秒一步、每步只能用一次：刚跑完导入脚本或在浏览器登录过，等 30 秒以上再跑；给的是 TOTP 密钥时脚本遇到 `AUTH_LOGIN_FAILED` 会等到下一步重试一次，一次性验证码 `B2B_DEMO_TOTP` 不重试。
- 改标题带运行号（`[demo-xxxxxx]`），页面内容断言而不只看状态码；改标题、下架、封禁各有 `--edit-deadline`（缺省 900 秒 = 15 分钟）；发布记录上线、回滚、还原用 `--live-deadline`（1200）；开跑前与各步之间等发布队列空闲（`--idle-timeout`，1500）。遇 `B2B_PUBLISH_RUNNING` 等它结束再发。整套约一小时（去抖 300 秒 × 多轮）；别的人同时改内容会让“手动发布 SKIPPED”那步判失败，请错开。
- **封禁步（第 7 步）不可逆**：产品库只有封禁与停产接口（`POST /api/admin/v1/product-library/products/{productId}/block`，权限 `product:review`），**没有解封**。所以脚本只对自己新建的演示商品（`POST /b2b/listings/with-product`，slug `demo-<运行号>`）发布 → 封禁，不碰演示用的真实商品；结果是留下一个已封禁的演示产品和已下架的展示。必须加 `--allow-block`，否则 SKIPPED。
- 回滚步在回滚生效、等两轮后，再改一篇知识库草稿（站点不展示，结束后还原）让待发布标记亮起，要求随之而来的自动发布记 SKIPPED 且站点仍停在旧版（自动发布要等去抖，最长 `--live-deadline`）；最后手动发布回到最新。
- 第 8 步 `backend_down`：脚本**不会停任何容器**。加 `--backend-down` 运行后它每隔几秒探测后台地址，在 `--backend-down-wait`（缺省 600 秒）内等你手动停掉后端（staging 在 vs 上；“整个 staging 停掉”的意图是 web、worker、gateway 都停：`ssh vs-ts docker stop shop-staging-web-1 shop-staging-worker-1 shop-staging-gateway-1`，容器名以 `ssh vs-ts docker ps` 为准；最低限度停 web 与 worker。验完恢复：`ssh vs-ts docker start …` 同一批），检测到不可达后核对预览站点地图里每个地址 200、抽样 5 页的全部图片能加载。跑完自己恢复后端；它与其他步骤分开跑（后台停了，别的步骤没法登录）。
- 旧地址检查：`--old-urls` 接受 master 的 `sitemap.xml` 或每行一个地址的文件，路径映射到预览域名；跟随同域跳转（最多 5 跳），全部要落在 200，跳转链记进报告；到别的域名算失败。商品页（不含 `product-catalog`）可见内容出现 `1688`（完整数字，不是哈希里的子串）、`source`（单词）、`货源` 记失败；`src` / `srcset` / `href` / `content` 等属性值先剔除。下架 / 封禁判定要求类目页与站点地图读得到（200 且有内容）才算“没有”。条数不是 70 记失败（`--expect-old-urls`）。
