import { useQuery } from "@tanstack/react-query";
import { adminApi } from "./api";

export type { StaffSession } from "./api";

/** 员工会话（GET /api/admin/v1/session：员工信息、权限点；未登录 401）。 */
export function useStaffSession() {
  return useQuery({
    queryKey: ["admin-session"],
    queryFn: adminApi.session,
    staleTime: 60_000,
  });
}
