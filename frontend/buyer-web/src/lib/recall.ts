import { newIdempotencyKey, request, type BuyerComponents } from "@yuanyuan/api-client";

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

/** 补救方式：按钮文字与说明（英文，买家可见）。 */
export const REMEDY_COPY: Record<string, { action: string; description: string }> = {
  REFUND: {
    action: "Get a refund",
    description: "We'll refund what you paid for this item. You don't need to send it back.",
  },
  REPLACE: {
    action: "Request a replacement",
    description: "We'll send you a replacement at no cost. You don't need to send the recalled item back.",
  },
  REPAIR: {
    action: "Request a free repair",
    description: "Our support team will contact you to arrange a free repair kit or repair service.",
  },
};

/** 我的召回行的状态说明（只看后端给的 status / claimable，不在前端另做判定）。 */
export function lineStatusText(line: RecallMyLine): string {
  switch (line.status) {
    case "AUTO_REFUND":
      return "This item hadn't shipped yet. We canceled it and are refunding you automatically.";
    case "CLAIMED":
      if (line.caseNo) return `Repair requested. Support request ${line.caseNo} has been opened.`;
      return line.aftersaleNo ? `Remedy requested (request ${line.aftersaleNo}).` : "Remedy requested.";
    case "SKIPPED":
      return "This item was already refunded or is part of another request.";
    default:
      return line.claimable ? "You can request your remedy now." : "";
  }
}
