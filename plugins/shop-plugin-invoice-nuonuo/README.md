# shop-plugin-invoice-nuonuo — 诺诺电子发票

| 项 | 值 |
|---|---|
| 包 code | `invoice-nuonuo` |
| 提供方 | `nuonuo` |
| 契约 | `shop-spi-invoice` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
中国站电子发票：经诺诺开放平台开具蓝票（数电普票 / 专票）、按订单号查询开票结果。不做红冲与推送（平台转人工红冲、靠查询轮询）。平台的 `invoice` 模块经 channel-tax 的 `InvoiceChannelApi` 调用它。

## 启用条件
| 条件 | 说明 |
|---|---|
| Profile | `cn`。美国站与 B2B 站不绑定 |
| 站点 / 身份 | `vsshop.2c` 的 `invoice.providers: [nuonuo]`，连接 `nuonuo-main` |
| 配置项 | `shop.invoice.enabled: true`（profile `cn` 已设） |
| 凭证（secrets 文件） | `appKey` → `SHOP_SECRET_<环境>_NUONUO_APP_KEY`；`appSecret` → `SHOP_SECRET_<环境>_NUONUO_APP_SECRET`（可用 `NUONUO_APP_KEY_REF` / `NUONUO_APP_SECRET_REF` 改引用） |
| 必填参数 | `NUONUO_SELLER_TAX_NO`（销方税号）、`NUONUO_CLERK`（开票员） |
| 可选参数 | `NUONUO_BASE_URL`（缺省生产网关；沙箱 `https://sandbox.nuonuocs.cn/open/v1/services`，沙箱税号 339902999999789113）、`NUONUO_TOKEN_URL`、`NUONUO_ENVIRONMENT`（缺省 `SANDBOX`）、两个超时 |
| 运行参数 | 运费税收分类编码 `invoice.freight-tax-code`（sys_config，待会计确认） |

## 未启用或不可用时
- 凭证、税号或开票员不齐：health 为 DOWN，开票按渠道不可用重试。
- 包加载失败：应用照常启动，开票按渠道不可用处理。
- accessToken 30 天最多换 50 次，进程内缓存 24 小时，频繁重启会多耗次数。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 运维：[`docs/runbook/cn-tax-invoice.md`](../../docs/runbook/cn-tax-invoice.md)
