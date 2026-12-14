# shop-plugin-supply-cj — CJdropshipping 货源

| 项 | 值 |
|---|---|
| 包 code | `supply-cj` |
| 提供方 | `cj` |
| 契约 | `shop-spi-supply` `[1.1,2.0)` |
| 关键包 | 否 |

## 作用
自营直发（一件代发）的 CJdropshipping API 2.0 对接：货源目录搜索、库存与运费询价、下单（可续传的多步提交）、余额付款、订单与物流查询、索赔（退款 / 补发）、余额流水、webhook 验签（7 个主题）。采购单状态机、对账、换源在平台 `modules/supply`，本包无状态。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站自营直发身份 `dropship.self.vsmall.2c` 的 `supply.providers: [cj, manual]`，连接 `cj-main`。中国站、B2B 站不绑定 |
| 后台登记 | 在后台「供应链 → 供应商与连接」登记 CJ 供应商并选连接 `cj-main`；供应链按采购单上记录的提供方与连接定向调用 |
| 功能开关 | **`supply.enabled`**（供应链总开关，关闭时任务全跳过、`/webhooks/supply/…` 返回 404）；按需打开 `supply.handoff`（直发单交给供应链）、`supply.po.submit`（提交采购单）、`supply.sync`（库存与成本同步）、`supply.offer-sync`、`supply.claims`、`supply.wallet-recon`。缺省全关 |
| 凭证 | `apiKey` → `SHOP_SECRET_<环境>_CJ_API_KEY`；`openId`（webhook 验签）→ `SHOP_SECRET_<环境>_CJ_OPEN_ID`（缺省引用 `secret:<环境>/cj/api-key`、`open-id`，可用 `CJ_API_KEY_REF` / `CJ_OPEN_ID_REF` 改） |
| 参数 | `CJ_BASE_URL`（缺省 CJ 正式地址，dev / staging 指 cj-mock）、`CJ_QPS`（按账号等级 1 / 2 / 4 / 6）、`CJ_SANDBOX`（true 时下单带沙箱标记）、`CJ_LOGISTIC_NAME`、`CJ_MAX_DELIVERY_DAYS`（10）、`CJ_RELAY_EMAIL`、`CJ_DAILY_POINTS`（只展示）、`CJ_ENVIRONMENT`（缺省 `SANDBOX`） |
| 外部前提 | 预发与生产必须是不同的 CJ 账号（每个 webhook 主题只能登记一个回调） |

## 未启用或不可用时
包加载失败或 CJ 不可用时，采购单提交循环按包不可用退避，应用照常启动；开关关闭时直发单停在待交接 / 待提交。

## 参考
- 实现细节与待沙箱确认的事项：[`CLAUDE.md`](CLAUDE.md)
- 沙箱：[`docs/runbook/cj-sandbox.md`](../../docs/runbook/cj-sandbox.md)；本地模拟服务 `deploy/docker/cj-mock`
