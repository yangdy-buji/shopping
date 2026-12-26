# shop-plugin-logistics-sf — 顺丰开放平台接入包

> 规格：中国站设计 §5.7；变更 `docs/design-changes/cn-site.md` cn-#126；运维 `docs/runbook/cn-sf.md`；接口文档 open.sf-express.com（API 文档页）；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-logistics` 1.4 的 `ShippingProvider`（包 code `logistics-sf`，提供方 code `sf`，`critical=false`）。能力 DELIVERY_TIME（EXP_RECE_QUERY_DELIVERTM）、SHIPPING_COST（清单运费）。HTTP 用 JDK `HttpClient`，签名 `SfCodec`，JSON 用包私有的 Jackson。

## 连接
- 凭证 `partnerId`、`checkWord` 齐全 health 才 UP（不访问顺丰）；`monthlyCard` 可空，查时效时带上。
- 参数 `sign-type`、`business-type`、`base-url`、`connect-timeout-ms`（500）、`read-timeout-ms`（1500，查时效）、`cost-timeout-ms`（10000，查运费）。
- 生产 `https://sfapi.sf-express.com/std/service`（控制台显示、已实测；公开文档写的是 bspgw），沙箱 `https://sfapi-sbox.sf-express.com/std/service`。

## 行为要点
- 应答是两层：外层 `apiResultCode` A1000 只表示网关收到，业务结果在 `apiResultData`（字符串里的 JSON）；错误码字段带前导空格，先去空白再比较。
- 预计送达：一次会返回多个产品，只取 `businessType` 与所查产品完全一致的一条；`deliverTime` 是北京时间的起止两个时刻，常常相同；早于揽收时间的结果当作无效（沙箱固定返回 2020-10-01）。
- 实际运费：费用按 `type` 判断，不看 `name`（会缺失或对不上）；优惠类按绝对值扣减；到付不计。8148 / 8149 或合计不大于 0 视为还没出账，返回空。生产环境的清单运费还没有验证过。
- 应答里有收寄件人姓名电话：不记日志、不入库；日志只带错误码。

## 测试
`SfShippingProviderTckTest`（物流 TCK）、`SfFlowTest`（签名与表单、产品过滤、无效日期、费用合计、错误码）。桩数据全部虚构。
