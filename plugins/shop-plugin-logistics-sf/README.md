# shop-plugin-logistics-sf — 顺丰开放平台

| 项 | 值 |
|---|---|
| 包 code | `logistics-sf` |
| 提供方 | `sf` |
| 契约 | `shop-spi-logistics` `[1.4,2.0)` |
| 关键包 | 否 |

## 作用
中国站物流：直接对接顺丰开放平台（丰桥）。能打单（发货与退货上门取件）、取消、取面单 PDF、查轨迹、收路由推送、查预计送达和实际运费。能不能用作当前物流提供方由后台切换决定，缺省是快递鸟。

## 启用条件
| 条件 | 说明 |
|---|---|
| Profile | `cn`。美国站与 B2B 站不绑定 |
| 站点 / 身份 | `vsshop.2c` 的 `logistics.providers` 含 `sf`，连接 `sf-open`；`shop.channel.logistics.providers` 含 `sf`。排在第一位的才是当前提供方，缺省是 `kdniao` |
| 凭证（secrets 文件） | `partnerId`（顾客编码）→ `SHOP_SECRET_<环境>_SF_PARTNER_ID`；`checkWord`（校验码）→ `SHOP_SECRET_<环境>_SF_CHECK_WORD`；`monthlyCard`（月结卡号）→ `SHOP_SECRET_<环境>_SF_MONTHLY_CARD`；`pushToken`（推送地址密钥，可空）→ `SHOP_SECRET_<环境>_SF_PUSH_TOKEN` |
| 可选参数 | `SF_ENVIRONMENT`（缺省 `SANDBOX`，正式环境 `LIVE`）、`SF_BASE_URL`（填了所有请求发到这里）、`SF_SIGN_TYPE`（`simple` 缺省 / `standard`，与顺丰控制台里应用的设置一致）、`SF_BUSINESS_TYPE`（缺省 2 顺丰标快）、`SF_EXPRESS_TYPE` / `SF_RETURN_EXPRESS_TYPE`（打单的快件产品）、`SF_LABEL_TEMPLATE`（面单模板，缺省 100×150 毫米）、`SF_GOODS_NAME`、`SF_CONNECT_TIMEOUT_MS`、`SF_READ_TIMEOUT_MS`、`SF_API_CONNECT_TIMEOUT_MS`、`SF_API_TIMEOUT_MS` |

仓库是公开的：顾客编码、校验码、月结卡号都不要写进仓库。

## 未启用或不可用时
- 凭证不齐：health 为 DOWN，后台不能选顺丰。
- 查预计送达超时、报错或没有结果：履约按“仓到省份天数”估算，不影响下单。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 运维：[`docs/runbook/cn-sf.md`](../../docs/runbook/cn-sf.md)
