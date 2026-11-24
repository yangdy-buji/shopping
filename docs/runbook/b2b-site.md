# B2B 站点（VoyageSeek）运行手册

## 站点与构建

- 仓库 `yangdy-buji/voyageseek`，Pages 项目 `voyageseek`，生产分支 `master`，其他分支都是预览；`b2b` 分支固定地址 `https://b2b.voyageseek.pages.dev`（预览带 `x-robots-tag: noindex`）。
- 构建命令 `sh build.sh`（2026-11-24 起；此前是 `mkdir -p dist && cp *.html robots.txt sitemap.xml dist/ && cp -R assets zh dist/`，站点提交 `0ee3403` 的 `build.sh` 内容与它相同）。输出目录 `dist`。每个分支用自己的 `build.sh`，白名单拷贝，`*.md`、`*.json` 源文件不上线。
- 回退构建命令：先确认目标分支没有 `build.sh` 依赖，再在 Pages 设置里改回旧命令。
- 站点仓库每次推 `master` 先问用户。

## R2 与密钥（2026-11-24 建）

- 桶 `voyageseek-site`（ENAM）。键带环境前缀：staging 用 `staging/`，正式用 `prod/`。
- 两个账号令牌，都只限这个桶：`voyageseek-site backend rw`（读写，后端用）、`voyageseek-site pages ro`（只读，Pages 构建用）。
- 后端密钥与 deploy hook 地址在本机 `~/.config/yuanyuan/b2b-site.staging.secrets`（600）；Pages **预览**环境变量：`R2_ENDPOINT`、`R2_BUCKET`、`SNAPSHOT_PREFIX=staging/`、`R2_ACCESS_KEY_ID`、`R2_SECRET_ACCESS_KEY`（后两个为加密变量）。Pages **生产**环境变量还没有配，上线时再配（`SNAPSHOT_PREFIX=prod/`，另建密钥）。
- 轮换：在 Cloudflare 账号令牌页滚动对应令牌，R2 的 secret = 令牌值的 SHA-256 十六进制，access key = 令牌 id。

## Deploy hook

- `b2b-preview`（分支 `b2b`）。2026-11-24 实测：POST 返回 200，25 秒后 `https://b2b.voyageseek.pages.dev/build-info.json` 更新，`https://voyageseekllc.com/build-info.json` 仍为 404（未受影响）。
- 生产 hook（分支 `master`）上线时再建。地址等同密钥，不进仓库、日志与数据库。

## 后端配置（发布）

| 环境变量 | 说明 |
| --- | --- |
| `B2B_SITE_S3_ENDPOINT` | R2 的 S3 端点；为空 = 没配，后台发布报 `B2B_PUBLISH_DISABLED`，不影响启动 |
| `B2B_SITE_S3_PREFIX` | 环境前缀，staging 用 `staging/`、正式用 `prod/`；配了端点而它为空则**启动失败**（防止不同环境写到一起） |
| `B2B_SITE_S3_ACCESS_KEY` / `B2B_SITE_S3_SECRET_KEY` | 只限 `voyageseek-site` 桶的读写令牌；配了端点而它为空则启动失败 |
| `B2B_SITE_S3_BUCKET` / `B2B_SITE_S3_REGION` | 缺省 `voyageseek-site` / `auto` |
| `B2B_SITE_URL` | 站点地址（staging 为 `https://b2b.voyageseek.pages.dev`），发布后读 `{地址}/build-info.json` 确认上线 |
| `SITE_DEPLOY_HOOK_VOYAGESEEK` | Pages deploy hook 地址，等同密钥 |

- 值放部署主机的 `~/.config/yuanyuan/{env}.secrets`（staging 在 vs 上，从 `b2b-site.staging.secrets` 抄过去，再加 `B2B_SITE_URL`），compose 透传给 web 与 worker：web 只用来判断“能不能发布”，上传与触发构建只在 worker。
- 功能开关 `b2b.site-publish` 默认关；参数 `b2b.publish.debounce-seconds`（300）、`b2b.publish.live-timeout-seconds`（900）。
- 真实 R2 冒烟（只写随机子前缀 `{prefix}_smoke-…/`，结束删除）：`set -a; . ~/.config/yuanyuan/b2b-site.staging.secrets; set +a; ./mvnw -pl modules/b2b -am package -Dtest=R2SiteStorageSmoke -Dsurefire.failIfNoSpecifiedTests=false`。升级 AWS SDK 后重跑（校验和行为会变；2026-11-24 用 SDK 2.57.4 通过，不需要改校验和设置）。

## 发布怎么走

