import { type AdminComponents, newIdempotencyKey, request } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type GrowthStatus = S["GrwStatusResponse"];
export type Post = S["GrwPost"];
export type PostRow = S["GrwPostRow"];
export type PostPage = S["GrwPostPage"];
export type Variant = S["GrwVariant"];
export type Issue = S["GrwIssue"];
export type VariantAsset = S["GrwAsset"];
export type CreatePostRequest = S["GrwCreatePostRequest"];
export type EditVariantRequest = S["GrwEditVariantRequest"];
export type CheckResult = S["GrwCheckResponse"];
export type RenderResult = S["GrwRenderResponse"];
export type Account = S["GrwAccount"];
export type SaveAccountRequest = S["GrwSaveAccountRequest"];
export type Campaign = S["GrwCampaign"];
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
