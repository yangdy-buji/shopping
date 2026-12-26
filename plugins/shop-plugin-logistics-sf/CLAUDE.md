# shop-plugin-logistics-sf — 顺丰开放平台接入包

> 规格：中国站设计 §5.7；变更 `docs/design-changes/cn-site.md` cn-#126；运维 `docs/runbook/cn-sf.md`；接口文档 open.sf-express.com（API 文档页）；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-logistics` 1.4 的 `ShippingProvider`（包 code `logistics-sf`，提供方 code `sf`，`critical=false`）。能力 LABEL、RETURN_LABEL、VOID（`SfLabels`），TRACKING、TRACKING_PUSH（`SfTracking`），DELIVERY_TIME、SHIPPING_COST（`SfShippingProvider`）。`SfClient` 发请求与归类错误（JDK `HttpClient`），签名 `SfCodec`，JSON 用包私有的 Jackson。

## 连接
- 凭证 `partnerId`、`checkWord`、`monthlyCard` 齐全 health 才 UP（不访问顺丰）；`pushToken` 可空，没配或短于 24 位时拒收推送。
- 参数 `sign-type`、`business-type`、`base-url`、`connect-timeout-ms`（500）、`read-timeout-ms`（1500，查时效）、`cost-timeout-ms`（10000，查运费）、`api-connect-timeout-ms`（3000）与 `api-timeout-ms`（10000，打单、取消、面单、轨迹）、`express-type` / `return-express-type`、`label-template`、`goods-name`。
- 生产 `https://sfapi.sf-express.com/std/service`（控制台显示、已实测；公开文档写的是 bspgw），沙箱 `https://sfapi-sbox.sf-express.com/std/service`。

## 行为要点
- 应答是两层：外层 `apiResultCode` A1000 只表示网关收到，业务结果在 `apiResultData`（字符串里的 JSON）；错误码字段带前导空格，先去空白再比较。
- 预计送达：一次会返回多个产品，只取 `businessType` 与所查产品完全一致的一条；`deliverTime` 是北京时间的起止两个时刻，常常相同；早于揽收时间的结果当作无效（沙箱固定返回 2020-10-01）。
- 实际运费：费用按 `type` 判断，不看 `name`（会缺失或对不上）；优惠类按绝对值扣减；到付不计。8148 / 8149 或合计不大于 0 视为还没出账，返回空。生产环境的清单运费还没有验证过。
- 客户订单号 `SfCodec.orderId` = 幂等键可读部分 + 摘要（含收寄件信息）：重试不变，改过地址换新号（顺丰对用过的订单号只返回第一次的结果）；最长 43 位，和运单号合成的引用要放进平台 64 位的列。
- 防重复下单在 `createShipment` 里：文档对重复订单号有两种说法（返回第一次的运单号 / 报 8016），都处理（沙箱实测：刚下的单返回第一次的运单号，取消过的报 8016）；8016 用查单接口取回，查不到按结果未知；查单报 8037 / 8253（订单号已取消）时没有有效运单、也不能再用这个号，按被拒处理。`findPurchased` 不支持（平台不会调）。认不出的错误码一律结果未知。
- `filterResult` 3 = 不可收派，即使 `success` 为真也是被拒；1（人工确认）有运单号就当买到，没有按结果未知。
- 面单：引用 `sf:订单号:运单号`，不存顺丰的链接（含顾客编码、会过期）；下载时现取（取消过的运单也还能取到，不能拿它判断运单是否有效；失败应答没有错误码），令牌只发给 https 的 sf-express.com 域名。模板编码末尾的顾客编码运行时拼。
- 退货：收寄件人对调、通知上门取件；按寄付月结记到我们的卡（沙箱能下单和取消，没有对生产验证）。
- 推送没有签名：平台入口把地址最后一段放进 `WebhookRequest.PATH_TOKEN`，这里比对；内容只当触发信号，按订单号回查。回查失败抛可重试（不能抛 INVALID_REQUEST，平台会当成验签失败）。
- 轨迹状态以 `firstStatusCode` 为准，没有时按操作码表。
- 应答里有收寄件人姓名电话：不记日志、不入库；日志只带错误码。

## 测试
`SfShippingProviderTckTest`（物流 TCK）、`SfShipmentTest`（打单、去重、取消、面单、轨迹、推送）、`SfFlowTest`（签名与表单、产品过滤、无效日期、费用合计、错误码）。桩数据全部虚构。
