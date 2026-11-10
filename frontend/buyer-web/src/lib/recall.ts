import { newIdempotencyKey, request, type BuyerComponents } from "@yuanyuan/api-client";
import type { Translator } from "@/i18n/types";

type S = BuyerComponents["schemas"];
export type RecallNotice = S["RecallNoticeView"];
export type RecallMyLine = S["RecallMyLine"];

/** 召回公告（公开）与我的召回商品、领取补救（登录）；变更 iteration-5 #72。 */
export const recallApi = {
  list: () => request<RecallNotice[]>("/api/buyer/v1/recalls?limit=20"),
  notice: (recallNo: string) => request<RecallNotice>(`/api/buyer/v1/recalls/${encodeURIComponent(recallNo)}`),
  mine: (recallNo?: string) =>
    request<RecallMyLine[]>(`/api/buyer/v1/account/recalls${recallNo ? `?recallNo=${encodeURIComponent(recallNo)}` : ""}`),
  claim: (recallNo: string, itemId: string, choice: string) =>
    request<RecallMyLine>("/api/buyer/v1/account/recalls/claims", {
      method: "POST",
      body: { recallNo, itemId, choice },
      idempotencyKey: newIdempotencyKey(),
    }),
};

/** 补救方式的按钮文字与说明在 lib.recall.remedy.{REFUND|REPLACE|REPAIR}.{action|description}。 */

/** 我的召回行的状态说明（只看后端给的 status / claimable，不在前端另做判定）。 */
export function lineStatusText(line: RecallMyLine, t: Translator<"lib.recall">): string {
  switch (line.status) {
    case "AUTO_REFUND":
      return t("line.autoRefund");
    case "CLAIMED":
      if (line.caseNo) return t("line.repairRequested", { caseNo: line.caseNo });
      return line.aftersaleNo ? t("line.remedyRequestedNo", { aftersaleNo: line.aftersaleNo }) : t("line.remedyRequested");
    case "SKIPPED":
      return t("line.skipped");
    default:
      return line.claimable ? t("line.claimable") : "";
  }
}
