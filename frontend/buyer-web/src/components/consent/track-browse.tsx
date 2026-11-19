"use client";

import { useEffect, useRef } from "react";
import { trackBrowse, type BrowseEvent, type BrowseProps } from "@/lib/posthog";
import { useConsent } from "./consent-provider";

/** PostHog 浏览事件（平台 SPI 计划 K2）：同意层就绪且已同意分析后，同一组属性只记录一次（与 TrackEvent 同样的写法）。 */
export function TrackBrowse({ event, props }: { event: BrowseEvent; props: BrowseProps }) {
  const { ready, analytics } = useConsent();
  const key = `${event}:${JSON.stringify(props)}`;
  const sent = useRef<string | null>(null);
  useEffect(() => {
    if (!ready || !analytics || sent.current === key) return;
    sent.current = key;
    trackBrowse(event, props);
    // key 已包含 props 的内容
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [ready, analytics, key]);
  return null;
}
