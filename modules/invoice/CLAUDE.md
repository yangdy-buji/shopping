# invoice — 电子发票（中国站 C3-4c，变更 cn-#39）

## 职责
- 买家按子单申请开票、改抬头；子单完成后开蓝票；退款或改抬头后先红冲、再按剩余金额重开；全额退款无需开票。
- 表：`invoice_request`（一子单一行，存抬头——个人信息，日志与事件不带）、`invoice_record`（每次提交一张票，记录号 = 服务商请求号，幂等键）。
- 开关 `shop.invoice.enabled`（缺省跟随 `shop.site.tax-inclusive`；中国站打开，美国站接口 404）。

## 对外 api（`com.yuanyuan.invoice.api`）
- `InvoiceBuyerApi`：apply（按子单幂等）、get、list；web-buyer `/api/buyer/v1/invoices`。
- `InvoiceAdminApi`：list、get、retry（FAILED）、confirmManualRed（RED_MANUAL 回填红票号码）；web-admin `/api/admin/v1/invoices`（trade:order:read / trade:order:operate，审计 invoice:*）。
- 错误码前缀 `INVOICE_`（`InvoiceError`），文案在 common-core i18n。
- 发布事件 `events.invoice.InvoiceIssued`、`InvoiceReversed`（带 bizCode，不带抬头）。

## 依赖
- `trade :: api` 的 `InvoiceSourceApi`（行净额、未退数量、税码、下单税率、运费余额；只给 invoice）。
- `channel-tax :: api` 的 `InvoiceChannelApi`（开蓝票、红冲、查询；只给 invoice）。
- 订阅 `OrderCompleted`、`OrderClosed`、`OrderRefundRecorded`（交易把售后退款记入子单之后发出；不要改回直接订阅 `AftersaleRefunded`：与交易并行消费会读到退款前的子单而漏掉红冲，cn-#53）；运行参数 `invoice.freight-tax-code`（运费行税码，19 位，没配且有运费 → FAILED）。

## 规则（改动前先读）
- 决策是纯函数 `domain.InvoicePlan`：行税额按净额重算（不按比例摊原税额）；有效蓝票与应开一致 → ISSUED，否则先红冲（RETURN / WRONG_ISSUE）。
- 对账（`InvoiceService.reconcile`）在申请行锁（SELECT … FOR UPDATE）内进行，只写状态与记录，**不调服务商**；同一申请同时最多一张在途记录（current_record_no），一张蓝票最多一张有效红票（唯一键 red_of，失败的红票清空 red_of）。
- 服务商只在 `InvoiceProcessor`（任务 `invoice.issue`）里、事务外调用：先条件更新占住（租约 5 分钟），再在申请行锁内用占住后的 version 记结果。结果未知先查后提，同一请求号重提不会重复开具。
- 服务商不支持红冲（诺诺）→ RED_MANUAL，等运营回填。
- 开具后最多改一次抬头；在途或待人工红冲时不能改。

## 设计分页
- 23-中国站（vsshop.cn）§5.8；系统交互 §5 事件目录；超时与定时任务（invoice.issue）；变更 `docs/design-changes/cn-site.md` cn-#39；runbook `docs/runbook/cn-tax-invoice.md`。

## 商家开票（变更 iteration-5 #1073）
- 平台入驻商家的子单 `invoice_request.seller_id` 有值：不调服务商，记录停在 `SELLER_TODO` / `RED_MANUAL` 等商家处理，`InvoiceProcessor` 不碰这些记录；运营的重试和回填也不适用。
- `SellerInvoiceApi`（只给 web-seller）：每个方法都带 sellerId 校验归属；`issue` 对已开具的记录是更正。`pdf_url` 存的是对象键，出参时换成 1 小时有效的地址。
- 测试：`InvoicePlanTest`；app `CnSiteIntegrationTest`。
