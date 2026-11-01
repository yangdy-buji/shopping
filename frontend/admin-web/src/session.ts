import { useQuery } from "@tanstack/react-query";
import { request } from "@yuanyuan/api-client";

/** 员工会话（迭代 1 接入 GET /api/admin/v1/session：员工信息、角色、权限点；未登录 401）。 */
export interface StaffSession {
  staffId: string;
  displayName: string;
  roles: string[];
  permissions: string[];
}

export function useStaffSession() {
  return useQuery({
    queryKey: ["admin-session"],
    queryFn: () => request<StaffSession>("/api/admin/v1/session"),
    staleTime: 60_000,
  });
}
