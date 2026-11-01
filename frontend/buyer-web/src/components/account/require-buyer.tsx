"use client";

import { useRouter } from "next/navigation";
import { useEffect } from "react";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { useSession } from "@/lib/session";

/** 需要登录的页面：未登录跳转登录页并带回跳地址。 */
export function RequireBuyer({ next, children }: { next: string; children: React.ReactNode }) {
  const state = useSession();
  const router = useRouter();
  useEffect(() => {
    if (state.status === "anonymous") router.replace(`/login?next=${encodeURIComponent(next)}`);
  }, [state.status, next, router]);
  if (state.status === "authenticated") return <>{children}</>;
  if (state.status === "error") return <ErrorState error={state.error} />;
  return <PageSkeleton />;
}
