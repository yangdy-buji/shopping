"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { notificationPreferenceApi } from "@/lib/notification-preferences";
import { useTranslations } from "next-intl";
import { codeText } from "@/i18n/types";


/**
 * 邮件页脚退订链接的落地页（免登录，签名令牌）。按钮确认后才提交：打开页面不改变状态，避免邮件安全扫描器预取链接误退订；
 * 邮箱客户端的一键退订走 List-Unsubscribe-Post，不经过本页。
 */
export function Unsubscribe({ token }: { token: string }) {
  const tg = useTranslations("common");
  const t = useTranslations("account.unsubscribe");
  const [topic, setTopic] = useState<string | null>(null);
  const [state, setState] = useState<"loading" | "invalid" | "idle" | "busy" | "done">(token ? "loading" : "invalid");
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!token) return;
    notificationPreferenceApi
      .describeUnsubscribe(token)
      .then((r) => {
        setTopic(r.topic ?? null);
        setState("idle");
      })
      .catch(() => setState("invalid"));
  }, [token]);

  if (state === "loading") return <p>{t("loading")}</p>;
  if (state === "invalid") {
    return (
      <div className="space-y-2">
        <h1 className="text-2xl font-semibold">{t("thisLinkIsntValid")}</h1>
        <p>{t.rich("signInToChangeYour", { link: (chunks) => <a href="/account/notifications" className="underline">{chunks}</a> })}</p>
      </div>
    );
  }
  const label = codeText(t, "topics", topic, t("topics.DEFAULT"));
  if (state === "done") {
    return (
      <div role="status" className="space-y-2">
        <h1 className="text-2xl font-semibold">{t("youreUnsubscribed")}</h1>
        <p>{t("youWontReceiveAnymoreOrder", { label })}</p>
        <p>{t.rich("changedYourMindUpdateYour", { link: (chunks) => <a href="/account/notifications" className="underline">{chunks}</a> })}</p>
      </div>
    );
  }
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">{t("unsubscribeFrom", { label })}</h1>
      <p>{t("orderAndAccountEmailsAre")}</p>
      {error && (
        <p role="alert" className="text-sm text-danger-600">
          {error}
        </p>
      )}
      <Button
        loading={state === "busy"}
        onClick={async () => {
          setState("busy");
          setError(null);
          try {
            await notificationPreferenceApi.unsubscribe(token);
            setState("done");
          } catch (e) {
            setError(errorMessage(e, tg("genericError")));
            setState("idle");
          }
        }}
      >{t("unsubscribe")}</Button>
    </div>
  );
}
