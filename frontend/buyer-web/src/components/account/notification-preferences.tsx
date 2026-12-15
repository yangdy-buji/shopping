"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { notificationPreferenceApi, type NotificationPreferenceItem } from "@/lib/notification-preferences";
import { useTranslations } from "next-intl";
import { useSiteCountry } from "@/components/site/site-params";

/** 买家能改的项与文案；短信项（Twilio 未接入）available = false，不显示开关。 */
/** 文案在 account.notificationPreferences.toggles.{key}.{title|description}。 */
const TOGGLES = [{ key: "MARKETING_EMAIL" }, { key: "REVIEW_INVITATION_EMAIL" }, { key: "BACK_IN_STOCK_EMAIL" }, { key: "MARKETING_INBOX" }] as const;
/** 中国站（手机号 / 微信登录，不发邮件）只有站内信提醒可开关；页面叫“消息设置”（cn-trial 复测 #26）。 */
const CN_TOGGLES = TOGGLES.filter((t) => t.key === "MARKETING_INBOX");

/** 通知偏好中心（账号页）。订单与账号邮件必须发送，不提供开关。 */
export function NotificationPreferences() {
  const tg = useTranslations("common");
  const tr = useTranslations("account.notificationPreferences");
  const [items, setItems] = useState<NotificationPreferenceItem[] | null>(null);
  const [error, setError] = useState<unknown>();
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const chinaSite = useSiteCountry() === "CN";
  const toggles = chinaSite ? CN_TOGGLES : TOGGLES;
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
      setNotice(tr("saved"));
    } catch (e) {
      setNotice(errorMessage(e, tg("genericError")));
    } finally {
      setBusy(null);
    }
  };

  return (
    <div className="max-w-xl space-y-6">
      <h1 className="text-2xl font-semibold">{chinaSite ? tr("messageSettings") : tr("emailPreferences")}</h1>
      <ul className="space-y-4">
        {toggles.map((t) => {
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
                  <span className="block font-medium">{tr(`toggles.${t.key}.title`)}</span>
                  <span className="block text-sm text-ink-muted">{tr(`toggles.${t.key}.description`)}</span>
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
        <h2 id="required-h" className="font-medium">{chinaSite ? tr("orderAndAccountMessages") : tr("orderAndAccountEmails")}</h2>
        <p className="text-sm text-ink-muted">{chinaSite ? tr("weAlwaysSendMessagesAbout") : tr("weAlwaysSendEmailsAbout")}</p>
      </section>
    </div>
  );
}
