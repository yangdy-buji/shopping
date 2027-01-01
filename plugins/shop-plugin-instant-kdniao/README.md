# shop-plugin-instant-kdniao — 快递鸟即时配送

| 项 | 值 |
|---|---|
| 包 code | `instant-kdniao` |
| 提供方 | `kdniao-instant` |
| 契约 | `shop-spi-instant` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
中国站同城即时配送：一个快递鸟账号下询价、叫骑手、取消、查单，接收骑手状态推送。可用运力：顺丰同城、闪送、达达、UU、蜂鸟。平台经 channel-logistics 的 `InstantDeliveryApi` 调用，只有履约模块能用。

## 启用条件
| 条件 | 说明 |
|---|---|
| Profile | `cn`。美国站与 B2B 站不绑定 |
| 站点 / 身份 | `vsshop.2c` 的 `instant.providers: [kdniao-instant]`，连接 `kdniao-instant-main` |
| 凭证（secrets 文件） | `apiKey` → `SHOP_SECRET_<环境>_KDNIAO_INSTANT_API_KEY`（可用 `KDNIAO_INSTANT_API_KEY_REF` 改引用） |
| 必填参数 | `KDNIAO_INSTANT_CUSTOMER_CODE`（快递鸟用户 ID） |
| 可选参数 | `KDNIAO_INSTANT_COURIERS`（缺省 `SF_INTRA_CITY,SHANSONG`）、`KDNIAO_INSTANT_NOTIFY_URL`、`KDNIAO_INSTANT_BASE_URL`（填了就发到这里：沙箱或模拟服务）、`KDNIAO_INSTANT_ENVIRONMENT`（缺省 `SANDBOX`）、两个超时 |
| 快递鸟后台 | 单独开通“即时配送”并充值；推送地址随单下发，不用登记 |

## 未启用或不可用时
- 用户 ID 或 ApiKey 不齐：health 为 DOWN，`InstantDeliveryApi.ready()` 为 false，即时配送不可选，其他配送方式不受影响。
- 包加载失败：应用照常启动，按渠道不可用处理。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 运维：[`docs/runbook/cn-kdniao.md`](../../docs/runbook/cn-kdniao.md)“即时配送”
