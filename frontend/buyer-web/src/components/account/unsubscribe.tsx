"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { GENERIC_ERROR } from "@/lib/copy";
import { notificationPreferenceApi } from "@/lib/notification-preferences";

const TOPICS: Record<string, string> = {
  MARKETING_EMAIL: "deals and reminder emails",
  REVIEW_INVITATION_EMAIL: "review request emails",
  BACK_IN_STOCK_EMAIL: "back-in-stock emails",
};

/**
 * 邮件页脚退订链接的落地页（免登录，签名令牌）。按钮确认后才提交：打开页面不改变状态，避免邮件安全扫描器预取链接误退订；
 * 邮箱客户端的一键退订走 List-Unsubscribe-Post，不经过本页。
 */
export function Unsubscribe({ token }: { token: string }) {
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

  if (state === "loading") return <p>Loading…</p>;
  if (state === "invalid") {
    return (
      <div className="space-y-2">
        <h1 className="text-2xl font-semibold">This link isn&apos;t valid</h1>
        <p>
          Sign in to change your{" "}
          <a href="/account/notifications" className="underline">
            email preferences
          </a>
          .
        </p>
      </div>
    );
  }
  const label = TOPICS[topic ?? ""] ?? "these emails";
  if (state === "done") {
    return (
      <div role="status" className="space-y-2">
        <h1 className="text-2xl font-semibold">You&apos;re unsubscribed</h1>
        <p>You won&apos;t receive {label} anymore. Order and account emails are not affected.</p>
        <p>
          Changed your mind? Update your{" "}
          <a href="/account/notifications" className="underline">
            email preferences
          </a>
          .
        </p>
      </div>
    );
  }
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">Unsubscribe from {label}?</h1>
      <p>Order and account emails are not affected.</p>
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
            setError(errorMessage(e, GENERIC_ERROR));
            setState("idle");
          }
        }}
      >
        Unsubscribe
      </Button>
    </div>
  );
}
