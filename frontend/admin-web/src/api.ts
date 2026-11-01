import { request, type AdminComponents } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type StaffSession = S["StaffSession"];
export type LoginResponse = S["LoginResponse"];
export type AccountItem = S["AccountItem"];
export type RoleItem = S["RoleItem"];
export type AuditItem = S["AuditItem"];
export type PermissionDefinition = S["Definition"];
export type CreatedAccount = S["CreatedAccountResponse"];
export type FloorItem = S["FloorItem"];
export type FloorType = NonNullable<FloorItem["type"]>;
export type SaveFloorRequest = S["SaveFloorRequest"];
export type HomePreview = S["PreviewResponse"];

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
  floors: (page = "HOME") => request<FloorItem[]>(`/api/admin/v1/cms/home/floors?page=${page}`),
  createFloor: (body: SaveFloorRequest) => request<FloorItem>("/api/admin/v1/cms/home/floors", { method: "POST", body }),
  updateFloor: (id: string, body: SaveFloorRequest) => request<FloorItem>(`/api/admin/v1/cms/home/floors/${id}`, { method: "PUT", body }),
  publishFloor: (id: string, version: number) =>
    request<void>(`/api/admin/v1/cms/home/floors/${id}/publish`, { method: "POST", body: { version } }),
  offlineFloor: (id: string, version: number) =>
    request<void>(`/api/admin/v1/cms/home/floors/${id}/offline`, { method: "POST", body: { version } }),
  reorderFloors: (page: string, floorIds: string[]) =>
    request<void>("/api/admin/v1/cms/home/floors/order", { method: "PUT", body: { page, floorIds } }),
  previewHome: (page = "HOME", at?: string) =>
    request<HomePreview>(`/api/admin/v1/cms/home/preview?page=${page}${at ? `&at=${encodeURIComponent(at)}` : ""}`),
};
