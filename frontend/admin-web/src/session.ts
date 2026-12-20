import { useQuery } from "@tanstack/react-query";
import { setStaffAuthMode } from "@yuanyuan/api-client";
import { adminApi, type StaffAuthConfig } from "./api";
import { businessZoneOf, setCurrentBusinessZone } from "./siteTime";

export type { StaffSession } from "./api";

/** 员工会话（GET /api/admin/v1/session：员工信息、权限点；未登录 401）。 */
export function useStaffSession() {
  return useQuery({ meta: { silentError: true },
    queryKey: ["admin-session"],
    // 取到会话即记下站点业务日时区，供 formatSiteTime 在非组件代码里用（时间显示统一按站点时区，外部 review 2026-12-19）
    queryFn: async () => {
      const session = await adminApi.session();
      setCurrentBusinessZone(businessZoneOf(session));
      return session;
    },
    staleTime: 60_000,
  });
}

/**
 * 员工登录方式（GET /api/admin/v1/auth/config，公开接口；变更 5-#785）。取到后告诉接口层：PASSPORT 模式下管理后台接口 401 直接跳
 * Passport 登录。取不到时按 LOCAL（现有行为）。
 */
export function useAuthConfig() {
  return useQuery({ meta: { silentError: true },
    queryKey: ["admin-auth-config"],
    queryFn: async () => {
      const config = await adminApi.authConfig();
      setStaffAuthMode(config.mode);
      return config;
    },
    staleTime: Infinity,
  });
}

export function isPassportMode(config: StaffAuthConfig | undefined): boolean {
  return config?.mode === "PASSPORT";
}

/** Passport 控制台里的地址（consoleUrl 末尾的 / 去掉）；没有 consoleUrl 时返回 undefined。 */
export function passportConsoleUrl(config: StaffAuthConfig | undefined, path: string): string | undefined {
  const base = config?.consoleUrl?.replace(/\/+$/, "");
  return base ? base + path : undefined;
}

/**
 * Passport 控制台的应用成员与角色页（Passport 前端路由 /apps/{appKey}/{tab}）。应用键取后台 /auth/config 的 appKey
 * （staging 为 shopping-staging；曾写死 shopping，staging 上跳错应用，2026-11-28）；取不到时按 shopping。
 */
export const passportMembersPath = (appKey?: string | null) => `/apps/${encodeURIComponent(appKey || "shopping")}/members`;
export const passportRolesPath = (appKey?: string | null) => `/apps/${encodeURIComponent(appKey || "shopping")}/roles`;
/** Passport 个人账号安全页（登录后 /login 即个人安全页：密码、通行密钥、两步验证）。 */
export const PASSPORT_SECURITY_PATH = "/login";
