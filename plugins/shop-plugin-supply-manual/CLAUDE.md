# shop-plugin-supply-manual — 人工供应商接入包

> 规格：供应链页「通用性验证」（人工供应商列：只实现 Order / Health，其余由后台录入）、「核心流程 3、4」（`docs/design/01-总纲/17-供应链（货源与供应商对接）.md`）；SPI 规范页「业务包」（包无状态、不建表）；计划 `docs/plans/platform-spi-wave3.md` S4 与「总控决定」；设计变更 `docs/design-changes/platform-spi.md` #350–#369；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-supply` 的 `SupplierProvider`（包 code `supply-manual`，提供方 code `manual`，`critical=false`）。没有 API 的货源先用它上线：采购单出现在后台「人工采购单」页，运营录入接单（供应商订单号、实付）与运单号，平台按标准事件推进。以后该供应商有了 API，只把连接的提供方换掉。

## 声明
- 能力只有 `PARTIAL_SHIPMENT`（总控决定 S4：**不声明** `ORDER_LOOKUP_BY_EXTERNAL_REF`，提交结果未知时平台转人工）。
- 履约模式 DROPSHIP_TO_CONSUMER、SHIP_TO_WAREHOUSE；付款方式 OFFLINE（不提供付款端口）；不推送（无 webhook 端口）；没有目录、库存、运费、索赔端口。
- `health` 恒 UP（不访问外部）。

## 协议（续传状态，扁平 JSON、值全是字符串；平台 `modules/supply` 的 `ManualFulfillmentService` 写同一格式）
| 状态 | `submit` 的结果 |
|---|---|
| 空 / `{"stage":"WAITING_OPERATOR"}` | `InProgress(WAITING_OPERATOR, 15 分钟)`：采购单停在提交中，出现在后台「待接单」 |
| `{"stage":"ACCEPTED_BY_OPERATOR","extOrderId":"…","actualTotal":"12.34","currency":"USD"}` | `Accepted`：引用 = (extOrderId，没录为 `MAN-<采购单号>`；属性 `channel=manual`)，成本只有总额（`CostBreakdown.totalOnly`，没录实付取预期总额） |
| `{"stage":"REJECTED_BY_OPERATOR","reasonCode":"OUT_OF_STOCK"}` | `Rejected`（原因码不认识时 OTHER），平台按原因换源或发 `PurchaseOrderFailed` |
| 其他 | `INVALID_REQUEST(ADAPTER_STATE_INVALID)` |

平台写入前校验：extOrderId 只含 `[A-Za-z0-9._-]`（≤ 64），金额为非负两位小数，原因码为 `RejectReasonCode` 名称；包按简单正则解析。

## 查询
- `get` / `getBatch`（逐单）只凭引用给出 `ACCEPTED`、不带运单与成本：供应商侧进展没人知道，运单与签收由运营在平台录入（平台是事实来源），对账（`supply.po-reconcile`）对人工采购单不改动任何东西。
- `findByExternalRef` 抛 UNSUPPORTED；`cancel`、`updateAddress` 用契约默认的 UNSUPPORTED（平台开人工拦截工单 / 拒绝改址）。

## 依赖
provided：shop-spi-supply、bmf、spring-context。没有私有依赖。

## 测试
- `ManualSupplierProviderTckTest`（货源 TCK；`externalProgress` 模拟运营接单，供应商订单号由采购单号确定推出）。跳过 8 个（17 个通过）：故障钩子 429 / 5xx / 鉴权（不访问外部）、结果未知两例（不声明反查）、付款幂等（无付款端口）、webhook 两例（不推送）。
- `ManualSupplierProviderTest`：各阶段结果、缺省值、非法状态、查询。
- 从 zip 加载、经运行时调用：app 的 `ManualSupplierFlowIntegrationTest`。
