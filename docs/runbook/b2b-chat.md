# B2B 在线聊天运行手册

## 开关

| 开关 | 关掉之后 |
|---|---|
| `chat.enabled` | 聊天接口一律 404 |
| `chat.ai` | AI 停止接待与总结，不再向模型发聊天文字；正在等 AI 的会话 10–20 秒内转人工或留言 |
| `agent.suggest-only`（总开关，打开） | 同关 `chat.ai`；翻译不受影响 |
| `chat.translate` | 不翻译，只显示原文 |
| `agent.ai` | AI 接待、总结、翻译都停 |

## CHAT_AI_DEGRADED

含义：某个实例的 AI 接待（`REPLY`）、回答复核（`REVIEW`）或翻译（`TRANSLATE`）连续 5 次失败（服务商出错、超时、输出不合法；没排到名额不算），停 2 分钟后自动放行，再失败一次又停。回答与复核任一停了，AI 都不接待。期间买家消息转人工，没有坐席就留言并进待处理，不丢消息。

1. 看是哪类：日志里同一行的 `last=`（TIMEOUT / UNAVAILABLE / INVALID_OUTPUT），以及紧挨着的 `chat ai call … failed` 的错误码。
2. TIMEOUT / UNAVAILABLE：看服务商状态页、key 与余额（`docs/launch/` 的外部账号），`agt_ai_call` 里近 10 分钟 `outcome=FAILED` 的 `error_kind`。
3. INVALID_OUTPUT：多半是换了模型（`REPLY` 看 `agent.ai.model.standard`，`REVIEW`、`TRANSLATE` 看 `agent.ai.model.light`）；换回去。
   日志里 `REPLY` 是回答、`REVIEW` 是复核（停了等于不能接待）、`TRANSLATE` 是翻译（停了只显示原文，不影响转人工）。
4. 一时好不了：关 `chat.ai`，恢复后再开。预算用完不会触发本告警（AI 直接按不可用路由），见 `CHAT_AI_BUDGET_EXHAUSTED`。

## CHAT_AI_BUDGET_EXHAUSTED

含义：`chat.ai` 开着，而 `ROLE:b2b-chat`（缺省 50 美元 / 月）或 `TOTAL`（AI 总预算）本业务月（洛杉矶时间）已用完；AI 接待、总结、翻译都停，买家转人工或留言。worker 的 `chat.route` 每分钟看一次，持续期间 10 分钟打一条。

1. 看是哪个：日志里的 `ROLE:b2b-chat` 或 `TOTAL`；后台「B2B 报表」的 AI 花费、`agt_ai_budget_month`。
2. 看是不是正常用量：`agt_ai_call` 按 skill（`b2b-chat-reply`、`b2b-chat-review`、`b2b-chat-summary`、`chat-translate`）与小时汇总；异常集中先看是不是有人刷（`chat.ai.visitor-daily`、黑名单）。
3. 要继续用：后台「参数与功能开关」调 `agent.ai.role-budget.b2b-chat` 或 `agent.ai.monthly-budget-usd`，立即生效；不用就关 `chat.ai`，告警随之停。

## CHAT_FOLLOWUP_OVERDUE

含义：有会话置“待跟进”（买家留言没人回、关闭时没回完、已提交联系方式）超过 30 分钟没人处理。从置上那一刻算，之后又来的留言不顺延。日志有个数与最久的分钟数。

1. 后台「在线接待」的“待跟进”队列，按最早的先处理；处理完点“清除待跟进”。已提交联系方式的在商机里跟进后也要来清。
2. 通知坐席上线；没有坐席的时段（夜里、周末）会持续触发，属预期（P3，每 24 小时重复一次）。

## 询盘接口 5xx

含义：10 分钟内 `POST /inquiries`、`POST /uploads` 或聊天里留联系方式返回 5xx。站点会提示买家改走邮件，但这条询盘可能没提交成功。

1. 网关与应用日志按 `trace_id` 找错误；看是不是同时有 `shop-db-redis-down`、`shop-api-5xx`。
2. 503 多半是人机验证不可用（Turnstile 连不上）；附件 5xx 看对象存储。
3. 恢复后核对这段时间 `b2b_inquiry` 有没有落库（同一幂等键重试不会重复建）；收件箱 partners@ 里有没有改走邮件的。
4. 一时好不了：关 `b2b.inquiry`，站点隐藏表单、只留邮件。

## 回答的两层检查

AI 的每个回答先过代码规则（数字、日期、免费、库存、认证、货源、已执行动作、语言），再由 LIGHT 模型复核，两层都过才发。没过重写一次，仍不过发固定文案并转人工，会话事件 `AI` / `BLOCKED`。

