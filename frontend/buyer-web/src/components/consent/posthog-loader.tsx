"use client";

import { usePathname } from "next/navigation";
import { useEffect } from "react";
import { isPaymentRoute } from "@/lib/analytics";
import { isPrivateTokenRoute, setPosthogActive, type PosthogConfig } from "@/lib/posthog";
import { useConsent } from "./consent-provider";

/** 是否激活 PostHog 浏览事件：配置存在（开关 analytics.posthog.browser）、已同意分析、不在结算 / 支付与私有令牌路由（与 GA4 同口径）。 */
export function shouldLoadPosthog(config: PosthogConfig | undefined | null, analytics: boolean, path: string): boolean {
  return !!config && analytics && !isPaymentRoute(path) && !isPrivateTokenRoute(path);
}

/**
 * PostHog 浏览事件加载器（平台 SPI 计划 K2）：不注入任何第三方脚本（手写客户端，见 lib/posthog），只按条件激活或停用发送；
 * 激活时发本会话的 session_started 并补发排队的浏览事件；每次换页都重新激活（首个页面还没有 yy_aid 时 session_started 留到下一页再发）。与 GA4（AnalyticsLoader）并存、口径各自独立（待定 K2-3）。
 */
export function PosthogLoader({ config }: { config?: PosthogConfig }) {
  const { ready, analytics } = useConsent();
  const path = usePathname() ?? "/";
  const load = ready && shouldLoadPosthog(config, analytics, path);
  const host = config?.host;
  const key = config?.key;

  useEffect(() => {
    if (!ready) return;
    setPosthogActive(host && key ? { host, key } : null, load);
  }, [ready, load, host, key, path]);

  return null;
}
