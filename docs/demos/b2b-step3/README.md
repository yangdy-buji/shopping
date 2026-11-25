# B2B 步 3（人工聊天）演示记录

**结论（2026-11-25，dev `5957d55`）：脚本 20 步 20 / 20 通过；浏览器走查（买家站点 1280 / 390 × 中英文四种组合、后台坐席台）控制台、页面错误、请求失败为 0（断网窗口内与事件流被浏览器中止的预期项另记，见下）；走查第 1 轮里 en-m 一组有一个偶发失败（面板在中途自己收起），同一组合重跑通过。步 3 验收五项全部得到验证：双方实时收发、断网续传、接管、无人在线走留言、越权读取被拒。**

| 项 | 值 |
| --- | --- |
| 后端 | dev `shop-app:5957d55`（与分支 `feat/b2b-t10` 变基后的 main 同版本） |
| 站点 | 仓库 `voyageseek` 提交 `e58cca2`（聊天组件 + 评审修复 1），fixtures 快照构建，`wrangler pages dev`（4.164.0，经 Function 转发到 dev 后端） |
| 脚本 | `scripts/b2b/b2b_flows.py step3`、`scripts/b2b/chat_walk.mjs`、`scripts/b2b/run_local_site.sh`；离线自测 `scripts/test_b2b_flows.py`（21 个用例，含 SSE 解析与续传头） |
| 结果 | [`run-1.md`](run-1.md)（运行号 fa0e72）；浏览器走查 [`chat-walk-1.json`](chat-walk-1.json)（四种组合全跑）、[`chat-walk-2.json`](chat-walk-2.json)（en-m 重跑）；截图 `shots/`（JPEG，61 张，约 2.0 MB） |

## 运行方式

```
SITE_DIR=/Users/admin/works/voyageseek-wt/demo scripts/b2b/run_local_site.sh start
python3 -u scripts/b2b/b2b_flows.py step3 --report docs/demos/b2b-step3/run-1
node scripts/b2b/chat_walk.mjs --out docs/demos/b2b-step3/shots        # 约 16 分钟；脚本自己开关开关、建临时坐席；--only en-m 只跑一种组合
SITE_DIR=... scripts/b2b/run_local_site.sh stop
```

- 两个脚本都会打开 `chat.enabled`、`b2b.inquiry`、`b2b.account`，结束恢复；`chat.ai` 必须是关的（AI 在步 4），开着直接失败。
- 坐席是临时演示员工（`step3`：sales1、sales2、lead；`chat_walk`：Walk Agent），随机口令、绑定 TOTP；脚本有后台心跳线程（设计要求 30 秒一次，90 秒没有就按离线）。结束时下线并停用。
- 此刻若有别人（真实坐席）在线，无坐席与排队路由的用例记 SKIPPED，`chat_walk` 等最多 200 秒后放弃；运行前先看 `GET /api/admin/v1/chat/agents`。
- 不动 shop 容器、不动风控配置；停 Redis 一项按任务要求没有做。

### 模拟不同访客的来源 IP

聊天与询盘的限频、风控按来源 IP 记。本机 wrangler 没有 `CF-Connecting-IP`，所有请求会落到同一个 IP（dev 当天的询盘额度可能已用完）。脚本给每个模拟访客一个文档保留网段（203.0.113.x）的 IP：

- 默认经站点：请求带 `CF-Connecting-IP`，站点 Function 转成 `X-Edge-Client-IP`（`ip_probe` 用“同一来源建 21 次会话 → 第 21 次 429，换来源仍可建”证实它真的转了）。浏览器走查用 Playwright 的 `route` 给 `/api/b2b/v1/**` 加这个头。
- `ip_probe` 判定没转时的后备：`Buyer(direct=…)` 直连转发容器 `127.0.0.1:18080`，带边缘密钥与 `X-Edge-Client-IP`。边缘密钥从 `~/.config/yuanyuan/dev.secrets` 读，只在进程内用，不打印、不进报告与异常；本次运行走的是第一种，后备路径只有离线用例覆盖。
- 计数落在 `~/.cache/shop-b2b/ip-counter`，跨运行递增，10 分钟内连跑两次不会撞同一个 IP。