1. 后台点“发布”只登记一条 `b2b_publish_run`（BUILDING、`building_at` 为空）；改了内容会自动排队：最后一次修改后安静 300 秒就发，一直在改时最早一次修改起 600 秒也发。线上商品的产品封禁（召回）是**强制发布**：不等去抖、不受回滚影响，失败后 5 分钟再试（后台状态 `forced`，库里 `b2b_publish_request.force_reason`）。
2. worker 每 30 秒一轮（任务 `b2b.site-publish`，可在「定时任务」手动执行）：一个只读事务里读完内容 → 生成快照并按站点契约校验 → 内容没变记 SKIPPED → 传图片与 `snapshots/{版本}.json` → 记下快照涉及的产品 → 更新 `latest.json`（记 `latest_at`）→ 调 deploy hook → WAITING_LIVE。钩子失败由同一条记录再试，共 3 次（隔 1、2 分钟），期间状态仍是 BUILDING，不从库里重建。
3. 任务 `b2b.site-live-check` 每分钟读站点 `build-info.json`：版本一致 LIVE；进入等待上线 15 分钟后仍不一致，先自动补触发一次构建并重新计时，再过 15 分钟记 FAILED（NOT_LIVE）。记了失败的，只要 `latest.json` 还指着它，24 小时内上线了仍改成 LIVE。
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
| `EMPTY_CATEGORIES` / `EMPTY_LISTINGS` | 没有启用且完整的类目 / 没有可上站的商品 | 站点拒绝空目录，所以不发；补内容后会自动再发。唯一的商品被封禁时站点上仍是它，按本节末尾处理 |
| `MEDIA_UNAVAILABLE` | 图片对象读不到、超过 15 MB 或上传中变了（说明里是对象 key） | 核对对象存储；换图后自动再发 |
| `MEDIA_INVALID` | 文件真实类型不是 webp / jpg / png | 重新上传正确的图片 |
| `INVALID_SNAPSHOT` | 不符合站点契约（说明里是字段或规则，如 slug 重复、跳转撞页面）或超过 20 MB | 改对应内容；契约在站点仓库 `contract/`，`modules/b2b/src/main/resources/b2b/` 是原样拷贝 |
| `STORAGE_FAILED` | R2 读写失败（说明里是操作、异常类名与状态码） | 403 查令牌是否被轮换或过期；超时查网络。15 分钟后自动再试，或手动发布。说明是 `latest.json unknown`：写 `latest.json` 报错又核对不了，记录留在 BUILDING，桶能读之后自动核对并继续（或记中断） |
| `HOOK_FAILED` | `latest.json` 已更新，触发构建 3 次都失败（`recheck-failed` = 切换后核对产品时数据库出错，没有触发） | 404 = hook 被删或地址错，到 Pages 项目重建并更新 `SITE_DEPLOY_HOOK_VOYAGESEEK`；手动发布会重发（不会被“内容没变”跳过）。失败的是回滚：修好后再登记一次回滚，或直接到 Pages 控制台重新部署该分支（`latest.json` 已指向回滚版本）。站点上还有封禁产品时会自动重新强制发布（发出库里的最新内容，回滚因此作废） |
| `NOT_LIVE` | 补触发过一次构建，到时限站点还不是这个版本 | 看 Pages 该分支的部署日志：快照校验失败（站点自己的静态页或 `public/_redirects` 撞上快照里的跳转，平台看不到）、R2 只读令牌、构建超时。修好后手动发布；不想等就回滚到上一版 |
| `BUILD_TIMEOUT` / `INTERRUPTED` | 构建超过 8 分钟 / 进程中断 | 看 worker 是否重启、到 R2 的带宽；已传的图片不会重传。中断的记录要等任务锁到期（最长 15 分钟）且构建开始满 10 分钟，之后的第一轮才判定：已切 `latest.json` 的接着触发构建，没切的记失败；期间后台发布报 `B2B_PUBLISH_RUNNING` |
| `SNAPSHOT_MISSING` / `ROLLBACK_BLOCKED_PRODUCT` / `ROLLBACK_PRODUCTS_UNKNOWN` | 回滚目标的快照不在桶里 / 里面有已封禁的产品 / 涉及的产品不清楚或已查不到 | 换一个版本回滚，或直接改内容再发布 |
| `ROLLED_BACK_HASH_UNKNOWN`（记录是 SKIPPED） | 站点停在回滚版本，而回滚时没能记下库里的内容（读取出错、进程中断），分不清待发布的是回滚之前的还是之后的修改；没有自动发，待发布标记留着 | 核对库里内容：要上站就点“发布”（发出库里全部最新内容）；不要就不管，之后内容再变会自动发布。只告警一次 |
| `INTERNAL_ERROR` | 其他异常 | 看 worker 日志里同一时间的堆栈 |

自动发布失败后：内容问题（EMPTY、MEDIA_INVALID、INVALID_SNAPSHOT）等下一次修改才会再试；其余隔 15 分钟；强制发布一律隔 5 分钟。**有封禁产品等着下架而发布一直失败**：先按分类修内容；来不及就到 Pages 控制台回退到不含该商品的部署。
