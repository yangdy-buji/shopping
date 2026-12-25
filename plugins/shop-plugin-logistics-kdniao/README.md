# shop-plugin-logistics-kdniao — 快递鸟物流

| 项 | 值 |
|---|---|
| 包 code | `logistics-kdniao` |
| 提供方 | `kdniao` |
| 契约 | `shop-spi-logistics` `[1.2,2.0)` |
| 关键包 | 否 |

## 作用
中国站物流：经快递鸟下电子面单（顺丰出 PDF）、退货件上门取件、取消、轨迹订阅与即时查询、轨迹推送（一次多单）。不比价、不校验地址、没有交接单。一条连接对应一家快递公司的电子面单账号（缺省顺丰）。

## 启用条件
| 条件 | 说明 |
|---|---|
| Profile | `cn`。美国站与 B2B 站不绑定 |
| 站点 / 身份 | `vsshop.2c` 的 `logistics.providers: [kdniao]`，连接 `kdniao-sf`；`shop.channel.logistics.providers: kdniao` |
| 凭证（secrets 文件） | `apiKey` → `SHOP_SECRET_<环境>_KDNIAO_API_KEY`；`customerName` / `customerPwd` → `SHOP_SECRET_<环境>_KDNIAO_CUSTOMER_NAME` / `_CUSTOMER_PWD`（顺丰不需要；可用 `KDNIAO_*_REF` 改引用） |
| 必填参数 | `KDNIAO_EBUSINESS_ID`（快递鸟用户 ID）；顺丰月结卡号 `SHOP_SECRET_KDNIAO_MONTH_CODE`（secrets 文件） |
| 可选参数 | `KDNIAO_SHIPPER_CODE`（缺省 `SF`）、`KDNIAO_PAY_TYPE`（3 月结）、`KDNIAO_EXP_TYPE`（2 顺丰标快）、`KDNIAO_TRACKING_TIER`（`paid` 缺省，增值版 8008 / 8001；`free` 只用于沙箱与开通首月）、`KDNIAO_BASE_URL`（填了所有接口发到这里：沙箱或模拟服务）、`KDNIAO_ENVIRONMENT`（缺省 `SANDBOX`） |
| 快递鸟后台 | 推送地址填 `/webhooks/logistics/kdniao/kdniao-sf` |

备用快递公司（中通、圆通等）要另加连接（同一 ApiKey，不同 shipper-code 与客户号）。

## 未启用或不可用时
- 用户 ID 或 ApiKey 不齐：health 为 DOWN，打单报渠道不可用。
- 包加载失败：应用照常启动，打单按渠道不可用处理。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 运维：[`docs/runbook/cn-kdniao.md`](../../docs/runbook/cn-kdniao.md)