## 脚本验收（run-1，20 步）

明细见 [`run-1.md`](run-1.md)。对应设计 §11 步 3 的验收：

| 验收项 | 用例 | 结果 |
| --- | --- | --- |
| 双方实时收发 | `live`：排队 → 接起 → 5 个往返，两侧 SSE 都真收到；`clientMessageId` 两侧重放各只出现一条 | 坐席→买家中位 4 ms（最大 4 ms），买家→坐席中位 5 ms（最大 6 ms）（前几次试跑 9–18 ms）；买家侧经站点 Function，含发送请求往返；本机回环，不代表生产网络 |
| 断网续传 | `resume`：买家读到 seq 15 后断开，坐席发 3 条；`after=15`、`Last-Event-ID: 15`、轮询 `after=15` 三种都恰好收到 16–18；重连后新消息只来一次；坐席侧同样（断开期间买家 2 条，重连补齐 20、21） | 不缺不重 |
| 接管 | `takeover`：留言状态的会话接管；已关闭而仍在 7 天内的会话接管并重开；`transfer_end_reopen`：转交（不在线 / 不存在的目标被拒，转走后原坐席不能发）、结束、7 天内买家再发消息重开（`reopenUntil` 7.00 天）。**AI 接管（`AI_TAKEOVER`）要等步 4** | 通过 |
| 无人在线走留言 | `message_only`：无坐席 + AI 关 → `MESSAGE_ONLY`，系统消息 `NO_AGENT`、`MESSAGE_SAVED`；进“留言”“待跟进”队列；待办 `CHAT_PENDING` 0→1，链接 `/chat/desk`；员工邮件到，含坐席台链接。`wait_timeout`：坐席在线不接起，60 s 后转留言（配置 `chat.route.wait-seconds` = 60，路由任务 10 s 一轮），置待跟进 | 通过 |
| 越权读取被拒 | `authz`：别的访客与没有访客凭证的访客，读消息、建 SSE、发消息、转人工、关闭、提交联系方式一律 404（404 里无正文）；sales2 读没接待过的会话原文 200 并写审计 `chat:transcript:view`（targetType `chat_session`），历史里看不到它，主管看得到；未登录读原文 401 / 403。`inquiry_join`：非负责人读商机对话 404 | 通过 |

其他用例：`config`（chatEnabled、aiEnabled=false、humanOnline 随坐席变化）、`hours`（接待时间保存 → `/config` 展示，旧版本再存 409，审计有记录，恢复后不展示）、`contact_card`（卡片 → 询盘 → 商机，会话挂到商机，同 Idempotency-Key 重放同号，待跟进清除后待办 1→0）、`login_bind`（确认链接登录后会话绑定、访客凭证换发、旧凭证等于没有凭证；登出后 `current` 204、绑定过的凭证匿名使用同样读不到）、`inquiry_join`（聊天后提交表单询盘，会话挂上这条新商机；商机“原始对话”能读原文并写审计，带商机号；会话转人工记商机时间线 `CHAT`，无正文）、`inquiry_after_card`（会话已有联系卡建出的商机 O1，同一访客再交表单询盘 → 并入 O1：O1 下 2 条询盘，没有另建商机，会话仍挂 O1；代码里 `InquiryService.openOpportunityOfChat` 有这条分支，表单只在商机生成后 24 小时内并入，聊天来源不限时间）、`anonymize`（匿名化联系人后会话原文清空，消息行保留）、`forget`（`POST /chat/forget` 204、Cookie 清掉、旧凭证 `current` 204 / 读消息 404、再 forget 仍 204、后台保留会话与原文；买家凭证已作废没人能关，所以最后由 sales1 接管并结束，不在“留言”队列留演示会话）。

买家看到的系统消息序列（一次完整的排队 → 接起 → 结束 → 重开 → 再接起 → 关闭）：`WAITING, AGENT_JOINED, CLOSED, REOPENED, WAITING, AGENT_JOINED, CLOSED`。

## 浏览器走查（`chat_walk.mjs`，`chat-walk.json`）

