import { type AdminComponents, newIdempotencyKey, request } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];

/*
 * 视图类型按后端记录类手写（PostAdminController、GrowthAccountAdminController、CampaignAdminController 的 Grw* 记录），比生成类型多了
 * 可空的精确写法；字段与 AdminComponents 生成类型一致。请求体直接用生成类型。Instant 为字符串，BigDecimal 为数字。
 */
export interface GrowthStatus {
  enabled: boolean;
  aiCreative: boolean;
  renderAvailable: boolean;
  minStockForPost: number;
  scheduleMinGapMinutes: number;
  warmupDays: number;
}

export interface Issue {
  code: string;
  variantId?: string | null;
  detail?: string | null;
  refId?: string | null;
  matched?: string | null;
  start: number;
  end: number;
  messageKey: string;
  /** 说明（按请求语言） */
  message: string;
}

export interface VariantAsset {
  assetId: string;
  previewUrl?: string | null;
  usable: boolean;
  reason?: string | null;
  reasonMessage?: string | null;
}

export interface Limits {
  maxTextLength: number;
  maxHashtags: number;
  minMedia: number;
  maxMedia: number;
  clickableLink: boolean;
  ratios: string[];
}

export interface Variant {
  variantId: string;
  platform: string;
  accountId?: string | null;
  text?: string | null;
  hashtags: string[];
  assets: VariantAsset[];
  overlayText?: string | null;
  linkUrl?: string | null;
  shortLinkId?: string | null;
  shortUrl?: string | null;
  utmContent: string;
  scheduledAt?: string | null;
  publishMode: string;
  publishStatus: string;
  taskStatus?: string | null;
  taskDueAt?: string | null;
  violations: Issue[];
  limits: Limits;
  textLength: number;
}

export interface Post {
  postId: string;
  status: string;
  source: string;
  topic: string;
  title?: string | null;
  body?: string | null;
  sellingPoints?: string[] | null;
  cta?: string | null;
  hashtags?: string[] | null;
  campaignId?: string | null;
  campaignCode?: string | null;
  trendTopicId?: string | null;
  trendEvidence?: string | null;
  productIds: string[];
  aiStatus: string;
  aiCallId?: string | null;
  reviewNote?: string | null;
  submittedBy?: string | null;
  submittedAt?: string | null;
  approvedBy?: string | null;
  approvedAt?: string | null;
  scheduledAt?: string | null;
  issues: Issue[];
  checkedAt?: string | null;
  variants: Variant[];
  version: number;
  createdBy: string;
  createdAt?: string;
  updatedAt?: string;
}

export interface PostRow {
  postId: string;
  status: string;
  source: string;
  topic: string;
  title?: string | null;
  platforms: string[];
  campaignId?: string | null;
  scheduledAt?: string | null;
  approvedBy?: string | null;
  version: number;
  createdAt?: string;
  updatedAt?: string;
}

export interface PostPage {
  items: PostRow[];
  total: number;
  page: number;
  size: number;
}

export interface CheckResult {
  passed: boolean;
  issues: Issue[];
  checkedAt?: string;
}

export interface RenderResult {
  assetId: string;
  previewUrl?: string | null;
  width: number;
  height: number;
}

export interface Account {
  accountId: string;
  platform: string;
  handle: string;
  displayName?: string | null;
  providerCode?: string | null;
  dailyCap: number;
  status: string;
  warmupUntil?: string | null;
  warmingUp: boolean;
  tokenExpiresAt?: string | null;
  version: number;
  createdAt?: string;
  updatedAt?: string;
}

export interface Campaign {
  campaignId: string;
  code: string;
  name: string;
  startAt?: string | null;
  endAt?: string | null;
  couponRuleId?: string | null;
  budget?: number | null;
  status: string;
  version: number;
  createdAt?: string;
  updatedAt?: string;
}

export type CreatePostRequest = S["GrwCreatePostRequest"];
export type EditVariantRequest = S["GrwEditVariantRequest"];
export type SaveAccountRequest = S["GrwSaveAccountRequest"];
export type SaveCampaignRequest = S["GrwSaveCampaignRequest"];

export const PLATFORMS = ["PINTEREST", "INSTAGRAM", "FACEBOOK", "TIKTOK", "X"] as const;
export const POST_STATUSES = ["DRAFT", "IN_REVIEW", "APPROVED", "SCHEDULED", "PUBLISHED", "FAILED", "ARCHIVED", "PAUSED"] as const;
export const TEMPLATES = ["main-title", "price-badge", "collage"] as const;
export const RATIOS = ["1:1", "4:5", "2:3", "9:16"] as const;

const base = "/api/admin/v1/growth";
const enc = encodeURIComponent;

export type PostQuery = { status?: string; campaignId?: string; keyword?: string; page: number; size: number };

