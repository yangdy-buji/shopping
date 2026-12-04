"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { useTranslations, useLocale } from "next-intl";
import { codeText, type Translator } from "@/i18n/types";
import { formatBusinessDate, formatDate, formatDateTime } from "@/lib/format";
import { useSiteParams } from "@/components/site/site-params";

/** 订单详情与邮件链接落地页共用的那部分字段。 */
export type DelayNoticeFacts = {
  seq?: number;
  originalShipBy?: string;
  newShipBy?: string;
  consentRequired?: boolean;
  consentDeadlineAt?: string;
  respondable?: boolean;
  canCancel?: boolean;
  outcome?: string;
};

const date = (iso: string | undefined, locale: string) => formatBusinessDate(iso, locale, { month: "short", day: "numeric", year: "numeric" });
/** 截止时间按站点业务日时区显示（美国站太平洋时间；中国站北京时间，cn-#2）。 */
const dateTime = (iso: string | undefined, locale: string, tp: Translator<"trade.delayNoticeCard">, zone: string) => {
  if (!iso) return "";
  const time = formatDateTime(iso, locale, { timeZone: zone, dateStyle: "medium", timeStyle: "short" });
  return zone === "America/Los_Angeles" ? tp("pacificTime", { time }) : tp("siteTime", { time });
};

/**
 * 一次 FTC 发货延迟通知（买家端订单详情 / 邮件链接共用）。按钮只看后端的 respondable / canCancel，不在前端另写判定；
 * 取消退款要二次确认，避免误点；二次延迟与超 30 天的通知突出“须回复”。
 */
export function DelayNoticeCard({
  notice: n,
  onRespond,
}: {
  notice: DelayNoticeFacts;
  onRespond: (response: "CONSENT" | "CANCEL") => Promise<void>;
}) {
  const locale = useLocale();
  const t = useTranslations("trade.delayNoticeCard");
  const zone = useSiteParams().businessZone;
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const send = async (response: "CONSENT" | "CANCEL") => {
    setBusy(true);
    setError(null);
    try {
      await onRespond(response);
      setConfirming(false);
    } catch (e) {
      setError(errorMessage(e, t("saveFailed")));
    } finally {
      setBusy(false);
    }
  };

  const pending = n.outcome === "PENDING";
  const actionNeeded = !!n.respondable && !!n.consentRequired;
  return (
    <div role="region" aria-label={t("shippingDelay")} className="rounded border border-line p-3 text-sm">
      <p className="font-medium">{actionNeeded ? t("actionNeededYourOrderIs") : t("yourOrderIsDelayed")}</p>
      <p>{t("weCouldntShipBy", { originalShipBy: date(n.originalShipBy, locale) })}
        {n.newShipBy ? t("newShipBy", { date: date(n.newShipBy, locale) }) : t("weCantGiveANew")}
      </p>
      {n.respondable && (
        <p className="text-ink-muted">
          {n.consentRequired
            ? t("respondBy", { deadline: dateTime(n.consentDeadlineAt, locale, t, zone) })
            : t("deemedBy", { deadline: dateTime(n.consentDeadlineAt, locale, t, zone) })}
        </p>
      )}
      {!pending && codeText(t, "outcome", n.outcome, "") && <p className="text-ink-muted">{codeText(t, "outcome", n.outcome, "")}</p>}
      {pending && !n.respondable && !n.canCancel && (
        <p className="text-ink-muted">{t("theTimeToRespondHas")}</p>
      )}
      {(n.respondable || n.canCancel) && !confirming && (
        <div className="mt-2 flex flex-wrap gap-2">
          {n.respondable && (
            <Button loading={busy} onClick={() => send("CONSENT")}>{t("waitForIt")}</Button>
          )}
          {n.canCancel && (
            <Button variant="secondary" disabled={busy} onClick={() => setConfirming(true)}>{t("cancelForAFullRefund")}</Button>
          )}
        </div>
      )}
      {confirming && (
        <div className="mt-2 space-y-2">
          <p>{t("cancelTheDelayedItemsAnd")}</p>
          <div className="flex flex-wrap gap-2">
            <Button loading={busy} onClick={() => send("CANCEL")}>{t("yesCancelAndRefund")}</Button>
            <Button variant="secondary" disabled={busy} onClick={() => setConfirming(false)}>{t("keepMyOrder")}</Button>
          </div>
        </div>
      )}
      {error && (
        <p role="alert" className="mt-2 text-danger-600">
          {error}
        </p>
      )}
    </div>
  );
}
