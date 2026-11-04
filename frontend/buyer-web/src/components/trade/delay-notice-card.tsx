"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useState } from "react";
import { Button } from "@/components/ui/button";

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

const date = (iso?: string) =>
  iso
    ? new Date(`${iso}T12:00:00Z`).toLocaleDateString("en-US", { month: "short", day: "numeric", year: "numeric", timeZone: "UTC" })
    : "";
const dateTime = (iso?: string) =>
  iso ? new Date(iso).toLocaleString("en-US", { timeZone: "America/Los_Angeles", dateStyle: "medium", timeStyle: "short" }) + " PT" : "";

const OUTCOME_TEXT: Record<string, string> = {
  CONSENTED: "You agreed to wait.",
  DEEMED: "We didn't hear from you, so we're treating that as your OK to wait.",
  DECLINED: "You chose to cancel. We'll refund the canceled items to your original payment method.",
  AUTO_CANCELED: "We didn't ship in time, so we canceled these items. We'll refund them to your original payment method.",
  CLOSED: "This notice is no longer active.",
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
      setError(errorMessage(e, "We couldn't save your response."));
    } finally {
      setBusy(false);
    }
  };

  const pending = n.outcome === "PENDING";
  const actionNeeded = !!n.respondable && !!n.consentRequired;
  return (
    <div role="region" aria-label="Shipping delay" className="rounded border border-line p-3 text-sm">
      <p className="font-medium">{actionNeeded ? "Action needed: your order is delayed" : "Your order is delayed"}</p>
      <p>
        We couldn&apos;t ship by {date(n.originalShipBy)}.{" "}
        {n.newShipBy ? `The new expected ship date is ${date(n.newShipBy)}.` : "We can't give a new ship date yet."}
      </p>
      {n.respondable && (
        <p className="text-ink-muted">
          {n.consentRequired
            ? `Please respond by ${dateTime(n.consentDeadlineAt)}, or the items will be canceled and refunded in full.`
            : `If we don't hear from you by ${dateTime(n.consentDeadlineAt)}, we'll treat it as your OK to wait.`}
        </p>
      )}
      {!pending && OUTCOME_TEXT[n.outcome ?? ""] && <p className="text-ink-muted">{OUTCOME_TEXT[n.outcome ?? ""]}</p>}
      {pending && !n.respondable && !n.canCancel && (
        <p className="text-ink-muted">The time to respond has passed. If we can&apos;t ship, the items will be canceled and refunded.</p>
      )}
      {(n.respondable || n.canCancel) && !confirming && (
        <div className="mt-2 flex flex-wrap gap-2">
          {n.respondable && (
            <Button loading={busy} onClick={() => send("CONSENT")}>
              Wait for it
            </Button>
          )}
          {n.canCancel && (
            <Button variant="secondary" disabled={busy} onClick={() => setConfirming(true)}>
              Cancel for a full refund
            </Button>
          )}
        </div>
      )}
      {confirming && (
        <div className="mt-2 space-y-2">
          <p>Cancel the delayed items and refund them to your original payment method? This can&apos;t be undone.</p>
          <div className="flex flex-wrap gap-2">
            <Button loading={busy} onClick={() => send("CANCEL")}>
              Yes, cancel and refund
            </Button>
            <Button variant="secondary" disabled={busy} onClick={() => setConfirming(false)}>
              Keep my order
            </Button>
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