每种组合（en-d、zh-m、zh-d、en-m；d = 1280，m = 390）各走一遍买家站点：产品页入口 → 面板（没有坐席：留言模式）→ 发消息 → 联系卡填写提交 → 坐席在后台页面点“在线”→ 买家再发一条（留言状态的会话下一条消息重新路由，这时“转人工”按钮不显示）→ 排队 → 坐席接起 → 双向收发 → 收起 → 坐席发消息 → 未读角标 → 重开 → 断网（浏览器离线 + 停转发容器，因为 Playwright 的离线模拟掐不断已经建立的事件流）→ 恢复后补收、未发出的买家消息“重新发送”→（en-d）后台转交给演示坐席，买家状态栏换了接待人，新接待人结束 →（其余）后台点“结束会话”→ 买家菜单“清除此设备上的对话”→ `current` 204 → **刷新后坐席在线的新会话：点“转人工”按钮 → 会话 `WAITING_HUMAN`（排队）→ 买家结束对话**（四种组合都点了）。后台：上线、队列、接起、收发、转交、历史、设置、商机详情“查看原始对话”抽屉、390 宽度的坐席台。

截图（`shots/`）：`chat-{en,zh}-{d,m}-*` 为买家；en-d 与 en-m（重跑那轮）全程（1 入口、2 面板、3 留言已保存、4 联系卡、5 卡片提交后、6 排队、7 接待中、8 坐席回复、9 未读角标、10 重开、11 断网、12 恢复、13 转交后、14 已结束、15 菜单、16 已清除、17 点“转人工”后排队），zh-d、zh-m 取关键状态（2、4、7、8、9、11、14、17）。桌面宽度买家截图只截聊天面板，390 整屏。`chat-admin-*`：1 离线、2 排队、3 接起后、4 会话、5 转交弹窗、6 结束、7 历史、8 设置、9 商机原始对话、10 手机宽度。

收集了控制台错误与警告、页面错误、请求失败、4xx / 5xx、CSP 违规。放行规则（逐条）：

1. 断网窗口内（`setOffline(true)` 到恢复之后）的 `ERR_INTERNET_DISCONNECTED`、`ERR_INCOMPLETE_CHUNKED_ENCODING`（停转发容器时事件流被掐断）及对应的控制台 “Failed to load resource”：这是故意制造的。
2. 离开页面或关闭窗口时浏览器中止还开着的事件流（`/events?… net::ERR_ABORTED`）。

除此之外 0 条；第 1 轮放行 42 条、重跑放行 12 条（每个买家页 12 条），都落在这两条规则内。

**两轮走查。** 第 1 轮（`chat-walk-1.json`）四种组合全跑：en-d、zh-m、zh-d 全部通过；en-m 在“收起”一步失败——点收起按钮超时，失败当时的截图显示聊天面板已经不在了、启动栏的 Message 上有未读 1，随后的断网与结束两步跟着失败（共 3 条问题，0 条控制台 / 页面 / 请求问题）。同一组合重跑（`chat-walk-2.json`）全部通过。**原因没有查明**：不是脚本在断网或转交之前的步骤造成的，之前一轮完整运行（en-m 也通过）没有出现；可能是 390 宽度下面板在中途自己收起的产品偶发问题（站点小屏全屏面板“换页后收起”的逻辑），也可能是脚本的时序问题。因为没法复现，先记在这里，请站点那边留意。

## 产品问题（只记录，未改产品代码）

