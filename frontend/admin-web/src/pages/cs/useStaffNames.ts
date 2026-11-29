import { useQuery } from "@tanstack/react-query";
import { adminApi } from "../../api";
import { useStaffSession } from "../../session";

/**
 * 员工 ID → 姓名（客服队列“处理人”列）。员工列表接口要 system:account 权限：有权限时取前 100 个账号；
 * 没有权限时只认得自己（会话里的 displayName），其余仍显示 ID。
 */
export function useStaffNames(): (id?: string | null) => string | undefined {
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const canList = perms.has("*") || perms.has("system:account");
  const accounts = useQuery({
    queryKey: ["staff-names"],
    queryFn: () => adminApi.accounts(1, 100),
    enabled: canList,
    staleTime: 5 * 60_000,
    retry: false,
  });
  const names = new Map<string, string>();
  for (const a of accounts.data?.items ?? [])
    if (a.accountId && a.name) names.set(a.accountId, a.name);
  const me = session.data;
  if (me?.staffId && me.displayName && !names.has(me.staffId))
    names.set(me.staffId, me.displayName);
  return (id) => (id ? names.get(id) : undefined);
}
