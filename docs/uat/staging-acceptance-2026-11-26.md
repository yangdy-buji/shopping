# staging 预发验收（2026-11-26）

用户 2026-11-26：要预发环境把所有场景跑通了，再考虑准备线上环境；预发验证时可以用 Cloudflare 把相关后端服务指向 staging。

- 版本：staging `d4dc56b5`（含 #196 中文回答修复）；站点预览分支 `b2b` = `331390f`。
- 链路：预览站 `https://b2b.voyageseek.pages.dev` → Pages Function（`EDGE_KEY`）→ Tunnel `b2b-api-staging.vsmall.cc` → vs 上 staging 后端（接通细节见 `docs/runbook/b2b-api.md`「2026-11-26 实际接通」）。
- AI：staging 用真实 Claude API（`agent.ai`、`chat.ai` 开；预算总 200 / b2b-chat 50 美元每月；其他 AI 功能各自开关关着）。本轮 AI 花费约 0.15 美元。
- Turnstile：Cloudflare 公开测试 key（脚本验收用，接真实流量前换正式 widget）。
- 脚本：`b2b_flows.py` / `chat_walk.mjs` 加 `--target staging`；报告在本机 `~/.cache/shop-b2b/stg/`（不入库）。

## 结果

| 场景 | 工具 | 结果 |
|---|---|---|
| 询盘、账户、登录链接、上传、商机、报价、合并、导出、匿名化 | `b2b_flows.py step2` | 15 通过，1 跳过（backend_down：改为下面的人工断开验证） |
| 人工聊天（留言、联系卡、登录绑定、询盘关联、坐席上线、实时收发、续接、转交、超时、接管、越权、匿名化、清除） | `b2b_flows.py step3` | 19 通过，1 跳过（ip_probe：单一来源 IP 模拟不了） |
| AI 接待（中英回答、问价、转人工、总结、译文、对抗、交接、接管、关 AI、只建议、轮数上限、报表、审计） | `b2b_flows.py step4`（真实模型） | 20 通过，1 跳过（ai_review：mock 专用，复核由评测覆盖）；中文回答首轮失败 → 修复后通过（见下） |
| 采购商（列表、详情、改资料、联系人更正、认领、邮箱更正、审计） | `b2b_flows.py companies` | 12 / 12 |
| 站点发布（旧地址 70 条、改标题、下架与重新发布、无变化跳过、回滚、封禁） | `scripts/demo/b2b/catalog_publish.py` | 8 / 8（更新上站约 6.5 分钟，上限 15 分钟） |
| 浏览器走查：人工聊天（1280 / 390 × 中英） | `chat_walk.mjs` | 全部通过，除“断网模拟”两项（见下）；控制台 / 页面 / 请求问题 0 |
| 浏览器走查：AI 接待 | `chat_walk.mjs --ai` | 问题 0 |
| 后端断开 | 停 Tunnel 容器 | 静态页 200、无页面错误；聊天入口隐藏；`/config` 503 `B2B_API_UNAVAILABLE`；恢复后 200 |
| 零售四类交易（下单、冷静期取消、退货、满减加券） | `scripts/ops/synthetic-traffic.py` | 18 项核对全部通过；对账连续零差异 4 天 |

## 发现与处理

1. **中文回答被误判（已修，PR #196，b2b-#43）**：中文问「VS-GC-101 可以印我们公司的 Logo 吗？」连续给固定兜底文案。根因：剥链接的“域名形状”把 `可以的。VS` 当域名剥掉，编号残缺、`101` 被判来历不明的数字。修复后真实模型中文回答并引用 VS-GC-101。评测集补 `b2b-chat-reply/56-zh-logo-ref`（评测脚本自测的用例条数 55 / 219 → 56 / 220，用户同意改断言）。
2. **脚本对经 Cloudflare 的环境不适配（已改，测试脚本）**：伪造来源 IP 的 `CF-Connecting-IP` 被边缘拒绝（错误 1000）；Python 默认 UA 被拦（1010）；SSE 客户端只支持 http；建会话缺 Turnstile 令牌；接待时间与采购商用例假设了 dev 的空数据（staging 有营业时间与在岗业务员 Stella，新商机会被自动分派）；走查取“最新会话”与首条消息时延；mock 专用的 `[ZH]` / `[EN]` 前缀判定。
3. **断网模拟（不是缺陷）**：Playwright 的离线模拟不会掐断经 Cloudflare 已建立的 HTTP/2 事件流，所以“断网时不该收到消息”“连接已断开提示”两项在 staging 上不成立；本机（HTTP/1.1）照常通过。恢复后补收与重发通过；真实断开见“后端断开”。
4. **跑脚本留下的状态（已清理）**：带 `--keep` 跑时演示员工没有停用（已停用 42 个）、`chat.translate` 被打开（已关）、接待时间被改成脚本的测试值（已恢复为美东周一至周五 9:00–17:00）。以后对 staging 跑脚本不要带 `--keep`。
5. **本机网络拦新域名**：T-Mobile 家庭宽带把 `b2b-api-staging.vsmall.cc` 转到运营商警告页，本机与 vs 都直连不了；验证走 Pages 站点即可。

## 线上站点

用户 2026-11-26 选择**暂不把官网切到 staging**：站点代码规定生产分支只读 `prod/` 快照（测试内容不上公网），预览站已是同一条 Cloudflare 链路。官网仍是旧静态站（部署 `d0c52b34`）；Pages 生产环境变量已清空，master 的构建会失败而旧站继续在线，等生产后端与 `voyageseek-site-prod` 桶就绪后按 `b2b-site.md` 配置。

## 没有覆盖

- 真实发信：staging 发信走 Mailpit；经 xs 发信要 xs 配好 Resend 密钥（用户自己处理）。
- 零售的 dev 专用 E2E（`scripts/demo/e2e/*`）直接读写 dev 数据库、不能指向 staging；staging 零售以合成流量为准。
