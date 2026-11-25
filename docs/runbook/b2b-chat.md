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

含义：某个实例的 AI 接待连续 5 次失败（服务商出错、20 秒超时、输出两次不合法），停 2 分钟后自动放行，再失败一次又停。期间买家消息转人工，没有坐席就留言并进待处理，不丢消息。

1. 看是哪类：日志里同一行的 `last=`（TIMEOUT / UNAVAILABLE / INVALID_OUTPUT），以及紧挨着的 `chat ai call … failed` 的错误码。
2. TIMEOUT / UNAVAILABLE：看服务商状态页、key 与余额（`docs/launch/` 的外部账号），`agt_ai_call` 里近 10 分钟 `outcome=FAILED` 的 `error_kind`。
3. INVALID_OUTPUT：多半是换了模型（`agent.ai.model.standard`）；换回去。
4. 一时好不了：关 `chat.ai`，恢复后再开。预算用完不会触发本告警（AI 直接按不可用路由），看后台 AI 用量，调 `agent.ai.role-budget.b2b-chat`。

## 会话一直显示“正在输入”

`chat.route` 每 10 秒扫描没人在答的会话：认领过期就重试一次，仍不行转人工或留言。持续出现看 worker 的 `chat.route` 心跳与 `chat ai round failed` 日志；会话事件（后台会话详情）里 `AI` 类的原因：TIMEOUT、UNAVAILABLE、BUDGET、SESSION_LIMIT、VISITOR_LIMIT、OFF、STUCK、BLOCKED、REFUSED、PII、INVALID_OUTPUT。

## 指标

`shop_chat_ai_rounds_total{outcome}`（answered、blocked、refused、void、unavailable…）、`shop_chat_ai_rule_hits_total{rule}`（回答检查命中）、`shop_chat_ai_pii_blocked_total`（脱敏后仍被网关拦下，应为 0；不为 0 补 `ChatPiiScrubber`）。
