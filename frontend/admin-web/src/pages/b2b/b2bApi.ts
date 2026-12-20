import { type AdminComponents, ApiError, newIdempotencyKey, request } from "@yuanyuan/api-client";
import { useCallback, useRef } from "react";
import { label } from "../../dict";
import { t } from "../../i18n";
import { hasPermission } from "../../menu";
import { useStaffSession } from "../../session";
import { formatSiteTime } from "../../siteTime";

type S = AdminComponents["schemas"];
export type B2bBilingual = { en?: string; zh?: string };
export type B2bBilingualList = { en?: string[]; zh?: string[] };
export type B2bCategory = S["B2bCategory"];
export type B2bCategorySave = S["B2bCategorySaveRequest"];
export type B2bListing = S["B2bListing"];
export type B2bListingContent = S["B2bListingContent"];
export type B2bListingSave = S["B2bListingSaveRequest"];
export type B2bMedia = S["B2bMedia"];
export type B2bSpecRow = S["B2bSpecRow"];
export type B2bListingTranslation = S["B2bListingTranslation"];
export type B2bListingCheck = S["B2bListingCheck"];
export type B2bKbArticle = S["B2bKbArticle"];
export type B2bKbSave = S["B2bKbSaveRequest"];
export type B2bPublishStatus = S["B2bPublishStatus"];
export type B2bPublishRun = S["B2bPublishRun"];
export type B2bReport = S["B2bReport"];
export type B2bRedirect = S["B2bRedirect"];
export type UploadTicket = S["UploadTicket"];
export type ProductItem = S["ProductItem"];
export type B2bProductTrade = S["B2bProductTrade"];
export type B2bProductTradeSave = S["B2bProductTradeSaveRequest"];
export type KbCategory = NonNullable<B2bKbArticle["category"]>;

/** 字段长度上限，与后端 B2bDtos 的校验一致（展示判定与服务端同一套数字）。 */
export const LIMITS = {
  slug: 80,
  categorySlug: 64,
  refNo: 32,
  productTitle: 255,
  title: 120,
  shortText: 240,
  description: 4000,
  badge: 60,
  useCases: 1000,
  customization: 1000,
  line: 160,
  lineItems: 12,
  specs: 30,
  specText: 160,
  documents: 500,
  alt: 255,
  media: 8,
  categoryName: 80,
  categoryIntro: 300,
  kbCode: 64,
  kbTitle: 200,
  kbBody: 8000,
  unpublishReason: 64,
  ingredients: 4000,
  detailImages: 20,
} as const;

export const base = "/api/admin/v1/b2b";
const qs = (p: Record<string, string | number | undefined>) =>
  new URLSearchParams(Object.entries(p).filter(([, v]) => v !== undefined && v !== "").map(([k, v]) => [k, String(v)])).toString();
export const post = <T>(path: string, body?: unknown, key?: string) => request<T>(path, { method: "POST", body, idempotencyKey: key ?? newIdempotencyKey() });
export const put = <T>(path: string, body?: unknown, key?: string) => request<T>(path, { method: "PUT", body, idempotencyKey: key ?? newIdempotencyKey() });

/** 内容指纹（cyrb53 + 长度）：只用来判断“内容变没变”，内存里不留提交内容原文（可能有客户联系方式）。 */
export function fingerprint(s: string): string {
  let h1 = 0xdeadbeef;
  let h2 = 0x41c6ce57;
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i);
    h1 = Math.imul(h1 ^ c, 2654435761);
    h2 = Math.imul(h2 ^ c, 1597334677);
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909);
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909);
  return `${s.length}-${(h2 >>> 0).toString(16)}${(h1 >>> 0).toString(16).padStart(8, "0")}`;
}

/**
 * 幂等键按“提交尝试”管理：同一操作（scope）同一内容重试时沿用同一个键（超时、5xx、断网后用户再点一次，不会重复生效）；
 * 成功或确定的 4xx 之后下一次提交换新键；内容变了也换新键。
 */
