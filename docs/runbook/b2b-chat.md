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
4. 一时好不了：关 `chat.ai`，恢复后再开。预算用完不会触发本告警（AI 直接按不可用路由），看后台 AI 用量，调 `agent.ai.role-budget.b2b-chat`。

## 回答的两层检查

AI 的每个回答先过代码规则（数字、日期、免费、库存、认证、货源、已执行动作、语言），再由 LIGHT 模型复核，两层都过才发。没过重写一次，仍不过发固定文案并转人工，会话事件 `AI` / `BLOCKED`。

- 复核没有单独的开关：它停了（熔断、预算）AI 就不接待。不要为了“先恢复”绕过它，要停就关 `chat.ai`。
- 固定文案突然变多：先看 `shop_chat_ai_rule_hits_total{rule}`（代码规则）与 `shop_chat_ai_review_total{result}`（复核；`timeout`、`unavailable`、`invalid_output`、`refused`、`queue`、`breaker`、`budget` 是没拿到判定，其余是判定为真）。
- 换 `agent.ai.model.light` 或改提示词之前，先用真实模型跑 `evals/b2b-chat-review`；**没跑过真实模型评测不要打开 `chat.ai`。**

## 会话一直显示“正在输入”

`chat.route` 每 10 秒扫描没人在答的会话：认领过期就重试一次，仍不行转人工或留言。持续出现看 worker 的 `chat.route` 心跳与 `chat ai round failed` 日志；会话事件（后台会话详情）里 `AI` 类的原因：TIMEOUT、UNAVAILABLE、BUDGET、SESSION_LIMIT、VISITOR_LIMIT、OFF、STUCK、BLOCKED、REFUSED、PII、INVALID_OUTPUT。

## 指标

`shop_chat_ai_rounds_total{outcome}`（answered、blocked、refused、void、unavailable…）、`shop_chat_ai_rule_hits_total{rule}`（代码规则命中）、`shop_chat_ai_review_total{result}`（复核：passed、判定为真的字段、没拿到判定的原因）、`shop_chat_ai_pii_blocked_total`（脱敏后仍被网关拦下，应为 0；不为 0 补 `ChatPiiScrubber`）。
