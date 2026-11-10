"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { reviewApi } from "@/lib/reviews";
import { useTranslations } from "next-intl";

/**
 * 不再邀请评价：按钮确认后提交（不在打开页面时自动提交，避免邮件安全扫描器预取链接误退订）。
 * 只影响评价邀请邮件，订单与账号通知照常发送。
 */
export function ReviewEmailOptOut({ token }: { token: string }) {
  const tg = useTranslations("common");
  const t = useTranslations("review.optOut");
  const [state, setState] = useState<"idle" | "busy" | "done">("idle");
  const [error, setError] = useState<string | null>(null);
  if (state === "done") {
    return (
      <div role="status" className="space-y-2">
        <h1 className="text-2xl font-semibold">{t("youreUnsubscribed")}</h1>
        <p>{t("youWontReceiveReviewRequest")}</p>
      </div>
    );
  }
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">{t("stopReviewRequestEmails")}</h1>
      <p>{t("wellStopAskingYouTo")}</p>
      {error && (
        <p role="alert" className="text-sm text-danger-600">
          {error}
        </p>
      )}
      <Button
        loading={state === "busy"}
        disabled={!token}
        onClick={async () => {
          setState("busy");
          setError(null);
          try {
            await reviewApi.optOutByToken(token);
            setState("done");
          } catch (e) {
            setError(errorMessage(e, tg("genericError")));
            setState("idle");
          }
        }}
      >{t("stopReviewEmails")}</Button>
    </div>
  );
}
