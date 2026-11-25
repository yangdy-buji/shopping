import { type AdminComponents, ApiError, request } from "@yuanyuan/api-client";
import { t } from "../../i18n";
import { base, post, put } from "./b2bApi";

type S = AdminComponents["schemas"];
export type OpportunityItem = S["B2bOpportunityItem"];
export type OpportunityDetailData = S["B2bOpportunityDetail"];
export type OpportunityAction = NonNullable<OpportunityDetailData["actions"]>[number];
export type OpportunityStatus = NonNullable<OpportunityDetailData["status"]>;
export type ContactCardData = S["B2bContactCard"];
export type ContactReveal = S["B2bContactReveal"];
export type InquiryCardData = S["B2bInquiryCard"];
export type InquiryFile = S["B2bInquiryFile"];
export type TimelineItem = S["B2bTimelineItem"];
export type Duplicate = S["B2bDuplicate"];
export type Quote = S["B2bQuote"];
export type QuoteSave = S["B2bQuoteSaveRequest"];
export type OpportunityCreate = S["B2bOpportunityCreateRequest"];
export type AssignRule = S["B2bAssignRule"];
export type AssignableStaff = S["B2bAssignableStaff"];
export type Anonymized = S["B2bAnonymized"];

/** 字段长度上限，与后端 B2bOpportunityDtos 的校验一致。 */
export const OPP_LIMITS = {
  reason: 500,
  revealReason: 255,
  note: 4000,
  transferNote: 1000,
  company: 160,
  contactName: 80,
  email: 254,
  phone: 40,
  market: 120,
  quantityNote: 200,
  message: 4000,
  productNote: 300,
  listings: 30,
  keyword: 160,
  quoteLines: 100,
  lineTitle: 300,
  refNo: 32,
  unit: 20,
  tradeTerms: 80,
  leadTime: 200,
  paymentTerms: 300,
  remark: 1000,
} as const;

// ---------------------------------------------------------------- 字典

export const OPP_STATUS: Record<string, string> = {
  NEW: t("新商机"),
  FOLLOWING: t("跟进中"),
  QUOTED: t("已报价"),
  SAMPLING: t("打样中"),
  NEGOTIATING: t("谈判中"),
  WON: t("已成交"),
  LOST: t("已丢单"),
  INVALID: t("无效"),
};
export const OPP_STATUS_COLOR: Record<string, string> = {
  NEW: "blue",
  FOLLOWING: "processing",
  QUOTED: "cyan",
  SAMPLING: "purple",
  NEGOTIATING: "gold",
  WON: "green",
  LOST: "default",
  INVALID: "default",
};
export const OPP_QUEUE: Record<string, string> = { SALES: t("销售"), OTHER: t("供应商与其他") };
export const OPP_SOURCE: Record<string, string> = { FORM: t("询盘表单"), CHAT: t("在线聊天"), MANUAL: t("手工录入") };
export const OPP_TYPE: Record<string, string> = {
  WHOLESALE: t("批发采购"),
  CUSTOM_OEM: t("定制 / OEM"),
  RETAIL_CHANNEL: t("零售渠道"),
  DISTRIBUTION: t("分销代理"),
  SUPPLIER_BRAND: t("供应商 / 品牌合作"),
  OTHER: t("其他"),
};
export const LANGUAGE: Record<string, string> = { en: t("英文"), zh: t("中文") };
/** 询盘里与联系人资料不一致的字段。 */
export const DIFF_FIELD: Record<string, string> = { contactName: t("联系人"), email: t("邮箱"), phone: t("电话"), company: t("公司") };
/** 发送报价前缺的内容（B2B_QUOTE_INCOMPLETE details.fields）。 */
export const QUOTE_FIELD: Record<string, string> = { lines: t("报价明细"), tradeTerms: t("贸易术语"), validUntil: t("有效期（不能早于今天，美西时间）") };

export const isClosed = (s?: string) => s === "WON" || s === "LOST" || s === "INVALID";

// ---------------------------------------------------------------- 列表筛选（地址栏为唯一来源）

export interface OpportunityFilter {
  statuses: string[];
  queue?: string;
  /** mine | unassigned | 员工 id */
  owner?: string;
  categoryId?: string;
  market?: string;
  source?: string;
  type?: string;
  followDue: boolean;
  keyword?: string;
  includeMerged: boolean;
  page: number;
}