/**
 * 社媒帖子、账号与活动（平台 SPI 计划 G2，变更 platform-spi #710–#729）：查看 growth:read；建帖与编辑 growth:edit；审核、排期 growth:review；
 * 账号 growth:account。写操作带 Idempotency-Key（后端对审核、排期、归档、账号写审计）。
 */
export const growthApi = {
  status: () => request<GrowthStatus>(`${base}/status`),
  posts: (q: PostQuery) => {
    const p = new URLSearchParams({ page: String(q.page), size: String(q.size) });
    if (q.status) p.set("status", q.status);
    if (q.campaignId) p.set("campaignId", q.campaignId);
    if (q.keyword) p.set("keyword", q.keyword);
    return request<PostPage>(`${base}/posts?${p.toString()}`);
  },
  post: (postId: string) => request<Post>(`${base}/posts/${enc(postId)}`),
  create: (body: CreatePostRequest) =>
    request<Post>(`${base}/posts`, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  editPost: (postId: string, body: { version: number; title?: string; body?: string; campaignId?: string }) =>
    request<Post>(`${base}/posts/${enc(postId)}`, { method: "PUT", body, idempotencyKey: newIdempotencyKey() }),
  editVariant: (postId: string, variantId: string, body: EditVariantRequest) =>
    request<Post>(`${base}/posts/${enc(postId)}/variants/${enc(variantId)}`, {
      method: "PUT",
      body,
      idempotencyKey: newIdempotencyKey(),
    }),
  check: (postId: string) => request<CheckResult>(`${base}/posts/${enc(postId)}/check`, { method: "POST", body: {} }),
  submit: (postId: string, version: number, scheduledAt?: string) =>
    request<Post>(`${base}/posts/${enc(postId)}/submit`, {
      method: "POST",
      body: { version, scheduledAt },
      idempotencyKey: newIdempotencyKey(),
    }),
  approve: (postId: string, version: number, note?: string) =>
    request<Post>(`${base}/posts/${enc(postId)}/approve`, {
      method: "POST",
      body: { version, note },
      idempotencyKey: newIdempotencyKey(),
    }),
  reject: (postId: string, version: number, note: string) =>
    request<Post>(`${base}/posts/${enc(postId)}/reject`, {
      method: "POST",
      body: { version, note },
      idempotencyKey: newIdempotencyKey(),
    }),
  schedule: (postId: string, version: number, scheduledAt?: string) =>
    request<Post>(`${base}/posts/${enc(postId)}/schedule`, {
      method: "POST",
      body: { version, scheduledAt },
      idempotencyKey: newIdempotencyKey(),
    }),
  archive: (postId: string, version: number) =>
    request<Post>(`${base}/posts/${enc(postId)}/archive`, {
      method: "POST",
      body: { version },
      idempotencyKey: newIdempotencyKey(),
    }),
  render: (postId: string, variantId: string, template: string, ratio: string) =>
    request<RenderResult>(`${base}/posts/${enc(postId)}/variants/${enc(variantId)}/render`, {
      method: "POST",
      body: { template, ratio },
    }),
  accounts: () => request<Account[]>(`${base}/accounts`),
  createAccount: (body: SaveAccountRequest) =>
    request<Account>(`${base}/accounts`, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  updateAccount: (accountId: string, body: SaveAccountRequest) =>
    request<Account>(`${base}/accounts/${enc(accountId)}`, { method: "PUT", body, idempotencyKey: newIdempotencyKey() }),
  campaigns: () => request<Campaign[]>(`${base}/campaigns`),
  createCampaign: (body: SaveCampaignRequest) =>
    request<Campaign>(`${base}/campaigns`, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  updateCampaign: (campaignId: string, body: SaveCampaignRequest) =>
    request<Campaign>(`${base}/campaigns/${enc(campaignId)}`, { method: "PUT", body, idempotencyKey: newIdempotencyKey() }),
};

/** 把文案按违规位置切成片段（前端高亮）：只取有位置（start ≥ 0）且不重叠的违规。 */
export function highlight(text: string, issues: Pick<Issue, "start" | "end">[]): { text: string; hit: boolean }[] {
  const spans = issues
    .filter((i) => (i.start ?? -1) >= 0 && (i.end ?? -1) > (i.start ?? -1) && (i.end ?? 0) <= text.length)
    .map((i) => [i.start as number, i.end as number] as const)
    .sort((a, b) => a[0] - b[0]);
  const out: { text: string; hit: boolean }[] = [];
  let at = 0;
  for (const [s, e] of spans) {
    if (s < at) continue;
    if (s > at) out.push({ text: text.slice(at, s), hit: false });
    out.push({ text: text.slice(s, e), hit: true });
    at = e;
  }
  if (at < text.length) out.push({ text: text.slice(at), hit: false });
  return out;
}
