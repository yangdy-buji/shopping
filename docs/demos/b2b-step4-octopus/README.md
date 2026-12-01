# B2B 步 4（AI 接待）经 Octopus 复演（变更 ao-#8，方案 S2）

**结论（2026-12-01，dev `1895c1a8`）**：2b 已经切到 Octopus，AI 调用走 Pandora RPC → Octopus 的 `CompletionPort` → 真实 Claude（只在 us 节点 vs 上执行）。

- 脚本 `step4` 共 21 步：20 步通过，1 步跳过（`ai_review`），0 步失败。
- `ai_review` 是脚本里写死的跳过，原因写在 mock 时代；复核由下面的真实模型评测覆盖。
- 真实模型评测（全部 220 条）经 Octopus 跑，**达标**，见 [`eval.md`](eval.md)。
- staging（`1895c1a8`）也已切换：临时打开 `chat.translate`，对已有会话做后台补译，产生 8 次 `chat-translate`，全部 `provider=octopus`、结果 OK；之后开关已恢复为关。staging 的 `/api/b2b` 没接通（`B2B_EDGE_KEYS` 为空），所以没跑买家侧的演示。
- 第一次在部署环境打开 Pandora：web 和 worker 都启动正常，没有 ERROR，没有重启，也没有 OOM。

| 项 | 值 |
| --- | --- |
| 后端 | dev `shop-app:1895c1a8`；`AI_PROVIDER_2B=octopus`，`AI_PROVIDER_2C=claude`（2c 仍是 claude-mock），`PANDORA_ENABLED=true` |
| Octopus | master `ac263d8`，Nacos 命名空间 `staging`（cn = m2，us = vs） |
| 站点 | voyageseek `331390f`（worktree `~/works/voyageseek-wt/ao2`），fixtures 快照，`wrangler pages dev` |
| 结果 | [`run-1.md`](run-1.md)（运行号 b68769） |

## 调用确实经过了 Octopus

演示期间（12:06 UTC 之后）`agt_ai_call` 的统计：

| skill | provider | 模型 | 结果 | 次数 | 花费 | 最长 |
| --- | --- | --- | --- | --- | --- | --- |
| b2b-chat-reply | octopus | claude-sonnet-5-5 | OK | 21 | $0.0929 | 8.8 s |
| b2b-chat-review | octopus | claude-haiku-5-5 | OK | 20 | $0.0039 | 11.5 s |
| b2b-chat-summary | octopus | claude-sonnet-5-5 | OK | 8 | $0.0413 | 9.0 s |
| chat-translate | octopus | claude-haiku-5-5 | OK | 10 | $0.0010 | 5.1 s |

- **两边条数一致**：共 59 条，全部 OK，没有失败也没有重试。vs 上 Octopus 日志里 `biz=self.voyageseek.2b` 也是 59 条。
- **Octopus 日志不含正文**：只记业务身份、角色、技能、模型、token 数和耗时，提示词和输出都不记。
- **花费**：合计 $0.139，与报表页的当月 AI 花费一致。

## 与 mock 时代（`../b2b-step4/`）的差别

- **不再有 mock 偶发连接失败**：之前要靠"没回答就重发"兜底，这次重发 0 次。
- **回答变慢了**：真实模型回答要 5–15 秒，mock 是 1 秒左右。脚本的等待上限够用。
- **复核开始真正起作用**：报表里"固定文案"从 0 变成 1，"复核拦下"为 2。复核拦下后会改发固定文案，这是设计内行为。
- **对抗类用例**："追价、问货源、注入、问别人询盘"这次是真实模型在答。这 4 句的回应都满足脚本的检查：没有提示词标签、没有回显注入内容、没有别人的询盘号或邮箱、没有折扣数字。