const known = (dict: Record<string, string>, v: string | null) => (v && v in dict ? v : undefined);
const numeric = (v: string | null) => (v && /^\d{1,19}$/.test(v) ? v : undefined);
const flag = (v: string | null) => v === "1" || v === "true";

/** 地址栏 → 筛选。待办卡片的链接：?statuses=NEW&queue=SALES、?followDue=1、?statuses=NEW&queue=OTHER。不认识的值忽略。 */
export function filterOf(p: URLSearchParams): OpportunityFilter {
  const page = Number(p.get("page"));
  return {
    statuses: [...new Set(p.getAll("statuses").flatMap((s) => s.split(",")))].filter((s) => s in OPP_STATUS),
    queue: known(OPP_QUEUE, p.get("queue")),
    owner: flag(p.get("mine")) ? "mine" : flag(p.get("unassigned")) ? "unassigned" : numeric(p.get("ownerId")),
    categoryId: numeric(p.get("categoryId")),
    market: p.get("market") || undefined,
    source: known(OPP_SOURCE, p.get("source")),
    type: known(OPP_TYPE, p.get("type")),
    followDue: flag(p.get("followDue")),
    keyword: p.get("keyword") || undefined,
    includeMerged: flag(p.get("includeMerged")),
    page: Number.isInteger(page) && page > 0 ? page : 1,
  };
}

/** 明文导出（POST /opportunities/export）的请求体：筛选条件 + 理由。理由与筛选都不进地址。 */
export interface ContactExportRequest {
  statuses: string[];
  queue?: string;
  ownerId?: string;
  mine: boolean;
  unassigned: boolean;
  categoryId?: string;
  market?: string;
  source?: string;
  type?: string;
  followDue: boolean;
  keyword?: string;
  includeMerged: boolean;
  reason: string;
}

/** 筛选 → 参数。地址栏里布尔用 1，接口用 true。 */
function params(f: OpportunityFilter, yes: string): URLSearchParams {
  const p = new URLSearchParams();
  for (const s of f.statuses) p.append("statuses", s);
  const set = (k: string, v?: string) => v && p.set(k, v);
  set("queue", f.queue);
  if (f.owner === "mine" || f.owner === "unassigned") p.set(f.owner, yes);
  else set("ownerId", f.owner);
  set("categoryId", f.categoryId);
  set("market", f.market);
  set("source", f.source);
  set("type", f.type);
  if (f.followDue) p.set("followDue", yes);
  set("keyword", f.keyword);
  if (f.includeMerged) p.set("includeMerged", yes);
  return p;
}

export function urlParams(f: OpportunityFilter): URLSearchParams {
  const p = params(f, "1");
  if (f.page > 1) p.set("page", String(f.page));
  return p;
}

// ---------------------------------------------------------------- 接口

const one = (no: string) => `${base}/opportunities/${encodeURIComponent(no)}`;
const quote = (no: string, quoteNo: string) => `${one(no)}/quotes/${encodeURIComponent(quoteNo)}`;

