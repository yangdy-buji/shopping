import { type AdminComponents, newIdempotencyKey, request } from "@yuanyuan/api-client";
import { qs } from "../../api";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type RecallItem = S["RecallItem"];
export type RecallDetail = S["RecallDetail"];
export type RecallProgress = S["RecallProgressItem"];
export type RecallOpenRequest = S["RecallOpenRequest"];
export type RecallPage = S["PageResultRecallItem"];

const base = "/api/admin/v1/recalls";

/** 召回单（product:review；变更 iteration-5 #64–#72）。 */
export const recallApi = {
  list: (page: number, status?: string, size = 20) => request<RecallPage>(`${base}?${qs({ status, page, size })}`),
  detail: (recallNo: string) => request<RecallDetail>(`${base}/${encodeURIComponent(recallNo)}`),
  open: (body: RecallOpenRequest) =>
    request<S["RecallOpenResponse"]>(base, {
      method: "POST",
      body: { ...body, requestId: body.requestId ?? newIdempotencyKey() },
    }),
  advance: (recallNo: string) =>
    request<RecallDetail>(`${base}/${encodeURIComponent(recallNo)}/advance`, {
      method: "POST",
    }),
  close: (recallNo: string, version: number) =>
    request<RecallItem>(`${base}/${encodeURIComponent(recallNo)}/close`, {
      method: "POST",
      body: { version },
    }),
};

export const REMEDY: Record<string, string> = {
  REFUND: t("退款（免退货）"),
  REPLACE: t("换新"),
  REPAIR: t("维修"),
};
export const RECALL_STATUS: Record<string, { label: string; color: string }> = {
  OPEN: { label: t("进行中"), color: "red" },
  CLOSED: { label: t("已结束"), color: "default" },
};
export const NOTICE_STATUS: Record<string, string> = {
  PENDING: t("等待交易接收"),
  SCANNING: t("扫描已购订单"),
  NOTIFYING: t("触达中"),
  DONE: t("已完成（含补扫）"),
};

/** 逗号、空格或换行分隔的 id 列表（只收数字 id，非法片段由 invalidIds 报出，表单据此阻止提交）。 */
export function splitIds(text?: string): string[] {
  return tokens(text).filter((s) => /^\d+$/.test(s));
}

/** 不是数字 id 的片段（如把 0 打成字母 O）：召回不能撤销，有任何非法片段都不提交。 */
export function invalidIds(text?: string): string[] {
  return tokens(text).filter((s) => !/^\d+$/.test(s));
}

function tokens(text?: string): string[] {
  return (text ?? "")
    .split(/[\s,，]+/)
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
}