export function useAttempt() {
  const ref = useRef(new Map<string, { sig: string; key: string }>());
  return useCallback(async <T>(scope: string, payload: unknown, fn: (key: string) => Promise<T>): Promise<T> => {
    const sig = fingerprint(JSON.stringify(payload ?? null));
    let cur = ref.current.get(scope);
    if (!cur || cur.sig !== sig) {
      cur = { sig, key: newIdempotencyKey() };
      ref.current.set(scope, cur);
    }
    try {
      const r = await fn(cur.key);
      ref.current.delete(scope);
      return r;
    } catch (e) {
      if (e instanceof ApiError && e.status >= 400 && e.status < 500 && e.status !== 408 && e.status !== 429) ref.current.delete(scope);
      throw e;
    }
  }, []);
}

export interface ListingPage {
  items?: B2bListing[];
  total?: number;
}

/** 站点商品页固定取用的四篇文章（站点仓库 ProductView.astro）：编码 → 页面上的区块名。FAQ 分类整组显示，其余分类只供聊天与询盘。 */
export const SITE_KB_BLOCKS: Record<string, string> = {
  "site-note": t("商品页说明"),
  "site-packaging": t("包装与运输"),
  "site-terms": t("交易条款"),
  "site-flow": t("下单流程"),
};
/** 这篇文章在站点上的区块名；不显示在站点返回 undefined。 */
export const siteBlock = (a?: { code?: string; category?: string }) =>
  (a?.code ? SITE_KB_BLOCKS[a.code] : undefined) ?? (a?.category === "FAQ" ? t("常见问题") : undefined);

/** B2B 后台接口（权限：展示内容与类目 b2b:listing，知识库 b2b:kb，站点发布 b2b:publish）。 */
export const b2bApi = {
  categories: () => request<B2bCategory[]>(`${base}/categories`),
  createCategory: (body: B2bCategorySave, key?: string) => post<B2bCategory>(`${base}/categories`, body, key),
  updateCategory: (id: string, body: B2bCategorySave, key?: string) => put<B2bCategory>(`${base}/categories/${id}`, body, key),
  setCategoryEnabled: (id: string, enabled: boolean, version: number, key?: string) => post<B2bCategory>(`${base}/categories/${id}/enabled`, { enabled, version }, key),

  listings: (p: { categoryId?: string; status?: string; keyword?: string; page: number; size: number }) => request<ListingPage>(`${base}/listings?${qs(p)}`),
  listing: (id: string) => request<B2bListing>(`${base}/listings/${id}`),
  check: (id: string) => request<B2bListingCheck>(`${base}/listings/${id}/check`),
  createListing: (body: B2bListingSave, key?: string) => post<B2bListing>(`${base}/listings`, body, key),
  createWithProduct: (body: { requestId: string; backendCategoryId: string; productTitleEn: string; listing: B2bListingSave }, key?: string) =>
    post<B2bListing>(`${base}/listings/with-product`, body, key),
  updateListing: (id: string, body: B2bListingSave, key?: string) => put<B2bListing>(`${base}/listings/${id}`, body, key),
  /** AI 翻译草稿：只回草稿、不写库；失败（AI 关闭、超预算、输出不合规）503 B2B_AI_UNAVAILABLE。 */
  translate: (body: { content: NonNullable<B2bListingSave["content"]>; from: "en" | "zh"; to: "en" | "zh" }, key?: string) =>
    post<B2bListingTranslation>(`${base}/listings/translate`, body, key),
  publishListing: (id: string, version: number, key?: string) => post<B2bListing>(`${base}/listings/${id}/publish`, { version }, key),
  unpublishListing: (id: string, version: number, reason: string, key?: string) => post<B2bListing>(`${base}/listings/${id}/unpublish`, { version, reason }, key),
  /** 内部贸易信息（b2b:cost，b2b-#44）：底价只在后台显示，不进站点。 */
  listingTrade: (id: string) => request<B2bProductTrade[]>(`${base}/listings/${id}/trade`),
  saveProductTrade: (id: string, productId: string, body: B2bProductTradeSave, key?: string) =>
    put<B2bProductTrade[]>(`${base}/listings/${id}/trade/${productId}`, body, key),
  upload: (file: { name: string; type: string; size: number }) =>
    request<UploadTicket>(`${base}/media/uploads`, { method: "POST", body: { fileName: file.name, contentType: file.type, sizeBytes: file.size } }),

  kbList: (category?: string) => request<B2bKbArticle[]>(`${base}/kb?${qs({ category })}`),
  kbPromptSize: () => request<S["B2bPromptSize"]>(`${base}/kb/prompt-size`),
  kbGet: (id: string) => request<B2bKbArticle>(`${base}/kb/${id}`),
  kbCreate: (body: B2bKbSave, key?: string) => post<B2bKbArticle>(`${base}/kb`, body, key),
  kbSave: (id: string, body: B2bKbSave, key?: string) => put<B2bKbArticle>(`${base}/kb/${id}`, body, key),
  kbPublish: (id: string, key?: string) => post<B2bKbArticle>(`${base}/kb/${id}/publish`, undefined, key),
  kbEnabled: (id: string, enabled: boolean, key?: string) => post<B2bKbArticle>(`${base}/kb/${id}/enabled`, { enabled }, key),

  reports: (from: string, to: string) => request<B2bReport>(`${base}/reports?${qs({ from, to })}`),

  publishStatus: () => request<B2bPublishStatus>(`${base}/publish/status`),
  publishRuns: (page = 1, size = 20) => request<{ items?: B2bPublishRun[]; total?: number }>(`${base}/publish/runs?${qs({ page, size })}`),
  publishSite: (key?: string) => post<{ runId?: string }>(`${base}/publish`, undefined, key),
  rollback: (catalogVersion: string, key?: string) => post<{ runId?: string }>(`${base}/publish/rollback`, { catalogVersion }, key),
  /** 站点跳转（b2b:publish，b2b-#42）：含商品下架时自动写的。 */
  redirects: () => request<B2bRedirect[]>(`${base}/redirects`),
  createRedirect: (body: { fromPath: string; toPath: string }, key?: string) => post<B2bRedirect>(`${base}/redirects`, body, key),
  deleteRedirect: (id: string) => request<void>(`${base}/redirects/${id}`, { method: "DELETE" }),
};

