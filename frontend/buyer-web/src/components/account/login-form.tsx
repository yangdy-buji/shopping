"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { useRouter, useSearchParams } from "next/navigation";
import { useEffect, useState, type FormEvent } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { accountApi, safeNext } from "@/lib/account";
import type { LoginMethod } from "@/lib/site";
import { collectionNoticeHref } from "@/lib/legal";
import { useSiteCountry } from "@/components/site/site-params";
import { notifySessionChanged, useSession } from "@/lib/session";
import { notifyCartChanged } from "@/lib/trade";
import { useTranslations } from "next-intl";

type Channel = "email" | "phone";

type Step = { kind: "email" } | { kind: "code"; challengeId: string; channel: Channel; address: string } | { kind: "bind"; challengeId: string; maskedEmail: string };

const US_METHODS: LoginMethod[] = ["email-otp", "google", "apple"];

/**
 * 邮箱或手机号验证码一步登录或注册（用户、商家与权限）；Google / Apple 按钮按后端已启用的方式显示。
 * 社交账号与已有邮箱账号相同时，回调带 social=bind，在这里输入发到该邮箱的验证码完成绑定。
 *
 * methods 是站点登录方式（site/settings 的 loginMethods，cn-#27）：中国站开放密码登录（cn-#97），
 * 登录与注册用 PhoneLoginForm / RegisterForm，这里只剩微信首次登录绑定手机号；
 * 邮箱与手机号都开时可以切换，未列出的方式不显示（接口同样拒绝）。
 *
 * 微信（cn-#28）：站点开了 wechat 且在微信内置浏览器里（inWechat，服务端按 UA 判断）显示“微信登录”，跳公众号网页授权；
 * 首次微信登录回到 /login?wechat=bind，这里用手机号验证码完成绑定（绑定令牌在服务端会话里）。
 */
