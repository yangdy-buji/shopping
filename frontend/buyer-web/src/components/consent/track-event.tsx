"use client";

import { useEffect, useRef } from "react";
import { track, type EcommerceEvent, type EcommerceParams } from "@/lib/analytics";
import { useConsent } from "./consent-provider";

/**
 * 页面级埋点：同意层就绪且已同意分析后，对同一组参数只记录一次（如列表浏览、商品浏览、支付结果）。
 * 子组件的 effect 先于同意层执行，所以这里依赖同意状态，而不是在挂载时直接调用 track。
 */
export function TrackEvent({
  event,
  params,
  dedupeId,
}: {
  event: EcommerceEvent;
  params: EcommerceParams;
  /** 跨页面去重键（如售后单号）；purchase / refund 缺省按 transaction_id。 */
  dedupeId?: string;
}) {
  const { ready, analytics } = useConsent();
  const key = `${event}:${JSON.stringify(params)}`;
  const sent = useRef<string | null>(null);
  useEffect(() => {
    if (!ready || !analytics || sent.current === key) return;
    sent.current = key;
    track(event, params, { dedupeId });
    // key 已包含 params 的内容
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [ready, analytics, key]);
  return null;
}
