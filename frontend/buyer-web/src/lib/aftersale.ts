import { shrinkUpload } from "./shrink-upload";
import { request, newIdempotencyKey, type BuyerComponents } from "@yuanyuan/api-client";
import type { Translator } from "@/i18n/types";

type S = BuyerComponents["schemas"];
export type AfsEligibility = S["AfsEligibility"];
export type AfsResult = S["AfsResult"];
export type AfsDetail = S["AfsDetail"];
export type AfsPage = S["AfsPage"];
export type AfsSummary = S["AfsSummary"];
export type AfsLabel = S["AfsLabel"];
export type AfsApplyRequest = S["AfsApplyRequest"];
export type AfsNotReceivedRequest = S["AfsNotReceivedRequest"];
export type Carrier = S["Carrier"];

/** 快递公司字典取不到时的兜底（美国站原来写死的三家；变更 cn-#35 起按站点从服务端取）。 */
export const FALLBACK_CARRIERS: Carrier[] = [
  { code: "USPS", name: "USPS" },
  { code: "UPS", name: "UPS" },
  { code: "FEDEX", name: "FedEx" },
];

const BUYER = "/api/buyer/v1/aftersales";

/** 直传对象存储失败（展示文案由组件按 common.uploadFailed 取，不在 lib 写死英文）。 */
export class UploadError extends Error {
  constructor() {
    super("UPLOAD_FAILED");
  }
}

