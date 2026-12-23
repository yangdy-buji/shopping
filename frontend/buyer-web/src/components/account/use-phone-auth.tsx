"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { useEffect, useState } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { safeNext } from "@/lib/account";
import { notifySessionChanged } from "@/lib/session";
import { notifyCartChanged } from "@/lib/trade";

/** 带上登录后的回跳地址；不带手机号（个人信息不进地址栏）。 */
export function withNext(path: string, next: string): string {
  return next === "/" ? path : `${path}?next=${encodeURIComponent(next)}`;
}

/** 手机号注册、登录、找回密码三个表单共用的提交状态：错误、重发倒计时、人机验证与登录后的跳转（cn-#97）。 */
export function usePhoneAuth() {
  const tg = useTranslations("common");
  const t = useTranslations("account.phoneAuth");
  const router = useRouter();
  const next = safeNext(useSearchParams().get("next"));
  const challenge = useChallenge();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<{ message: string; code?: string }>();
  const [cooldown, setCooldown] = useState(0);

  useEffect(() => {
    if (cooldown <= 0) return;
    const timer = setTimeout(() => setCooldown((c) => c - 1), 1000);
    return () => clearTimeout(timer);
  }, [cooldown]);

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError(undefined);
    try {
      await action();
    } catch (e) {
      if (challenge.handle(e)) {
        setError({ message: t("challengeRequired") });
        return;
      }
      // 后端已处理过这次请求，带去的令牌已用掉
      challenge.clear();
      setError({ message: errorMessage(e, tg("genericError")), code: e instanceof ApiError ? e.code : undefined });
      if (e instanceof ApiError && e.code === "AUTH_OTP_COOLDOWN") setCooldown(60);
    } finally {
      setBusy(false);
    }
  }

  /** 会话已建立：页头与购物车重读（游客购物车已在服务端并入）。 */
  function signedIn() {
    notifySessionChanged();
    notifyCartChanged();
  }

  function leave(to: string = next) {
    router.replace(to);
    router.refresh();
  }

  return {
    next,
    busy,
    error,
    clearError: () => setError(undefined),
    cooldown,
    setCooldown,
    challenge,
    /** 需要人机验证但还没完成。 */
    challengePending: challenge.required && !challenge.token,
    run,
    signedIn,
    leave,
  };
}

/** 错误提示；手机号已注册 / 未注册时给出对应入口。 */
export function PhoneAuthError({ error, next }: { error?: { message: string; code?: string }; next: string }) {
  const t = useTranslations("account.phoneAuth");
  if (!error) return null;
  return (
    <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">
      {error.message}
      {error.code === "AUTH_PHONE_REGISTERED" && (
        <Link href={withNext("/login", next)} className="ml-2 font-medium underline">{t("goToSignIn")}</Link>
      )}
      {error.code === "AUTH_PHONE_NOT_REGISTERED" && (
        <Link href={withNext("/login/register", next)} className="ml-2 font-medium underline">{t("goToRegister")}</Link>
      )}
    </p>
  );
}
