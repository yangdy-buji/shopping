"use client";

import { errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { trackingApi, type DelayLink } from "@/lib/tracking";
import { DelayNoticeCard } from "./delay-notice-card";
import { useTranslations } from "next-intl";

/**
 * FTC 延迟通知邮件链接的落地页（免登录，签名令牌；变更 iteration-5 #172）：打开只读，点按钮才提交，
 * 邮件安全扫描器预取链接不会替买家做决定。能否操作只看后端给的 respondable / canCancel。
 */
export function DelayResponse({ token }: { token: string }) {
  const tg = useTranslations("common");
  const t = useTranslations("trade.delayResponse");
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
        setError(errorMessage(e, tg("genericError")));
        setLoaded(true);
      },
    );
  }, [token, tg]);

  if (!loaded) return <p role="status">{t("loading")}</p>;
  if (!link) {
    return (
      <div className="space-y-3">
        <h1 className="text-2xl font-semibold">{t("weCantOpenThisLink")}</h1>
        <p role="alert">{error ?? t("thisLinkIsInvalidOr")}</p>
        <Button asChild variant="secondary">
          <Link href="/orders">{t("goToYourOrders")}</Link>
        </Button>
      </div>
    );
  }
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">{t("order", { orderNo: link.orderNo ?? "" })}</h1>
      {(link.lines ?? []).length > 0 && (
        <ul aria-label={t("delayedItems")} className="list-disc pl-6 text-sm">
          {(link.lines ?? []).map((l, i) => (
            <li key={i}>
              {l.title ?? t("item")} × {l.quantity}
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
        <Link className="underline" href={`/orders/${encodeURIComponent(link.orderNo ?? "")}`}>{t("signInToViewYour")}</Link>
      </p>
    </div>
  );
}