/** 售后接口（浏览器直接调用同域 /api/buyer，写操作带 Idempotency-Key）。 */
export const aftersaleApi = {
  /** 买家自寄退货可选的快递公司（按站点：美国站 USPS / UPS / FedEx 等，中国站顺丰、中通等；公开、可缓存）。 */
  carriers: () => request<Carrier[]>("/api/buyer/v1/carriers"),
  eligibility: (orderNo: string, itemId: string) =>
    request<AfsEligibility>(`${BUYER}/eligibility?orderNo=${encodeURIComponent(orderNo)}&itemId=${encodeURIComponent(itemId)}`),
  apply: (body: AfsApplyRequest) => request<AfsResult>(BUYER, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  notReceived: (body: AfsNotReceivedRequest) =>
    request<AfsResult>(`${BUYER}/not-received`, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  list: (page = 1, orderNo?: string) =>
    request<AfsPage>(`${BUYER}?page=${page}&size=20${orderNo ? `&orderNo=${encodeURIComponent(orderNo)}` : ""}`),
  detail: (no: string) => request<AfsDetail>(`${BUYER}/${encodeURIComponent(no)}`),
  cancel: (no: string) =>
    request<AfsResult>(`${BUYER}/${encodeURIComponent(no)}/cancel`, { method: "POST", body: {}, idempotencyKey: newIdempotencyKey() }),
  label: (no: string) => request<AfsLabel | null>(`${BUYER}/${encodeURIComponent(no)}/return-label`),
  submitTracking: (no: string, carrierCode: string, trackingNo: string) =>
    request<AfsResult>(`${BUYER}/${encodeURIComponent(no)}/return-shipment`, {
      method: "POST",
      body: { requestId: newIdempotencyKey(), carrierCode, trackingNo },
    }),
  escalate: (no: string, reason: string) =>
    request<{ caseNo?: string }>(`${BUYER}/${encodeURIComponent(no)}/escalate`, {
      method: "POST",
      body: { reason },
      idempotencyKey: newIdempotencyKey(),
    }),
  /** 退回发件人（地址原因）后选择：改地址免费重发（addressId 取自地址簿）或退款（变更 iteration-4 #382）。 */
  redelivery: (no: string, reship: boolean, addressId?: string) =>
    request<AfsResult>(`${BUYER}/${encodeURIComponent(no)}/redelivery`, {
      method: "POST",
      body: { reship, addressId },
      idempotencyKey: newIdempotencyKey(),
    }),
  /** 凭证上传：先签发预签名 PUT，再由浏览器直传对象存储，申请时提交 fileKey。 */
  upload: async (original: File): Promise<string> => {
    const file = await shrinkUpload(original);
    const put = await request<{ fileKey?: string; uploadUrl?: string }>(`${BUYER}/evidence-uploads`, {
      method: "POST",
      body: { contentType: file.type, contentLength: file.size },
    });
    const res = await fetch(put.uploadUrl ?? "", { method: "PUT", body: file, headers: { "Content-Type": file.type } });
    if (!res.ok) throw new UploadError();
    return put.fileKey ?? "";
  },
};

/** 售后状态、类型、退回方式、进度、时间线动作与验收结果的买家文案在 lib.aftersale.{status|type|returnMethod|progress|action|inspectResult}.{码}。 */

/** 进度时间线的步骤（买家端 #14：已批准 → 待寄回 → 运输中 → 已到仓 → 已退款）。 */
export const PROGRESS = ["approved", "shipBack", "inTransit", "received", "refunded"] as const;

/** 进度条用到的退货物流事实（后端 AfsShipment：shippedAt 首扫或自寄填单、signedAt 仓库签收，验收时补记）。 */
export type ProgressFacts = { shippedAt?: string | null; signedAt?: string | null } | null | undefined;

/** 当前所处步骤（aria-current）：按状态推进，到仓以签收时间为准。 */
export function progressIndex(status: string | undefined, ship?: ProgressFacts): number {
  switch (status) {
    case "WAIT_BUYER_RETURN":
      return 1;
    case "WAIT_SELLER_RECEIVE":
    case "REFUNDING":
      return ship?.signedAt ? 3 : 2;
    case "REFUNDED":
      return 4;
    default:
      return 0;
  }
}

/**
 * 各步骤是否已完成（变更 iteration-5 #741）：可信买家首扫即退时退款可能早于到仓，进度不再是线性的——
 * “已到仓”只看仓库签收（signedAt，验收时补记），“已退款”只看状态 REFUNDED，其余按当前步骤之前的都算完成。
 */
export function progressDone(status: string | undefined, ship?: ProgressFacts): boolean[] {
  const current = progressIndex(status, ship);
  return PROGRESS.map((p, i) => {
    if (p === "received") return !!ship?.signedAt;
    if (p === "refunded") return status === "REFUNDED";
    if (p === "inTransit") return i <= current || !!ship?.shippedAt || !!ship?.signedAt;
    return i <= current;
  });
}

/**
 * 退款预估（变更 iteration-5 #744）：取后端按件给出的预估（与提交时同一算法），前端不折算金额；
 * 补发为 0；后端未给出该件数时为空（不显示金额）。
 */
export type AfsLog = S["AfsLog"];

/**
 * 买家看到的售后历史：相邻两条动作相同、都没有正文 / 凭证 / 金额且在同一分钟内的，只显示一条（UAT 复核，变更 iteration-5 #764）。
 * 后端同一动作可能连记两条（如首扫一条带运单号、首扫即退一条带内部说明），按动作映射文案、不露内部说明后（#740）在买家侧看起来重复。
 */
export function collapseRepeats(timeline: AfsLog[] | undefined): AfsLog[] {
  const out: AfsLog[] = [];
  const minute = (at?: string) => (at ? Math.floor(new Date(at).getTime() / 60000) : NaN);
  const bare = (l: AfsLog) => !l.content && !(l.evidenceUrls ?? []).length && !l.proposedAmount;
  for (const l of timeline ?? []) {
    const prev = out[out.length - 1];
    if (prev && bare(prev) && bare(l) && prev.action === l.action && minute(prev.at) === minute(l.at)) continue;
    out.push(l);
  }
  return out;
}

export function refundEstimate(
  el: Pick<AfsEligibility, "refundByQuantity">,
  type: string,
  quantity: number,
  giftDeduction = "0.00",
): string | undefined {
  if (type === "RESHIP") return "0.00";
  const base = el.refundByQuantity?.[quantity - 1]?.amount;
  if (base === undefined) return undefined;
  // 保留赠品的扣款（cn-#64）：与后端退款同一口径，不低于 0；两位小数按分计算，避免浮点误差
  const cents = Math.max(0, toCents(base) - toCents(giftDeduction));
  return (cents / 100).toFixed(2);
}

function toCents(amount: string): number {
  return Math.round(Number(amount) * 100);
}

/**
 * 申请页的赠品处理（cn-#64，与后端 AftersaleFlow 同一规则）：本行剩余件数全部申请时才出现须处理的赠品；退货退款可选随包裹退回（缺省）或保留并扣款，
 * 其他类型与免退货不寄回，赠品一律保留、按标价从退款中扣除。
 */
export function giftHandling(type: string, method: string, choice: string | undefined): "RETURN" | "KEEP_DEDUCT" {
  if (type !== "RETURN_REFUND" || method === "RETURNLESS") return "KEEP_DEDUCT";
  return choice === "KEEP_DEDUCT" ? "KEEP_DEDUCT" : "RETURN";
}

/** 保留赠品的扣款合计（两位小数字符串）。 */
export function giftDeduction(gifts: { amount?: string; handling: string }[]): string {
  const cents = gifts.reduce((sum, g) => sum + (g.handling === "KEEP_DEDUCT" ? toCents(g.amount ?? "0") : 0), 0);
  return (cents / 100).toFixed(2);
}

/** 付款后取消：冷静期内一键取消（deadline 在未来，或后端未给截止时间），之后为申请取消。 */
export function cancelLabel(deadline: string | undefined | null, t: Translator<"lib.aftersale">, now = Date.now()): string {
  return isInstantCancel(deadline, now) ? t("cancelOrder") : t("requestCancellation");
}

/** 冷静期内（一键取消）：deadline 在未来，或后端未给截止时间。 */
export function isInstantCancel(deadline: string | undefined | null, now = Date.now()): boolean {
  return !deadline || new Date(deadline).getTime() > now;
}
