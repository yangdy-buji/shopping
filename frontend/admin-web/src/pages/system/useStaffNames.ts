import { useQuery } from "@tanstack/react-query";
import { adminApi } from "../../api";
import { useStaffSession } from "../../session";

/**
 * 员工 ID → 姓名（审计日志、技能包发布人等只存员工 ID 的列表用）。员工列表接口要 system:account 权限，
 * 没有该权限或取不到时原样显示 ID；一次取 100 个（接口上限），超出的同样显示 ID。
 */
export function useStaffNames(): (id?: string | null) => string {
  const session = useStaffSession();
  const perms = session.data?.permissions ?? [];
  const allowed = perms.includes("*") || perms.includes("system:account");
  const accounts = useQuery({
    queryKey: ["staff-names"],
    queryFn: () => adminApi.accounts(1, 100),
    enabled: allowed,
    retry: false,
    staleTime: 5 * 60_000,
  });
  const names = new Map<string, string>();
  for (const a of accounts.data?.items ?? []) if (a.accountId && a.name) names.set(a.accountId, a.name);
  return (id) => (id ? (names.get(id) ?? id) : "-");
}
