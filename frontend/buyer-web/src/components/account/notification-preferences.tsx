"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { GENERIC_ERROR } from "@/lib/copy";
import { notificationPreferenceApi, type NotificationPreferenceItem } from "@/lib/notification-preferences";

/** 买家能改的项与文案；短信项（Twilio 未接入）available = false，不显示开关。 */
const TOGGLES: { key: string; title: string; description: string }[] = [
  {
    key: "MARKETING_EMAIL",
    title: "Deals and reminders",
    description:
      "Offers, product news, and reminders about items left in your cart. Unsubscribe anytime. Unsubscribing also cancels back-in-stock alerts you have set up.",
  },
  {
    key: "REVIEW_INVITATION_EMAIL",
    title: "Review requests",
    description: "One email per completed order asking how your purchase went.",
  },
  {
    key: "BACK_IN_STOCK_EMAIL",
    title: "Back-in-stock alerts",
    description:
      "One email for each item you asked us to watch. While this is off, no alerts are sent. Turning it back on resumes alerts that haven't expired.",
  },
  {
    key: "MARKETING_INBOX",
    title: "Message center reminders",
    description: "Reminders in your message center, such as a coupon about to expire.",
  },
];

/** 通知偏好中心（账号页）。订单与账号邮件必须发送，不提供开关。 */
export function NotificationPreferences() {
  const [items, setItems] = useState<NotificationPreferenceItem[] | null>(null);
  const [error, setError] = useState<unknown>();
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const load = () =>
    notificationPreferenceApi
      .list()
      .then((r) => setItems(r.items ?? []))
      .catch(setError);
  useEffect(() => {
    load();
  }, []);

  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!items) return <PageSkeleton />;

  const change = async (key: string, optedIn: boolean) => {
    setBusy(key);
    setNotice(null);
    try {
      const r = await notificationPreferenceApi.update(key, optedIn);
      setItems(r.items ?? []);
      setNotice("Your preferences have been saved.");
    } catch (e) {
      setNotice(errorMessage(e, GENERIC_ERROR));
    } finally {
      setBusy(null);
    }
  };

  return (
    <div className="max-w-xl space-y-6">
      <h1 className="text-2xl font-semibold">Email preferences</h1>
      <ul className="space-y-4">
        {TOGGLES.map((t) => {
          const item = items.find((i) => i.key === t.key);
          return (
            <li key={t.key}>
              <label className="flex items-start gap-3">
                <input
                  type="checkbox"
                  className="mt-1"
                  checked={item?.optedIn ?? false}
                  disabled={busy !== null}
                  onChange={(e) => change(t.key, e.target.checked)}
                />
                <span>
                  <span className="block font-medium">{t.title}</span>
                  <span className="block text-sm text-ink-muted">{t.description}</span>
                </span>
              </label>
            </li>
          );
        })}
      </ul>
      {notice && (
        <p role="status" className="text-sm">
          {notice}
        </p>
      )}
      <section aria-labelledby="required-h" className="space-y-1">
        <h2 id="required-h" className="font-medium">
          Order and account emails
        </h2>
        <p className="text-sm text-ink-muted">
          We always send emails about your orders, refunds, and account security. These can&apos;t be turned off.
        </p>
      </section>
    </div>
  );
}
