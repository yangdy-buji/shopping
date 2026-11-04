"use client";

import { usePathname } from "next/navigation";
import { useEffect } from "react";
import { flushQueued, isPaymentRoute } from "@/lib/analytics";
import { PRIVATE_TOKEN_ROUTES } from "@/lib/routes";
import { useConsent } from "./consent-provider";

type GtagWindow = Window & {
  dataLayer?: unknown[];
  gtag?: (...args: unknown[]) => void;
  [key: `ga-disable-${string}`]: boolean | undefined;
};

export const GTAG_SRC = "https://www.googletagmanager.com/gtag/js";

/** 是否应加载 gtag：配置了衡量 ID、已同意分析、且不在结算与支付路由（三者同时满足）。 */
export function shouldLoadGtag(measurementId: string | undefined, analytics: boolean, path: string): boolean {
  const privateToken = PRIVATE_TOKEN_ROUTES.some((p) => path === p || path.startsWith(p + "/"));
  return !!measurementId && analytics && !isPaymentRoute(path) && !privateToken;
}

/**
 * GA4 加载器（用户决定 #5）：只在 shouldLoadGtag 为真时注入 gtag.js；Consent Mode v2 默认全部拒绝，按同意更新；
 * 关闭 Google signals 与广告个性化（只做分析，不用于广告）。撤回同意时设置 ga-disable 并更新为拒绝。
 */
export function AnalyticsLoader({ measurementId }: { measurementId?: string }) {
  const { ready, analytics } = useConsent();
  const path = usePathname() ?? "/";
  const load = ready && shouldLoadGtag(measurementId, analytics, path);

  useEffect(() => {
    if (!measurementId) return;
    const w = window as unknown as GtagWindow;
    if (w.gtag && isPaymentRoute(path) && document.querySelector(`script[src^="${GTAG_SRC}"]`)) {
      // 站内跳转进结算 / 支付页时 gtag 仍驻留在内存：整页重新加载，确保支付页文档里没有任何分析脚本（且拿到严格 CSP）
      window.location.replace(window.location.href);
      return;
    }
    if (!load) {
      if (w.gtag) {
        w[`ga-disable-${measurementId}`] = true;
        w.gtag("consent", "update", { analytics_storage: "denied" });
      }
      return;
    }
    w[`ga-disable-${measurementId}`] = false;
    if (!w.gtag) {
      w.dataLayer = w.dataLayer ?? [];
      w.gtag = function gtag() {
        // gtag.js 约定：推入 arguments 对象
        w.dataLayer!.push(arguments);
      };
      w.gtag("consent", "default", {
        ad_storage: "denied",
        ad_user_data: "denied",
        ad_personalization: "denied",
        analytics_storage: "denied",
      });
      w.gtag("js", new Date());
      w.gtag("config", measurementId, {
        // host-only Cookie：_ga 只写在 www.{base}，不随请求带到 admin / open / hooks 等子域（缺省 auto 会写到 .{base}；docs/runbook/domains.md）
        cookie_domain: "none",
        allow_google_signals: false,
        allow_ad_personalization_signals: false,
      });
      const s = document.createElement("script");
      s.async = true;
      s.src = `${GTAG_SRC}?id=${encodeURIComponent(measurementId)}`;
      s.dataset.consent = "analytics";
      document.head.appendChild(s);
    }
    w.gtag("consent", "update", { analytics_storage: "granted" });
    flushQueued();
  }, [load, measurementId, path]);

  return null;
}
