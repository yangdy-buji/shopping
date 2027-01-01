# shop-plugin-instant-kdniao — 快递鸟即时配送接入包

> 规格：`docs/design/01-总纲/24-门店自提与即时配送.md` §6；变更 cn-#170；快递鸟即时配送接口文档 V20260409；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-instant` 1.0 的 `InstantProvider`（包 code `instant-kdniao`，提供方 code `kdniao-instant`，`critical=false`），能力 QUOTE、ORDER、CANCEL、CALLBACK。报文 `KdniaoInstantCodec`，HTTP 用 JDK `HttpClient`（HTTP/1.1），JSON 用包私有的 Jackson。

## 和快递鸟电子面单的区别
- 地址 `https://api.kdniao.com/tcpapi/orderdist`；表单字段是小驼峰 `requestData`、`customerCode`、`interfaceType`、`dataSign`，没有 DataType；签名算法相同。

## 行为要点
- 没有门店编码按个人业务下单（`storeBusinessType = 2`），顺丰同城、闪送可用；达达、蜂鸟要先建门店并审核。
- 下单 2004（编号重复）按结果未知：快递鸟不给原单号，查单又只认它的单号，靠推送认回来。
- 取消被拒再查一次单，分清“已取货”（TOO_LATE）与“其实已取消”；105 / 2999 且查单也失败才是结果未知。接口取消成功后快递鸟不推 500，由平台落状态。
- 推送：去重键 `状态:摘要`（不超过 64 位）；206 只带最终费用，没有状态；应答是 JSON，带 `kdnOrderCode`。
- 签名错误按说明文字含“签名”认作鉴权失败：2027-01-01 用真实接口核对，返回 `500 签名验证不通过`；签名算法与电子面单的 ApiKey 通用（真实询价返回 2003 未开通）。
- 日志不记报文；被拒说明去掉收发件人信息与长数字后才返回。

## 测试
`KdniaoInstantProviderTckTest`（TCK，只在 `plugin-tck` 执行里跑，不要用 `-Dtest` 单独指定）、`KdniaoInstantFlowTest`。整链在 `app` 的 `CnSiteIntegrationTest#kdniaoInstantDeliveryDispatchesARiderAndAcceptsPushes`。下单、取消、推送只对桩与模拟服务验证过；真实接口只核对了签名与未开通时的应答。
