# shop-plugin-logistics-easypost — EasyPost 物流

| 项 | 值 |
|---|---|
| 包 code | `logistics-easypost` |
| 提供方 | `easypost`（也是熔断器名） |
| 契约 | `shop-spi-logistics` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
美国站物流：比价、购买面单、作废、轨迹订阅与 webhook（X-Hmac-Signature 验签）、交接单（scan form）、收货地址校验；危险品按 USPS 新取值申报。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站：`vsmall.2c` 的 `logistics.providers: [easypost]`，连接 `easypost-main`；`shop.channel.logistics.providers: easypost`（缺省）。中国站 profile `cn` 改为 `kdniao`，不用本包 |
| 凭证 | `apiKey` ← `EASYPOST_API_KEY`；`webhookSecret` ← `EASYPOST_WEBHOOK_SECRET`（`env:` 引用 `shop.channel.easypost.*`） |
| 参数 | `EASYPOST_BASE_URL`（缺省 `https://api.easypost.com`，dev / 测试可指 easypost-mock）、`EASYPOST_LABEL_FETCH_BASE_URL`（服务端下载面单时改写 host，生产留空）、`EASYPOST_ENVIRONMENT`（缺省 `SANDBOX`） |
| 地址校验 | 另受 `ADDRESS_VERIFIER` 控制：缺省 `stub`（不调本包），设 `easypost` 才经本包校验（`deploy/env/prod.env` 已设） |
| 测试事件 | `EASYPOST_ACCEPT_TEST_EVENTS`：生产必须 `false`；对接模拟服务的 dev / staging 为 `true` |

## 未启用或不可用时
- 包加载失败或熔断打开：打单报渠道不可用（履约进重试与待办），地址校验跳过，应用照常启动。
- `webhookSecret` 为空：webhook 一律拒绝。`apiKey` 为空时仍会发请求（认证失败）。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 切换真实测试 key（测试 key 在 Roo 凭证库，编号见 runbook）：[`docs/runbook/easypost-test-mode.md`](../../docs/runbook/easypost-test-mode.md)
