# shop-plugin-support-stub — 外部客服工具通用桩

| 项 | 值 |
|---|---|
| 包 code | `support-stub` |
| 提供方 | `stub`（库里与对外仍写大写 `STUB`） |
| 契约 | `shop-spi-support` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
外部客服工具（Gorgias / Zendesk 选定前）的通用桩：按共享密钥 HMAC-SHA256 校验客服工具推来的 webhook 与侧栏请求（`x-support-timestamp` + `x-support-signature`），把平台定义的通用 JSON 解析成工单事件。出站调用（取会话、回写字段）什么都不做。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站：`vsmall.2c` 的 `support.providers: [stub]`，连接 `support-stub`。中国站、B2B 站不绑定 |
| 凭证 | `secret` ← `SUPPORT_TOOL_STUB_SECRET`（`env:` 引用 `shop.channel.support.stub.secret`）；为空时一律拒绝 |
| 参数 | 签名时间窗 `tolerance-seconds`（`application.yml` 固定 300） |
| 入口 | webhook `/webhooks/support/stub/support-stub`（旧路径 `/webhooks/support/stub` 用默认连接，同一个） |
| 功能开关 | 无 |

## 未启用或不可用时
包被停用或加载失败时 webhook 回 503、出站调用失败，应用照常启动。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
