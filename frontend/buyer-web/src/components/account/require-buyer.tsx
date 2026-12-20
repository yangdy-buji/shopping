"use client";

import { useRouter } from "next/navigation";
import { useEffect } from "react";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { notifySessionChanged, useSession } from "@/lib/session";

/** 需要登录的页面：未登录跳转登录页并带回跳地址。 */
export function RequireBuyer({ next, children }: { next: string; children: React.ReactNode }) {
  const state = useSession();
  const router = useRouter();
  useEffect(() => {
    if (state.status === "anonymous") router.replace(`/login?next=${encodeURIComponent(next)}`);
  }, [state.status, next, router]);
  if (state.status === "authenticated") return <>{children}</>;
  // 会话查询失败（不是未登录）可以重试：通知所有 useSession 重新查询，查到后本组件随状态切换
  if (state.status === "error") return <ErrorState error={state.error} onRetry={notifySessionChanged} />;
  return <PageSkeleton />;
}
