# shop-plugin-logistics-kdniao — 快递鸟接入包

> 规格：中国站设计 §5.7（`docs/design/01-总纲/23-中国站（vsshop.cn）.md`）；变更 `docs/design-changes/cn-site.md` cn-#33；计划 `docs/plans/cn-site.md` C3-3a；运维 `docs/runbook/cn-kdniao.md`；快递鸟技术文档 v6.0（官网文档页）；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-logistics` 1.1 的 `ShippingProvider`（包 code `logistics-kdniao`，提供方 code `kdniao`，`critical=false`）。能力 LABEL、RETURN_LABEL、VOID、TRACKING、TRACKING_PUSH（不比价、不校验地址、无交接单）。HTTP 用 JDK `HttpClient`，签名 `KdniaoCodec`，JSON 用包私有的 Jackson。

## 连接
- 一条连接 = 一家快递公司的电子面单账号；凭证 `apiKey`（请求签名与推送验签）、`customerName` / `customerPwd`（顺丰不需要）。
- 参数：`ebusiness-id`、`shipper-code`（缺省 SF）、`exp-type`（2 顺丰标快）、`return-exp-type`（退货，空则同 `exp-type`）、`outbound-pickup`（发货件也通知快递员上门，缺省 false，中国站连接设 true）、`pay-type`（3 月结）、`month-code`、`template-size`、`goods-name`（商品）、`base-url`（填了全部接口发到这里：沙箱或测试桩）、`connect-timeout-ms` / `read-timeout-ms`、平台下发的 `carrier-mapping`。
- 用户 ID 与 ApiKey 齐全 health 才 UP（不访问快递鸟）。

## 行为要点
- 应答一律 HTTP 200，以 `Success` / `ResultCode` 判定；被拒原因：204 / 207 余额或单号不足，201 / 202 / 216 / 225 地址，209 / 210 / 212 / 213 / 219 / 221 承运商；203 / 104 / 211 鉴权；405 限流；请求格式类为 INVALID_REQUEST；其余与超时为结果未知。取消（1147）与轨迹查询失败用同一张码表（`throwIfNotBusiness`，#851）：鉴权、405、224 / 无 ResultCode、请求格式类抛异常（作废留在 REQUESTED 由任务重试），只有其余业务结果才是取消被拒（REJECTED）或查无轨迹（空列表）；终态码待真实账号对手册核对。
- 订单编号 = `KdniaoCodec.orderCode(幂等键)`；106（重复）带运单号即按买到处理。`findPurchased` 抛 UNSUPPORTED（平台不登记供应商运单，不会调用）。
- 供应商运单号与面单引用：`快递公司:订单编号:运单号`（面单地址前加 `kdniao:`）；顺丰面单 PDF（1157 → TemplateUrl 下载），其他 HTML、下载不支持。
- 退货：收发件人对调（买家寄回仓库）。重量盎司换千克（3 位小数）。
- 推送：`parseAll` 每单一条通知；有轨迹为 TRACKING，否则 IGNORED；应答 JSON（`KdniaoCodec.ack`）。轨迹点 Action 优先，否则最后一点用整单 StateEx / State、其余在途。
- 日志不记报文（含收寄件人）。

## 依赖
provided：shop-spi-logistics、bmf、spring-context、slf4j-api。私有：jackson-databind / jackson-core（3.x）、jackson-annotations（2.x）、shop-plugin-kit（接入包公共库，#843）。

## 测试
`KdniaoShippingProviderTckTest`（物流 TCK；中国地址、人民币邮资、购买幂等钩子）；`KdniaoFlowTest`（签名与表单、退货对调、106、1157 面单文件、取消、多单推送与应答、去重键、账号核对、即时查询与订阅、技术文档签名示例）。

## C3-3b（cn-#34）
- 退货件（`ShipmentDirection.RETURN`）下单带 `IsNotice = 0`，通知快递员上门取件；正向件只在 `outbound-pickup = true` 时带（cn-#119），否则由仓库按日交接

## C3-3e（cn-#49，上线修正）
- 要求物流契约 1.2（`spiRequires shop-spi-logistics:[1.2,2.0)`）。
- 轨迹：连接参数 `tracking-tier` 缺省 `paid`，订阅 8008、查询 8001（增值版）；`free` 为免费测试接口 1008 / 1002（沙箱与开通首月）。
- 顺丰、中通订阅与查询带 `TrackingHint` 的手机号后四位（`CustomerName`）；其他快递公司与没有提示时不传。
- 面单 `Remark` 截到 20 字（手册 3.4.7）。
- 测试：`KdniaoFlowTest.paidTrackingIsTheDefaultAndSfCarriesThePhoneTail`、`labelRemarkIsCutToTwentyCharacters`；原 `trackingQueryAndSubscribe` 显式设 `tracking-tier = free`。

## 上线改动（cn-#93）
- 顺丰下单固定传 `LogisticsRouteCode=OPEN`（返回 PDF 面单；需快递鸟技术给账号开通）；面单文件 1157 只在下单后 24 小时内有效，由履约打单后立即取回保存。
- `IsNotice=0`（退货与打开 `outbound-pickup` 的发货件）必带 `StartDate` / `EndDate`：`pickupSlot`，北京时间 16 点前约当天、之后约次日 9–18 点。
- 现行编码表业务失败多为 105 + `Reason`：`businessFailure` 按关键字分余额 / 账号 / 地址，认不出按结果未知。`Reason` 经 `reason()` 去掉收寄件人信息与 5 位以上数字、截 80 字后才进 `providerCode` 与异常说明。
- 订阅与即时查询同一地址 `https://api.kdniao.com/api/dist`。
