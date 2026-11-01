import { request, type AdminComponents } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type StaffSession = S["StaffSession"];
export type LoginResponse = S["LoginResponse"];
export type AccountItem = S["AccountItem"];
export type RoleItem = S["RoleItem"];
export type AuditItem = S["AuditItem"];
export type PermissionDefinition = S["Definition"];
export type CreatedAccount = S["CreatedAccountResponse"];
export type ListingIssue = S["Issue"];
export type ListingSubmission = S["SubmissionItem"];
export type ListingSubmissionDetail = S["SubmissionDetailView"];
export type ListingValidation = S["ValidationView"];
export type ApiKeyItem = S["ApiKeyItem"];
export type CreatedApiKey = S["CreatedKeyResponse"];

export interface SubmissionFilter {
  submissionNo?: string;
  externalRef?: string;
  status?: string;
  clientType?: string;
}

function query(params: Record<string, string | number | undefined>) {
  const q = new URLSearchParams();
  Object.entries(params).forEach(([k, v]) => {
    if (v !== undefined && v !== "") q.set(k, String(v));
  });
  return q.toString();
}

/** 管理后台接口（同域 /api/admin，员工会话 Cookie + XSRF）。 */
export const adminApi = {
  session: () => request<StaffSession>("/api/admin/v1/session"),
  login: (email: string, password: string, totp?: string) =>
    request<LoginResponse>("/api/admin/v1/auth/login", { method: "POST", body: { email, password, totp } }),
  enroll: (enrollToken: string, totp: string) =>
    request<LoginResponse>("/api/admin/v1/auth/mfa/enroll", { method: "POST", body: { enrollToken, totp } }),
  logout: () => request<void>("/api/admin/v1/auth/logout", { method: "POST" }),
  changePassword: (currentPassword: string, newPassword: string) =>
    request<void>("/api/admin/v1/auth/password", { method: "POST", body: { currentPassword, newPassword } }),
  accounts: (page: number, size: number) => request<S["PageResultAccountItem"]>(`/api/admin/v1/system/accounts?page=${page}&size=${size}`),
  createAccount: (loginEmail: string, name: string, roleIds: string[]) =>
    request<CreatedAccount>("/api/admin/v1/system/accounts", { method: "POST", body: { loginEmail, name, roleIds } }),
  assignRoles: (accountId: string, roleIds: string[]) =>
    request<void>(`/api/admin/v1/system/accounts/${accountId}/roles`, { method: "PUT", body: { roleIds } }),
  disable: (accountId: string) => request<void>(`/api/admin/v1/system/accounts/${accountId}/disable`, { method: "POST" }),
  enable: (accountId: string) => request<void>(`/api/admin/v1/system/accounts/${accountId}/enable`, { method: "POST" }),
  reset: (accountId: string) =>
    request<CreatedAccount>(`/api/admin/v1/system/accounts/${accountId}/reset`, { method: "POST" }),
  roles: () => request<RoleItem[]>("/api/admin/v1/system/roles"),
  createRole: (name: string, permissions: string[]) => request<RoleItem>("/api/admin/v1/system/roles", { method: "POST", body: { name, permissions } }),
  updateRole: (roleId: string, name: string, permissions: string[]) =>
    request<void>(`/api/admin/v1/system/roles/${roleId}`, { method: "PUT", body: { name, permissions } }),
  permissions: () => request<PermissionDefinition[]>("/api/admin/v1/system/permissions"),
  auditLogs: (page: number, size: number, action?: string) =>
    request<S["PageResultAuditItem"]>(`/api/admin/v1/system/audit-logs?page=${page}&size=${size}${action ? `&action=${encodeURIComponent(action)}` : ""}`),

  // 发品提交记录（listing:submission）；驳回与通过需 product:review
  listingSubmissions: (page: number, size: number, f: SubmissionFilter = {}) =>
    request<S["PageResultSubmissionItem"]>(`/api/admin/v1/listing/submissions?${query({ page, size, ...f })}`),
  listingSubmission: (no: string) => request<ListingSubmissionDetail>(`/api/admin/v1/listing/submissions/${encodeURIComponent(no)}`),
  rejectListing: (no: string, issues: ListingIssue[]) =>
    request<ListingSubmission>(`/api/admin/v1/listing/submissions/${encodeURIComponent(no)}/reject`, { method: "POST", body: { issues } }),
  approveListing: (no: string) =>
    request<ListingSubmission>(`/api/admin/v1/listing/submissions/${encodeURIComponent(no)}/approve`, { method: "POST" }),
  /** 与开放接口同一校验器（dryRun）；商品表单生成 Listing Markdown 后调用。 */
  validateListing: (markdown: string) => request<ListingValidation>("/api/admin/v1/listing/validate", { method: "POST", body: { markdown } }),

  // 发品协议 API Key（open:manage）
  apiKeys: () => request<ApiKeyItem[]>("/api/admin/v1/system/open-api-keys"),
  createApiKey: (name: string, scopes: string[], expiresAt?: string) =>
    request<CreatedApiKey>("/api/admin/v1/system/open-api-keys", { method: "POST", body: { name, scopes, expiresAt } }),
  revokeApiKey: (keyId: string) => request<void>(`/api/admin/v1/system/open-api-keys/${keyId}/revoke`, { method: "POST" }),
  rotateApiKey: (keyId: string, overlapHours: number) =>
    request<CreatedApiKey>(`/api/admin/v1/system/open-api-keys/${keyId}/rotate`, { method: "POST", body: { overlapHours } }),
};
