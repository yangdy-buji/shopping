"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { GENERIC_ERROR } from "@/lib/copy";
import { reviewApi } from "@/lib/reviews";

/**
 * 不再邀请评价：按钮确认后提交（不在打开页面时自动提交，避免邮件安全扫描器预取链接误退订）。
 * 只影响评价邀请邮件，订单与账号通知照常发送。
 */
export function ReviewEmailOptOut({ token }: { token: string }) {
  const [state, setState] = useState<"idle" | "busy" | "done">("idle");
  const [error, setError] = useState<string | null>(null);
  if (state === "done") {
    return (
      <div role="status" className="space-y-2">
        <h1 className="text-2xl font-semibold">You&apos;re unsubscribed</h1>
        <p>You won&apos;t receive review request emails anymore. Order and account emails are not affected.</p>
      </div>
    );
  }
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">Stop review request emails?</h1>
      <p>We&apos;ll stop asking you to review your purchases by email. Order and account emails are not affected.</p>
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
            setError(errorMessage(e, GENERIC_ERROR));
            setState("idle");
          }
        }}
      >
        Stop review emails
      </Button>
    </div>
  );
}