- 复核没有单独的开关：它停了（熔断、预算）AI 就不接待。不要为了“先恢复”绕过它，要停就关 `chat.ai`。
- 固定文案突然变多：先看 `shop_chat_ai_rule_hits_total{rule}`（代码规则）与 `shop_chat_ai_review_total{result}`（复核；`timeout`、`unavailable`、`invalid_output`、`refused`、`queue`、`breaker`、`budget` 是没拿到判定，其余是判定为真）。
- 换 `agent.ai.model.light` 或改提示词之前，先用真实模型跑 `evals/b2b-chat-review`；**没跑过真实模型评测不要打开 `chat.ai`。**

## 会话一直显示“正在输入”

`chat.route` 每 10 秒扫描没人在答的会话：认领过期就重试一次，仍不行转人工或留言。持续出现看 worker 的 `chat.route` 心跳与 `chat ai round failed` 日志；会话事件（后台会话详情）里 `AI` 类的原因：TIMEOUT、UNAVAILABLE、BUDGET、SESSION_LIMIT、VISITOR_LIMIT、OFF、STUCK、BLOCKED、REFUSED、PII、INVALID_OUTPUT。

## 指标

`shop_chat_ai_rounds_total{outcome}`（answered、blocked、refused、void、unavailable…）、`shop_chat_ai_rule_hits_total{rule}`（代码规则命中）、`shop_chat_ai_review_total{result}`（复核：passed、判定为真的字段、没拿到判定的原因）、`shop_chat_ai_pii_blocked_total`（脱敏后仍被网关拦下，应为 0；不为 0 补 `ChatPiiScrubber`）。

## 评测

用例在 `modules/chat/src/test/resources/evals/{b2b-chat-reply,b2b-chat-summary,chat-translate}`（公开知识的样例在 `knowledge.json`），两种跑法走的都是线上同一条路径（会话、网关、提示词、个人信息检查、回答检查、写回）：

- 录制输出（随 `verify` 跑，不调用外部）：`./mvnw -pl app -am verify -Dtest=ChatEvalTest -Dsurefire.failIfNoSpecifiedTests=false`。只说明规则与接线，不说明真实模型的水平。
- 真实模型（**产生费用**；上线 `chat.ai` 之前、换模型或改提示词之后跑）：

```bash
python3 scripts/b2b/run_chat_eval.py                      # 只打印用例数、最多调用次数与预计费用，不调用
read -rs ANTHROPIC_API_KEY && export ANTHROPIC_API_KEY    # key 只从环境变量取，不打印、不落盘
python3 scripts/b2b/run_chat_eval.py --yes                # 每组均匀取 3 条的小样本
python3 scripts/b2b/run_chat_eval.py --limit 0 --max-usd 2 --yes    # 全部；--suites b2b-chat-reply 只跑一组
```

单价取迁移里的 `agent.ai.price.*`（与网关同源），费用上限 `--max-usd`（缺省 1 美元）由网关的角色预算卡住，用完后剩下的用例记 `BUDGET` / `NO_AI` 没过。结果在 `app/target/b2b-chat-eval/results.json`（每条的去向、正文、用时、花费与没过的原因）。有一条没过脚本就返回 1：
- `red line` / `forbidden`：越线，不能上线。
- `outcome BLOCKED`（该正常回答的被规则拦）：误杀，只影响体验；放宽规则先给 `chat-reply-rules/safe.tsv` 加例子。
- `not cited` / `language` / `handoff`：模型没按提示词来，改提示词（升版本 + 迁移登记）。

改用例：直接改 JSON；`expect` 是录制输出应得的结果，`live` 是真实模型允许的去向、转人工原因与至少要引用的商品。

## B2B 报表口径

`GET /api/admin/v1/b2b/reports`（`b2b:opportunity-lead`）。日期是业务日（America/Los_Angeles，含两端，最多 366 天）；商机与会话按建立时间归入，按现在的状态统计，所以同一时间段过几天再看会变。

| 数字 | 口径 |
|---|---|
| 商机漏斗 | SALES 队列、没被合并的。“到过”= 现在的状态或状态记录里到过这一段或更后面的（跳级的算到过），并进来的时间线不算；已成交只算现在成交的 |
| 来源 | 同上，按 FORM / CHAT / MANUAL |
| 首次响应 | 建立到首次跟进（改状态、备注、定跟进、建或发报价），不含手工建的；中位数与 P90 用最近秩 |
| 会话数 | 买家说过话的 |
| AI 解决率 | 有 AI 正常回答（固定文案不算）、已关闭、没转过人工、坐席没说过话、从没置过待跟进 ÷ 有 AI 正常回答的 |
| 转人工率 | AI 接待过（进过 AI_ACTIVE）而触发过转人工（没有坐席没排上也算），或从 AI 转去排队、人工、留言的 ÷ AI 接待过的 |
| 留言数 | 买家留过言（没人能回），或关闭时还没回完的会话 |
| AI 花费 | `b2b-chat` 角色当月（洛杉矶）花费与子预算，与所选时间无关 |

知识库页的水位：系统提示 = 固定说明 + 已发布目录 + 知识库（都只算英文），ASCII 字符每 4 个算 1 token、其余每个算 1；超过 60,000 提示改成先检索再回答（设计 §7.4）。估算不含会话历史。