export function LoginForm({ methods = US_METHODS, inWechat = false }: { methods?: LoginMethod[]; inWechat?: boolean }) {
  const country = useSiteCountry();
  const params = useSearchParams();
  const wechatBind = params.get("wechat") === "bind" && methods.includes("wechat");
  const emailOn = methods.includes("email-otp") && !wechatBind;
  const phoneOn = methods.includes("phone-otp") || wechatBind;
  const tg = useTranslations("common");
  const tr = useTranslations("account.loginForm");
  const router = useRouter();
  const next = safeNext(params.get("next"));
  const [step, setStep] = useState<Step>(() =>
    params.get("social") === "bind" && params.get("challengeId")
      ? { kind: "bind", challengeId: params.get("challengeId")!, maskedEmail: params.get("email") ?? tr("yourEmailFallback") }
      : { kind: "email" },
  );
  const [channel, setChannel] = useState<Channel>(phoneOn && !emailOn ? "phone" : "email");
  const [email, setEmail] = useState("");
  const [phone, setPhone] = useState("");
  const [code, setCode] = useState("");
  const [marketing, setMarketing] = useState(false);
  // 中国站注册须勾选协议并确认年满十四周岁（cn-#63）：未勾选不能收码，勾选结果随校验请求带给后端（后端记录同意并拒绝未勾选的新注册）
  const agreementRequired = country === "CN";
  const [agreed, setAgreed] = useState(false);
  const agreement = agreementRequired ? { agreementAccepted: agreed } : {};
  const [error, setError] = useState<string | undefined>(() =>
    params.get("social") === "error"
      ? tr("socialSignInFailed")
      : params.get("wechat") === "error"
        ? tr("wechatSignInFailed")
        : undefined,
  );
  const [busy, setBusy] = useState(false);
  /** 重发验证码成功的确认（输入框清空、倒计时重置之外的明确反馈）。 */
  const [notice, setNotice] = useState<string | undefined>();
  const [cooldown, setCooldown] = useState(0);
  const [providers, setProviders] = useState<string[]>([]);
  // 风控要求人机验证时（一次性邮箱、频率过高）先完成挑战再重试（设计变更 iteration-4 #300）
  const challenge = useChallenge();

  // 已登录的买家打开登录页（书签、后退）直接回目标页，不显示“请登录”（功能验证 #399）；
  // 为敏感操作重新登录（reauth）时留在这里，否则会和要求重新登录的页面来回跳
  const reauth = params.get("reauth") === "1";
  const session = useSession();
  useEffect(() => {
    if (session.status === "authenticated" && step.kind === "email" && !reauth) router.replace(next);
  }, [session.status, step.kind, reauth, next, router]);

  useEffect(() => {
    accountApi.providers().then((r) => setProviders(r.providers ?? [])).catch(() => setProviders([]));
  }, []);

  useEffect(() => {
    if (cooldown <= 0) return;
    const t = setTimeout(() => setCooldown((c) => c - 1), 1000);
    return () => clearTimeout(t);
  }, [cooldown]);

  // 后端已配好的社交登录，且站点登录方式里列出（中国站不显示 Google / Apple）
  const shownProviders = providers.filter((p) => methods.includes(p as LoginMethod));

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError(undefined);
    setNotice(undefined);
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
      const address = channel === "phone" ? phone.trim() : email;
      const r = channel === "phone"
        ? await (wechatBind ? accountApi.sendWechatBindOtp : accountApi.sendPhoneOtp)(address, challenge.token)
        : await accountApi.sendOtp(address, challenge.token);
      challenge.reset();
      if (step.kind === "code") setNotice(tr("newCodeSent", { address }));
      setStep({ kind: "code", challengeId: r.challengeId!, channel, address });
      setCode("");
      setCooldown(r.cooldownSeconds ?? 60);
    });
  }

  function verify(e: FormEvent) {
    e.preventDefault();
    return run(async () => {
      if (step.kind === "code" && step.channel === "phone" && wechatBind) {
        await accountApi.wechatBindPhone({
          phone: step.address,
          challengeId: step.challengeId,
          code,
          challengeToken: challenge.token,
          ...agreement,
        });
      } else if (step.kind === "code" && step.channel === "phone") {
        await accountApi.verifyPhoneOtp({
          challengeId: step.challengeId,
          phone: step.address,
          code,
          challengeToken: challenge.token,
          ...agreement,
        });
      } else if (step.kind === "code") {
        await accountApi.verifyOtp({
          challengeId: step.challengeId,
          email: step.address,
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
      {reauth && (
        <p role="status" className="vs-box p-3 text-sm">{tr("forYourSecurityPleaseSign")}</p>
      )}
      {params.get("revoked") === "1" && (
        <p role="status" className="vs-box p-3 text-sm">{tr("thatDeviceHasBeenSigned")}</p>
      )}
      {wechatBind && (
        <p role="status" className="vs-box p-3 text-sm">{tr("wechatBindPhone")}</p>
      )}
      {notice && !error && (
        <p role="status" className="vs-box p-3 text-sm">{notice}</p>
      )}
      {error && (
        <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">
          {error}
        </p>
      )}

      {step.kind === "email" && (
        <form onSubmit={sendCode} className="space-y-4" noValidate>
          {channel === "phone" ? (
            <TextField label={tr("phone")} type="tel" inputMode="tel" autoComplete="tel" required value={phone} onChange={(e) => setPhone(e.target.value)} />
          ) : (
            <TextField label={tr("email")} type="email" autoComplete="email" required value={email} onChange={(e) => setEmail(e.target.value)} />
          )}
          {challenge.widget}
          <Button type="submit" loading={busy} className="w-full" disabled={!(channel === "phone" ? phone.trim() : email) || (challenge.required && !challenge.token) || (agreementRequired && !agreed)}>{tr("continue")}</Button>
          {emailOn && phoneOn && (
            <button type="button" className="text-sm underline" onClick={() => setChannel(channel === "phone" ? "email" : "phone")}>
              {channel === "phone" ? tr("useEmailInstead") : tr("usePhoneInstead")}
            </button>
          )}
          {agreementRequired ? (
            <label className="flex items-start gap-2 text-xs text-ink-muted">
              <input type="checkbox" checked={agreed} onChange={(e) => setAgreed(e.target.checked)} className="mt-0.5" data-testid="signup-agreement" />
              <span>{tr.rich("agreeTermsAndAge", { link: (chunks) => <a href="/policies/terms" className="underline">{chunks}</a>, link2: (chunks) => <a href="/policies/privacy" className="underline">{chunks}</a> })}</span>
            </label>
          ) : (
          <p className="text-xs text-ink-muted">{tr.rich("byContinuingYouAgreeTo", { link: (chunks) => <a href="/policies/terms" className="underline">{chunks}</a>, link2: (chunks) => <a href="/policies/privacy" className="underline">{chunks}</a>, link3: (chunks) => <a href={collectionNoticeHref(country)} className="underline">{chunks}</a> })}</p>
          )}
        </form>
      )}

      {(step.kind === "code" || step.kind === "bind") && (
        <form onSubmit={verify} className="space-y-4" noValidate>
          <p className="text-sm">{tr("weSentA6Digit")}<strong>{step.kind === "code" ? step.address : step.maskedEmail}</strong>{tr("itExpiresIn10Minutes")}</p>
          <TextField
            label={tr("verificationCode")}
            inputMode="numeric"
            autoComplete="one-time-code"
            maxLength={6}
            required
            value={code}
            onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))}
          />
          {step.kind === "code" && step.channel === "email" && (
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
              <button type="button" className="underline" onClick={() => {
                // 换邮箱 / 手机号时清掉上一步的错误与提示（验收：错误横幅残留在邮箱页）
                setError(undefined);
                setNotice(undefined);
                setStep({ kind: "email" });
              }}>{step.channel === "phone" ? tr("useADifferentPhone") : tr("useADifferentEmail")}</button>
              <button type="button" className="underline disabled:no-underline disabled:opacity-60" disabled={cooldown > 0 || busy} onClick={() => sendCode()}>
                {cooldown > 0 ? tr("resendIn", { seconds: String(cooldown) }) : tr("resendCode")}
              </button>
            </div>
          )}
        </form>
      )}

      {step.kind === "email" && !wechatBind && inWechat && methods.includes("wechat") && (
        agreementRequired && !agreed ? (
          <Button className="w-full" disabled>{tr("continueWithWechat")}</Button>
        ) : (
          <Button asChild className="w-full">
            <a href={`/api/buyer/v1/auth/wechat/authorize?next=${encodeURIComponent(next)}`}>{tr("continueWithWechat")}</a>
          </Button>
        )
      )}

      {step.kind === "email" && !wechatBind && shownProviders.length > 0 && (
        <div className="space-y-3">
          <p className="text-center text-sm text-ink-muted">{tr("or")}</p>
          {shownProviders.includes("google") && (
            <Button asChild variant="secondary" className="w-full">
              <a href={`/api/buyer/v1/auth/google/authorize?next=${encodeURIComponent(next)}`}>{tr("continueWithGoogle")}</a>
            </Button>
          )}
          {shownProviders.includes("apple") && (
            <Button asChild variant="secondary" className="w-full">
              <a href={`/api/buyer/v1/auth/apple/authorize?next=${encodeURIComponent(next)}`}>{tr("continueWithApple")}</a>
            </Button>
          )}
        </div>
      )}
    </div>
  );
}