/** 商机、报价、分派规则接口。写接口只回号，成功后重新取详情。 */
export const oppApi = {
  list: (f: OpportunityFilter, size: number) => {
    const p = params(f, "true");
    p.set("page", String(f.page));
    p.set("size", String(size));
    return request<S["PageResultB2bOpportunityItem"]>(`${base}/opportunities?${p}`);
  },
  /** 掩码导出（GET）；明文走 exportUrl（POST）。 */
  csvUrl: (f: OpportunityFilter) => `${base}/opportunities.csv?${params(f, "true")}`,
  exportUrl: `${base}/opportunities/export`,
  exportBody: (f: OpportunityFilter, reason: string): ContactExportRequest => {
    const special = f.owner === "mine" || f.owner === "unassigned";
    return {
      statuses: f.statuses,
      queue: f.queue,
      ownerId: special ? undefined : f.owner,
      mine: f.owner === "mine",
      unassigned: f.owner === "unassigned",
      categoryId: f.categoryId,
      market: f.market,
      source: f.source,
      type: f.type,
      followDue: f.followDue,
      keyword: f.keyword,
      includeMerged: f.includeMerged,
      reason,
    };
  },
  get: (no: string) => request<OpportunityDetailData>(one(no)),
  create: (body: OpportunityCreate, key?: string) => post<S["B2bOpportunityCreated"]>(`${base}/opportunities`, body, key),
  status: (no: string, body: S["B2bStatusRequest"], key?: string) => post<unknown>(`${one(no)}/status`, body, key),
  reopen: (no: string, body: S["B2bReopenRequest"], key?: string) => post<unknown>(`${one(no)}/reopen`, body, key),
  claim: (no: string, version: number, key?: string) => post<unknown>(`${one(no)}/claim`, { version }, key),
  transfer: (no: string, body: S["B2bTransferRequest"], key?: string) => post<unknown>(`${one(no)}/transfer`, body, key),
  note: (no: string, text: string, key?: string) => post<unknown>(`${one(no)}/notes`, { text }, key),
  followUp: (no: string, body: { version: number; nextFollowAt: string | null }, key?: string) => post<unknown>(`${one(no)}/follow-up`, body, key),
  merge: (no: string, body: S["B2bMergeRequest"], key?: string) => post<unknown>(`${one(no)}/merge`, body, key),
  /** 看明文：每次写审计，不带幂等键；结果只放组件状态，不进查询缓存。 */
  reveal: (no: string, contactId: string, reason: string) =>
    request<ContactReveal>(`${one(no)}/contact/reveal`, { method: "POST", body: { contactId, reason } }),
  attachmentUrl: (no: string, attachmentId: string) => `${one(no)}/attachments/${encodeURIComponent(attachmentId)}`,
  anonymize: (contactId: string, reason: string) =>
    request<Anonymized>(`${base}/contacts/${encodeURIComponent(contactId)}/anonymize`, { method: "POST", body: { reason } }),

  quotes: (no: string) => request<Quote[]>(`${one(no)}/quotes`),
  createQuote: (no: string, body: QuoteSave, key?: string) => post<Quote>(`${one(no)}/quotes`, body, key),
  updateQuote: (no: string, quoteNo: string, body: QuoteSave, key?: string) => put<Quote>(quote(no, quoteNo), body, key),
  sendQuote: (no: string, quoteNo: string, version: number, key?: string) => post<Quote>(`${quote(no, quoteNo)}/send`, { version }, key),
  /** 只删草稿；version 为报价的版本号。 */
  deleteQuote: (no: string, quoteNo: string, version: number) => request<void>(`${quote(no, quoteNo)}?version=${version}`, { method: "DELETE" }),
  quotePdfUrl: (no: string, quoteNo: string) => `${quote(no, quoteNo)}/pdf`,

  assignableStaff: () => request<AssignableStaff[]>(`${base}/assignable-staff`),
  assignRules: () => request<AssignRule[]>(`${base}/assign-rules`),
  saveAssignRule: (categoryId: string, staffId: string, key?: string) => put<AssignRule>(`${base}/assign-rules/${categoryId}`, { staffId }, key),
  removeAssignRule: (categoryId: string) => request<void>(`${base}/assign-rules/${categoryId}`, { method: "DELETE" }),
};

// ---------------------------------------------------------------- 错误分流（按 code）

/** 看不到了：不存在、被领走或转走（越权一律 404）。 */
export const isGone = (e: unknown) => e instanceof ApiError && e.status === 404;
export const hasCode = (e: unknown, code: string) => e instanceof ApiError && e.code === code;
/** 字段错误里的字段名（COMMON_INVALID_ARGUMENT details.field）。 */
export const errorField = (e: unknown) => (e instanceof ApiError && typeof e.details?.field === "string" ? e.details.field : undefined);
/** details.fields 为字段名数组（B2B_QUOTE_INCOMPLETE）。 */
export function missingFields(e: unknown): string[] {
  const f = e instanceof ApiError ? e.details?.fields : undefined;
  return Array.isArray(f) ? f.filter((x): x is string => typeof x === "string") : [];
}

// ---------------------------------------------------------------- 时间与大小

/** datetime-local 输入（员工本机时区）↔ ISO。 */
export const toIso = (local: string) => new Date(local).toISOString();
export function toLocal(iso?: string | null): string {
  if (!iso) return "";
  const d = new Date(iso);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/** 业务日（美西）的今天，YYYY-MM-DD。 */
export const businessToday = () => new Intl.DateTimeFormat("en-CA", { timeZone: "America/Los_Angeles" }).format(new Date());

export const fileSize = (bytes?: number) =>
  bytes === undefined ? "" : bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`;
