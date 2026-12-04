import { request, type AdminComponents } from "@yuanyuan/api-client";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type AdminInvoice = S["InvoiceView"];
export type AdminInvoiceRecord = S["RecordView"];

const base = "/api/admin/v1/invoices";

/** 电子发票处理（中国站 C3-4c 接口，后台页 C4-2d1，cn-#46）。 */
export const invoiceAdminApi = {
  list: (status: string, orderNo?: string) =>
    request<AdminInvoice[]>(
      `${base}?status=${encodeURIComponent(status)}&limit=200${orderNo ? `&orderNo=${encodeURIComponent(orderNo)}` : ""}`,
    ),
  retry: (orderNo: string) =>
    request<AdminInvoice>(`${base}/${encodeURIComponent(orderNo)}/retry`, {
      method: "POST",
    }),
  manualRed: (recordNo: string, redInvoiceNo: string) =>
    request<AdminInvoice>(
      `${base}/records/${encodeURIComponent(recordNo)}/manual-red`,
      {
        method: "POST",
        body: { redInvoiceNo },
      },
    ),
};

export const INVOICE_STATUS: Record<string, { label: string; color: string }> =
  {
    PENDING: { label: t("待开具"), color: "default" },
    ISSUING: { label: t("开具中"), color: "processing" },
    ISSUED: { label: t("已开具"), color: "success" },
    RED_MANUAL: { label: t("待人工红冲"), color: "orange" },
    FAILED: { label: t("待人工处理"), color: "red" },
    CANCELED: { label: t("已取消"), color: "default" },
  };

/** 等待人工红冲的红票记录（type RED、status RED_MANUAL）：服务商不支持红冲时，在服务商后台红冲后回填红票号码。 */
export function pendingRedRecords(v: AdminInvoice): AdminInvoiceRecord[] {
  return (v.records ?? []).filter(
    (r) => r.type === "RED" && r.status === "RED_MANUAL",
  );
}
