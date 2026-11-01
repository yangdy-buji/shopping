import { request, type AdminComponents } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type StaffSession = S["StaffSession"];
export type LoginResponse = S["LoginResponse"];
export type AccountItem = S["AccountItem"];
export type RoleItem = S["RoleItem"];
export type AuditItem = S["AuditItem"];
export type PermissionDefinition = S["Definition"];
export type CreatedAccount = S["CreatedAccountResponse"];
export type StockItem = S["StockItem"];
export type WarehouseItem = S["WarehouseItem"];
export type AdjustmentRecord = S["AdjustmentRecord"];
export type StockLogItem = S["StockLogItem"];
export type SubmitAdjustmentRequest = S["SubmitAdjustmentRequest"];

function qs(params: Record<string, string | number | boolean | undefined>): string {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== "") q.set(k, String(v));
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
  warehouses: () => request<WarehouseItem[]>("/api/admin/v1/inventory/warehouses"),
  stocks: (p: { page: number; size: number; warehouseId?: string; keyword?: string; lowStockOnly?: boolean }) =>
    request<S["PageResultStockItem"]>(`/api/admin/v1/inventory/stocks?${qs(p)}`),
  setSafetyStock: (offerId: string, body: S["SafetyStockRequest"]) =>
    request<void>(`/api/admin/v1/inventory/stocks/${offerId}/safety-stock`, { method: "PUT", body }),
  adjustments: (p: { page: number; size: number; status?: string }) =>
    request<S["PageResultAdjustmentRecord"]>(`/api/admin/v1/inventory/adjustments?${qs(p)}`),
  submitAdjustment: (body: SubmitAdjustmentRequest, idempotencyKey: string) =>
    request<S["SubmitAdjustmentResponse"]>("/api/admin/v1/inventory/adjustments", { method: "POST", body, idempotencyKey }),
  confirmAdjustment: (no: string) => request<void>(`/api/admin/v1/inventory/adjustments/${no}/confirm`, { method: "POST" }),
  cancelAdjustment: (no: string) => request<void>(`/api/admin/v1/inventory/adjustments/${no}/cancel`, { method: "POST" }),
  stockLogs: (p: { page: number; size: number; offerId?: string; bizNo?: string }) =>
    request<S["PageResultStockLogItem"]>(`/api/admin/v1/inventory/logs?${qs(p)}`),
};