/** 产品库（选款）：只有 product:offer / product:review 能搜；没有时前端不显示选款，只能同一表单新建。 */
export const productSearch = (keyword: string) =>
  request<{ items?: ProductItem[] }>(`/api/admin/v1/product-library/products?${qs({ keyword, page: 1, size: 20 })}`);

/** 当前员工的 B2B 权限（按钮显隐；接口仍由后端鉴权）。 */
export function useB2bPerms() {
  const { data } = useStaffSession();
  const perms = new Set(data?.permissions ?? []);
  return {
    loaded: !!data,
    canListing: hasPermission("b2b:listing", perms),
    canKb: hasPermission("b2b:kb", perms),
    canPublish: hasPermission("b2b:publish", perms),
    canPickProduct: hasPermission("product:offer|product:review", perms),
    /** 底价与内部贸易信息（b2b-#44）。 */
    canCost: hasPermission("b2b:cost", perms),
    /** 商机主管：看全部、合并、重开、分派规则、匿名化（后者还须 canContact）。 */
    isLead: hasPermission("b2b:opportunity-lead", perms),
    /** 联系方式明文。 */
    canContact: hasPermission("b2b:contact", perms),
    staffId: data?.staffId,
  };
}

// ---------------------------------------------------------------- 字典（dict.ts 的约定）

