"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { useRouter, useSearchParams } from "next/navigation";
import { useEffect, useState, type FormEvent } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { accountApi, safeNext } from "@/lib/account";
import { notifySessionChanged, useSession } from "@/lib/session";
import { notifyCartChanged } from "@/lib/trade";
import { useTranslations } from "next-intl";

type Step = { kind: "email" } | { kind: "code"; challengeId: string; email: string } | { kind: "bind"; challengeId: string; maskedEmail: string };

/**
 * 邮箱验证码一步登录或注册（用户、商家与权限）；Google / Apple 按钮按后端已启用的方式显示。
 * 社交账号与已有邮箱账号相同时，回调带 social=bind，在这里输入发到该邮箱的验证码完成绑定。
 */
export function LoginForm() {
  const tg = useTranslations("common");
  const tr = useTranslations("account.loginForm");
  const params = useSearchParams();
  const router = useRouter();
  const next = safeNext(params.get("next"));
  const [step, setStep] = useState<Step>(() =>
    params.get("social") === "bind" && params.get("challengeId")
      ? { kind: "bind", challengeId: params.get("challengeId")!, maskedEmail: params.get("email") ?? tr("yourEmailFallback") }
      : { kind: "email" },
  );
  const [email, setEmail] = useState("");
  const [code, setCode] = useState("");
  const [marketing, setMarketing] = useState(false);
  const [error, setError] = useState<string | undefined>(() =>
    params.get("social") === "error" ? tr("socialSignInFailed") : undefined,
  );
  const [busy, setBusy] = useState(false);
  const [cooldown, setCooldown] = useState(0);
  const [providers, setProviders] = useState<string[]>([]);
  // 风控要求人机验证时（一次性邮箱、频率过高）先完成挑战再重试（设计变更 iteration-4 #300）
  const challenge = useChallenge();

  // 已登录的买家打开登录页（书签、后退）直接回目标页，不显示“请登录”（功能验证 #399）
  const session = useSession();
  useEffect(() => {
    if (session.status === "authenticated" && step.kind === "email") router.replace(next);
  }, [session.status, step.kind, next, router]);

  useEffect(() => {
    accountApi.providers().then((r) => setProviders(r.providers ?? [])).catch(() => setProviders([]));
  }, []);

  useEffect(() => {
    if (cooldown <= 0) return;
    const t = setTimeout(() => setCooldown((c) => c - 1), 1000);
    return () => clearTimeout(t);
  }, [cooldown]);

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError(undefined);
    try {
      await action();
    } catch (e) {
      if (challenge.handle(e)) {
        setError(tr("challengeRequired"));
        return;
      }
      setError(errorMessage(e, tg("genericError")));
      if (e instanceof ApiError && e.code === "AUTH_OTP_COOLDOWN") setCooldown(60);
    } finally {
      setBusy(false);
    }
  }

  function sendCode(e?: FormEvent) {
    e?.preventDefault();
    return run(async () => {
      const r = await accountApi.sendOtp(email, challenge.token);
      challenge.reset();
      setStep({ kind: "code", challengeId: r.challengeId!, email });
      setCode("");
      setCooldown(r.cooldownSeconds ?? 60);
    });
  }

  function verify(e: FormEvent) {
    e.preventDefault();
    return run(async () => {
      if (step.kind === "code") {
        await accountApi.verifyOtp({
          challengeId: step.challengeId,
          email: step.email,
          code,
          marketingEmailOptIn: marketing,
          challengeToken: challenge.token,
        });
      } else if (step.kind === "bind") {
        await accountApi.confirmSocialBind(step.challengeId, code);
      }
      // 页头等常驻组件重读会话与购物车件数（游客购物车已在服务端并入）
      notifySessionChanged();
      notifyCartChanged();
      router.replace(next);
      router.refresh();
    });
  }

  return (
    <div className="mx-auto max-w-sm space-y-6">
      <h1 className="text-2xl font-semibold">{step.kind === "bind" ? tr("confirmItsYou") : tr("signInOrCreateAn")}</h1>
      {params.get("reauth") === "1" && (
        <p role="status" className="rounded border border-line p-3 text-sm">{tr("forYourSecurityPleaseSign")}</p>
      )}
      {params.get("revoked") === "1" && (
        <p role="status" className="rounded border border-line p-3 text-sm">{tr("thatDeviceHasBeenSigned")}</p>
      )}
      {error && (
        <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">
          {error}
        </p>
      )}

      {step.kind === "email" && (
        <form onSubmit={sendCode} className="space-y-4" noValidate>
          <TextField label={tr("email")} type="email" autoComplete="email" required value={email} onChange={(e) => setEmail(e.target.value)} />
          {challenge.widget}
          <Button type="submit" loading={busy} className="w-full" disabled={!email || (challenge.required && !challenge.token)}>{tr("continue")}</Button>
          <p className="text-xs text-ink-muted">{tr.rich("byContinuingYouAgreeTo", { link: (chunks) => <a href="/policies/terms" className="underline">{chunks}</a>, link2: (chunks) => <a href="/policies/privacy" className="underline">{chunks}</a>, link3: (chunks) => <a href="/policies/notice-at-collection" className="underline">{chunks}</a> })}</p>
        </form>
      )}

      {(step.kind === "code" || step.kind === "bind") && (
        <form onSubmit={verify} className="space-y-4" noValidate>
          <p className="text-sm">{tr("weSentA6Digit")}<strong>{step.kind === "code" ? step.email : step.maskedEmail}</strong>{tr("itExpiresIn10Minutes")}</p>
          <TextField
            label={tr("verificationCode")}
            inputMode="numeric"
            autoComplete="one-time-code"
            maxLength={6}
            required
            value={code}
            onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))}
          />
          {step.kind === "code" && (
            <label className="flex items-start gap-2 text-sm">
              <input type="checkbox" checked={marketing} onChange={(e) => setMarketing(e.target.checked)} className="mt-1" />
              <span>{tr("emailMeDealsAndProduct")}</span>
            </label>
          )}
          {challenge.widget}
          <Button type="submit" loading={busy} className="w-full" disabled={code.length !== 6 || (challenge.required && !challenge.token)}>
            {step.kind === "bind" ? tr("confirmAndSignIn") : tr("signIn")}
          </Button>
          {step.kind === "code" && (
            <div className="flex justify-between text-sm">
              <button type="button" className="underline" onClick={() => setStep({ kind: "email" })}>{tr("useADifferentEmail")}</button>
              <button type="button" className="underline disabled:no-underline disabled:opacity-60" disabled={cooldown > 0 || busy} onClick={() => sendCode()}>
                {cooldown > 0 ? tr("resendIn", { seconds: String(cooldown) }) : tr("resendCode")}
              </button>
            </div>
          )}
        </form>
      )}

      {step.kind === "email" && providers.length > 0 && (
        <div className="space-y-3">
          <p className="text-center text-sm text-ink-muted">{tr("or")}</p>
          {providers.includes("google") && (
            <Button asChild variant="secondary" className="w-full">
              <a href={`/api/buyer/v1/auth/google/authorize?next=${encodeURIComponent(next)}`}>{tr("continueWithGoogle")}</a>
            </Button>
          )}
          {providers.includes("apple") && (
            <Button asChild variant="secondary" className="w-full">
              <a href={`/api/buyer/v1/auth/apple/authorize?next=${encodeURIComponent(next)}`}>{tr("continueWithApple")}</a>
            </Button>
          )}
        </div>
      )}
    </div>
  );
}