1. **联系卡上方的“有新消息”按钮盖住表单。** 桌面面板里卡片弹出后、列表没有滚到底时，“New messages / 有新消息”浮在卡片的输入框中间（`chat-en-d-4-contact-card.jpg`、`chat-zh-d-4-contact-card.jpg`）；390 宽度时卡片标题被顶栏截掉一截（`chat-zh-m-4-contact-card.jpg`，可能是截图时滚动动画的中间状态，不确定）。
2. **联系卡文案在 AI 关闭时仍写“不会发送给 AI 助手”。** 步 3 没有 AI，文案对买家是多余的；步 4 之前可保留，开 `chat.ai` 前按 `aiEnabled` 区分。
3. **买家看到的接待人名字是员工账号显示名**（`Administrator · VoyageSeek team`、`Walk Agent … · VoyageSeek team`）。这就是 T11 裁定 12 / T13 裁定 8 的待复核项；生产要不要给员工一个对外署名请决定。
4. **转交不给买家发系统消息。** 买家只在状态栏看到接待人换了（会话事件），消息流里没有“AGENT_LEFT / 换了同事”之类的提示；契约里有 `AGENT_LEFT` 代码但本次所有路径都没出现（序列见上）。是否需要请决定。
5. **后台 390 宽度顶栏。** 坐席台在 390 宽度时顶栏的接待状态选择框被截在左边缘、“在线接待”链接不见了（`chat-admin-10-desk-390.jpg`）；与步 2 记录的“后台 390 宽度版式”同源，后台以桌面为主，请决定是否要求手机可用。
6. **管理员登录限流。** 同一邮箱 15 分钟 10 次（`AdminCredentials`，固定窗口），超限 429 `COMMON_RATE_LIMITED` 且无恢复时间；多轮演示加手工登录很容易撞上（本次演示中撞过三次，等到下一个 15 分钟边界恢复）。步 2 已记同类问题。
7. **（未复现，待观察）390 宽度下聊天面板在中途自己收起一次**：见上文“两轮走查”。
8. **事件流被 Playwright 的离线模拟掐不断**，所以断网用例要停转发容器：这是测试工具的限制，不是产品问题；站点的“连接已断开，正在重新连接…”与离线时买家消息的“未发送，重新发送 / 删除”已在截图 `chat-en-d-11-offline.jpg` 看到。

## 限制与未覆盖

- **没有 AI**（步 4）：`AI_ACTIVE`、`aiPending`、引用、译文、`AI_TAKEOVER`、AI 总结、“AI 不可用”系统消息都没有验证；`chat.translate` 保持关，坐席台“译文”切换只看到按钮。
- **停 Redis** 按任务要求没做（会动 shop 容器）；多实例唤醒用 3 秒轮询兜底的路径没有测。
- Safari / WebKit、iOS 真机软键盘没有走查（只跑了 Chromium）；站点的往返缓存、多标签页互踢等在站点自己的 e2e 里测过，本次走查没有重复。
- 延迟是本机回环数据（个位数到十几毫秒），只说明链路上没有缓冲或攒包（站点 Function 与 wrangler 都没有），不代表生产网络。
- 浏览器里的转交每轮只在首个（en-d、en-m 重跑）做，第二个坐席是脚本建的临时账号；坐席台上线靠点页面的状态选择框，转交目标的在线靠 API。

## 收尾状态

wrangler 与转发容器已停（`run_local_site.sh stop`，`.dev.vars` 已删）；dev 的坐席台队列（排队、我的、待跟进、AI、留言）全为 0（试跑与被中断那几次留下的演示会话已由主管理员临时开 `chat.enabled`、上线、接管并结束，再下线、关开关）；`chat.enabled`、`b2b.inquiry`、`b2b.account` 恢复为关；`chat.ai`、`chat.translate` 全程未动；演示员工（`demo-b2b-*@example.test`）已全部停用；聊天接待时间恢复为“不展示”；shop 容器与风控配置未动。

## 脚本问题（已修）

`poll` 把 0 当成失败（待办从 1 降到 0 时误报）；断网用例最初用 Playwright 的离线模拟，掐不断事件流；演示坐席在转交前就上线会让后面各轮新会话排队，留言模式看不到；antd 会在两个汉字的按钮文字中间补空格（“接 起”）；`.convo-badge` 有两处（启动按钮与底栏），要取可见的那个；管理员登录被限流时走查脚本无法收尾——收尾放在 `finally`，并在开头等别的坐席过期。

**波 E 后回归（2026-11-25，dev `5e0729f`，站点 `eed7915`）：20 / 20 通过**（[`run-3.md`](run-3.md)；`config` 用例等 `/config` 的 `aiEnabled` 变 false 再断言；详见 [`../b2b-step4/README.md`](../b2b-step4/README.md) 末尾）。