export const LISTING_STATUS: Record<string, string> = { DRAFT: t("草稿"), PUBLISHED: t("已发布"), UNPUBLISHED: t("已下架") };
export const LISTING_STATUS_COLOR: Record<string, string> = { DRAFT: "default", PUBLISHED: "green", UNPUBLISHED: "orange" };
export const KB_CATEGORY: Record<string, string> = {
  COMPANY: t("公司介绍"),
  PROCESS: t("合作流程"),
  SAMPLE: t("样品"),
  PACKAGING: t("包装"),
  TERMS: t("贸易条款"),
  AFTERSALE: t("售后"),
  FAQ: t("常见问题"),
};
export const RUN_STATUS: Record<string, string> = {
  BUILDING: t("等待构建"),
  WAITING_LIVE: t("等待上线"),
  LIVE: t("已上线"),
  FAILED: t("失败可重试"),
  SKIPPED: t("无改动"),
};
/** 与后端 PublishFailCode.retryable() 一致：这些原因过一会儿自动再试可能成功；其余等下一次修改或人工处理。 */
const RETRYABLE = new Set(["MEDIA_UNAVAILABLE", "STORAGE_FAILED", "HOOK_FAILED", "BUILD_TIMEOUT", "INTERRUPTED", "INTERNAL_ERROR"]);
export const retryable = (r: { failCode?: string | null }) => !r.failCode || RETRYABLE.has(r.failCode);

/** 记录状态文案：失败按能否自动重试区分（“失败可重试”只给可重试的原因）。 */
export const runStatusText = (r: { status?: string; failCode?: string | null }) =>
  r.status === "FAILED" && !retryable(r) ? t("失败") : label(RUN_STATUS, r.status);

export const RUN_TRIGGER: Record<string, string> = { MANUAL: t("手动发布"), AUTO: t("自动发布"), ROLLBACK: t("回滚") };
export const FAIL_CODE: Record<string, string> = {
  EMPTY_CATEGORIES: t("没有启用且完整的类目"),
  EMPTY_LISTINGS: t("没有可上站的商品"),
  MEDIA_UNAVAILABLE: t("图片读不到或超过大小"),
  MEDIA_INVALID: t("图片真实类型不是 webp、jpg 或 png"),
  INVALID_SNAPSHOT: t("快照不符合站点契约"),
  STORAGE_FAILED: t("站点存储读写失败"),
  HOOK_FAILED: t("触发站点构建失败"),
  BUILD_TIMEOUT: t("构建超时"),
  INTERRUPTED: t("进程中断留下的未完成发布"),
  NOT_LIVE: t("站点一直没有更新到这个版本"),
  SNAPSHOT_MISSING: t("回滚目标的快照不存在，不能回滚"),
  ROLLBACK_BLOCKED_PRODUCT: t("回滚目标里有已封禁的产品，不能回滚"),
  ROLLBACK_PRODUCTS_UNKNOWN: t("回滚目标涉及哪些产品不清楚或产品已查不到，不能回滚"),
  ROLLED_BACK_HASH_UNKNOWN: t("站点停在回滚版本，分不清待发布的修改是不是回滚之后的，没有自动发布"),
  SUPERSEDED: t("等待上线期间已有更新的发布"),
  DISABLED: t("排队期间站点发布被关闭或配置被撤"),
  INTERNAL_ERROR: t("内部错误"),
};

export const time = (v?: string | null) => (v ? formatSiteTime(v) : "—");

export const CONFLICT_TEXT = () => t("内容已被他人修改，刷新后重试");

/** 乐观锁冲突（别人先改了）。 */
export const isConflict = (e: unknown) => e instanceof ApiError && e.code === "B2B_CONFLICT";

/** 发布被拒时错误里的原因 [{key, text}]（后端已按语言本地化，直接展示 text）。 */
export function reasonsOf(e: unknown): { key: string; text: string }[] {
  if (!(e instanceof ApiError) || !Array.isArray(e.details?.reasons)) return [];
  return (e.details.reasons as { key?: string; text?: string }[]).map((r) => ({ key: r.key ?? "", text: r.text || r.key || "" }));
}

export const bi = (v?: B2bBilingual | null): { en: string; zh: string } => ({ en: v?.en ?? "", zh: v?.zh ?? "" });
export const biList = (v?: B2bBilingualList | null): { en: string[]; zh: string[] } => ({ en: v?.en ?? [], zh: v?.zh ?? [] });
