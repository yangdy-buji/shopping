import { type AdminComponents, request } from "@yuanyuan/api-client";
import { base, post, put } from "./b2bApi";

type S = AdminComponents["schemas"];
export type CompanyItem = S["B2bCompanyItem"];
export type CompanyDetailData = S["B2bCompanyDetail"];
export type CompanyContact = S["B2bCompanyContact"];
export type CompanyOpportunity = S["B2bCompanyOpportunity"];
export type CompanyInquiry = S["B2bCompanyInquiry"];
export type CompanySave = S["B2bCompanySaveRequest"];

/** 字段长度上限，与后端 B2bCompanyDtos 的校验一致。 */
export const COMPANY_LIMITS = { name: 160, market: 120, website: 255, scaleNote: 300, contactName: 80, phone: 40, email: 254, reason: 255 } as const;

/** 可以采纳的差异；邮箱走更正邮箱。 */
export const ADOPTABLE = ["contactName", "phone", "company"] as const;

export interface CompanyFilter {
  keyword?: string;
  market?: string;
  openOnly: boolean;
  mine: boolean;
  page: number;
}

const flag = (v: string | null) => v === "1" || v === "true";

/** 地址栏 ↔ 筛选（与商机列表一致：刷新、返回都保持）。 */
export function companyFilterOf(p: URLSearchParams): CompanyFilter {
  const page = Number(p.get("page"));
  return {
    keyword: p.get("keyword") || undefined,
    market: p.get("market") || undefined,
    openOnly: flag(p.get("openOnly")),
    mine: flag(p.get("mine")),
    page: Number.isInteger(page) && page > 0 ? page : 1,
  };
}

function params(f: CompanyFilter, yes: string): URLSearchParams {
  const p = new URLSearchParams();
  if (f.keyword) p.set("keyword", f.keyword);
  if (f.market) p.set("market", f.market);
  if (f.openOnly) p.set("openOnly", yes);
  if (f.mine) p.set("mine", yes);
  return p;
}

export function companyUrlParams(f: CompanyFilter): URLSearchParams {
  const p = params(f, "1");
  if (f.page > 1) p.set("page", String(f.page));
  return p;
}

const contact = (id: string) => `${base}/contacts/${encodeURIComponent(id)}`;

/** 采购商接口。写接口只回号与改了的字段名，成功后重新取详情。 */
export const companyApi = {
  list: (f: CompanyFilter, size: number) => {
    const p = params(f, "true");
    p.set("page", String(f.page));
    p.set("size", String(size));
    return request<S["PageResultB2bCompanyItem"]>(`${base}/companies?${p}`);
  },
  get: (id: string) => request<CompanyDetailData>(`${base}/companies/${encodeURIComponent(id)}`),
  save: (id: string, body: CompanySave, key?: string) => put<S["B2bCompanyAck"]>(`${base}/companies/${encodeURIComponent(id)}`, body, key),
  correct: (id: string, body: S["B2bContactCorrectRequest"], key?: string) => put<S["B2bContactAck"]>(contact(id), body, key),
  correctEmail: (id: string, body: S["B2bContactEmailRequest"], key?: string) => post<S["B2bContactAck"]>(`${contact(id)}/email`, body, key),
  revertEmail: (id: string, body: S["B2bContactEmailRevertRequest"], key?: string) => post<S["B2bContactAck"]>(`${contact(id)}/email/revert`, body, key),
  adopt: (id: string, body: S["B2bContactAdoptRequest"], key?: string) => post<S["B2bContactAck"]>(`${contact(id)}/adopt-diff`, body, key),
};
