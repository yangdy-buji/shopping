# shop-plugin-supply-cj — CJdropshipping 货源接入包

> 规格：供应链页「CJdropshipping 开放 API 调研」「CJ 接入包实现」「CJ 适配器实现要点」「非功能要求」（`docs/design/01-总纲/17-供应链（货源与供应商对接）.md`）；SPI 规范页「能力提供方的统一外形」「业务包」；计划 `docs/plans/platform-spi-wave4.md` S5；设计变更 `docs/design-changes/platform-spi.md` #362–#369（S3c 运费预询价 #348、#349）；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-supply` 的 `SupplierProvider`（包 code `supply-cj`，提供方 code `cj`，`critical=false`）：CJ API 2.0 直连（JDK HttpClient，HTTP/1.1，请求头 `CJ-Access-Token`），Jackson 3 是私有依赖（三个坐标同 payment-paypal）。核心侧（采购单状态机、收件箱、对账、换源）在 `modules/supply`，本包无状态（续传状态由平台存）。

## 声明
能力 `CATALOG_SEARCH`、`STOCK_QUERY`、`FREIGHT_QUOTE`、`ORDER_LOOKUP_BY_EXTERNAL_REF`、`ORDER_BATCH_QUERY`、`ORDER_CANCEL_BEFORE_PAYMENT`、`ORDER_MAY_SPLIT`、`PARTIAL_SHIPMENT`、`CLAIM_REFUND`、`CLAIM_RESHIP`、`WALLET_BALANCE`、`WALLET_STATEMENT`（契约 1.1，`wallet/billingHistory`，#904）、`SANDBOX`（恒声明，#364）；描述 contractVersion 1.1、`spiRequires` `shop-spi-supply:[1.1,2.0)`；全部端口；履约直发消费者、付款预付余额；推送主题全部 7 个，webhook 应答时限 3 秒。

## 连接（部署配置 `cj-main`）
凭证 `apiKey`（换 token）、`openId`（webhook 验签）；参数 `base-url`（缺省 CJ 正式地址）、`qps`（缺省 1）、`daily-points`（只展示）、`sandbox`（true 时下单带 isSandbox=1）、`logistic-name`（空 = 报价最便宜且 ≤ `max-delivery-days` 天；S3c 起核心预询后把选中的方式作为 preferredShippingOption 指定，非空时 `quoteShipping` 只返回该方式，核心也就只会选它）、`max-delivery-days`（10）、`relay-email`、`out-of-stock-codes`、`ship-from`（US）、`connect-timeout-ms`（3000）、`read-timeout-ms`（20000）、`max-pace-ms`（2000：令牌桶最多等这么久，更久抛 RATE_LIMITED）。

## 类
- `CjSupplierProvider`（入口、声明、health）、`CjPlugin`（BusinessPlugin）
- `CjHttp`（会话：积分申请 → 令牌桶 → 请求 → 信封；鉴权失败清令牌重试一次）、`CjAuth`（token 存 `ctx.tokens()`，提前 1 天过期，不调 logout）、`CjRateLimiter`、`CjErrors`（错误码表）、`CjCodec`（JSON、USD、时间）
- `CjOrderPort` + `CjSubmitFlow`（checkpoint NEW → ECHO? → CREATED → IN_CART → CONFIRMED → PARENT_READY，INTERCEPTED；每次 submit 最多一个改变 CJ 状态的请求）、`CjState`、`CjOrders`（详情 / 列表 / 成本）、`CjStatusMapping`
- `CjPaymentPort`、`CjCatalogPort`、`CjInventoryPort`、`CjQuotePort`（6 小时缓存）、`CjTrackingPort`、`CjClaimPort`、`CjWebhookPort` + `CjSignature`

## 与平台的约定（平台不能引用包的类，两边各写一份）
- `OrderStatusChanged.ref.attributes.previousSupplierOrderId`：订单 id 变化时的旧 id（核心 `SupplierEventHandler.PREVIOUS_SUPPLIER_ORDER_ID`，S5-1）
- 待付款（UNPAID）订单的视图 `cost` 给出应付拆分（货款 / 运费 postageAmount / 税 / 其他，合计 orderAmount），核心付款前据此分开校验货款与运费（S3c，契约 javadoc「待付款时可给出应付拆分」，货源 TCK `freightQuoteOptionCanBeUsedToSubmit`）
- 目录变体 attributes `dimsMm`（长x宽x高，毫米）、`hsCode`（核心 `SourceCatalogService.VARIANT_DIMS_MM / VARIANT_HS_CODE`）

## 测试
- `CjSupplierProviderTckTest`：货源 TCK 26 个用例（S3c 加运费预询价用例），0 跳过（进程内桩 `CjStubServer`，以 TCK 的 `TaxStubServer` 为底，故障按路径前缀注入）
- `CjSubmitFlowTest`（续传、ORDER_CODE_EXIST、缺货拒单、拦截与重试、物流方式选择）、`CjStatusMappingTest`、`CjSignatureTest`、`CjSupplierProviderTest`（错误码表、积分与 qps、非 USD、目录、库存、取消、health、webhook 各主题）、`CjPortsTest`（索赔、轨迹、类目、运费缓存、webhook 登记、按单号精确反查）
- app `CjSupplierFlowIntegrationTest`：从 zip 加载，对 cj-mock 容器跑通全链路；本地模拟服务 `deploy/docker/cj-mock`（README 有接口与控制端点；S3c 加 `/_mock/freight` 下单运费加价）

## 待沙箱确认（handoff「待账号到位后复演」）
重复单号的回显形态、`order/list` 的 orderNumber 过滤、ORDER 报文的 `originalOrderId`、LOGISTIC 报文的 `oldTrackingNumber`、DISPUTE 的 status 写法、拦截原因码（缺货的码）、`payBalanceV2` 对已付订单的应答。
