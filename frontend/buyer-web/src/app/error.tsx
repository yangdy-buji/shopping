"use client";

import { ErrorState } from "@/components/ui/states";

/** 路由级错误边界：展示可重试的错误，带 traceId 便于客服排查；不展示堆栈。 */
export default function RouteError({ error, reset }: { error: Error & { digest?: string }; reset: () => void }) {
  return <ErrorState error={error} onRetry={reset} />;
}
