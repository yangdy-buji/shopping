"use client";

import { errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { GENERIC_ERROR } from "@/lib/copy";
import { trackingApi, type DelayLink } from "@/lib/tracking";
import { DelayNoticeCard } from "./delay-notice-card";

/**
 * FTC 延迟通知邮件链接的落地页（免登录，签名令牌；变更 iteration-5 #172）：打开只读，点按钮才提交，
 * 邮件安全扫描器预取链接不会替买家做决定。能否操作只看后端给的 respondable / canCancel。
 */
export function DelayResponse({ token }: { token: string }) {
  const [link, setLink] = useState<DelayLink | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loaded, setLoaded] = useState(!token);

  useEffect(() => {
    if (!token) return;
    trackingApi.delayLink(token).then(
      (r) => {
        setLink(r);
        setLoaded(true);
      },
      (e) => {
        setError(errorMessage(e, GENERIC_ERROR));
        setLoaded(true);
      },
    );
  }, [token]);

  if (!loaded) return <p role="status">Loading…</p>;
  if (!link) {
    return (
      <div className="space-y-3">
        <h1 className="text-2xl font-semibold">We can&apos;t open this link</h1>
        <p role="alert">{error ?? "This link is invalid or has expired. Sign in to see your order."}</p>
        <Button asChild variant="secondary">
          <Link href="/orders">Go to your orders</Link>
        </Button>
      </div>
    );
  }
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">Order {link.orderNo}</h1>
      {(link.lines ?? []).length > 0 && (
        <ul aria-label="Delayed items" className="list-disc pl-6 text-sm">
          {(link.lines ?? []).map((l, i) => (
            <li key={i}>
              {l.title ?? "Item"} × {l.quantity}
            </li>
          ))}
        </ul>
      )}
      <DelayNoticeCard
        notice={link}
        onRespond={async (response) => {
          setLink(await trackingApi.respondDelayLink(token, response));
        }}
      />
      <p className="text-sm text-ink-muted">
        <Link className="underline" href={`/orders/${encodeURIComponent(link.orderNo ?? "")}`}>
          Sign in to view your order
        </Link>
      </p>
    </div>
  );
}
