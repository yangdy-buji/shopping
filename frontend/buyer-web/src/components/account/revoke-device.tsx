"use client";

import { request } from "@yuanyuan/api-client";
import { useSearchParams } from "next/navigation";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { useTranslations } from "next-intl";

/**
 * 新设备提醒邮件里的“不是我”确认页：点击按钮才登出那台设备（邮件网关预取链接不会触发登出）。
 * 不要求登录：令牌本身就是一次性凭证。
 */
export function RevokeDevice() {
  const t = useTranslations("account.revokeDevice");
  const token = useSearchParams().get("token");
  const [state, setState] = useState<"idle" | "busy" | "done" | "invalid" | "error">(token ? "idle" : "invalid");

  async function revoke() {
    setState("busy");
    try {
      const r = await request<{ revoked?: boolean }>("/api/buyer/v1/auth/sessions/revoke", { method: "POST", body: { token } });
      setState(r.revoked ? "done" : "invalid");
    } catch {
      setState("error");
    }
  }

  return (
    <div className="mx-auto max-w-md space-y-4">
      <h1 className="text-2xl font-semibold">{t("wasntYou")}</h1>
      {state === "done" ? (
        <p role="status">{t.rich("thatDeviceHasBeenSigned", { link: (chunks) => <a href="/login" className="underline">{chunks}</a> })}</p>
      ) : state === "invalid" ? (
        <p role="status">{t("thisLinkHasAlreadyBeen")}</p>
      ) : (
        <>
          <p>{t("ifYouDidntJustSign")}</p>
          {state === "error" && (
            <p role="alert" className="text-danger-600">{t("somethingWentWrongPleaseTry")}</p>
          )}
          <Button variant="danger" loading={state === "busy"} onClick={revoke}>{t("signOutThatDevice")}</Button>
        </>
      )}
    </div>
  );
}
