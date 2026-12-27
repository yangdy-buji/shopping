"use client";

import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { useEffect, useState, type FormEvent } from "react";
import { BrandIcon } from "@/components/trade/brand-icons";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { accountApi } from "@/lib/account";
import { useSession } from "@/lib/session";
import { PasswordField } from "./password-field";
import { SignupAgreement } from "./signup-agreement";
import { SmsCodeField } from "./sms-code-field";
import { PhoneAuthError, usePhoneAuth, withNext } from "./use-phone-auth";

/** 本机已提示过设密码；只提示一次，不每次登录都打断。 */
const PROMPTED_KEY = "vs.password-prompted";

/** 微信、支付宝按钮：白底、品牌色描边、大图标；没勾选协议时仍是白底，图标保持原色。 */
const WECHAT_BUTTON = "border-[#07c160]! hover:bg-[#07c160]/5!";
const ALIPAY_BUTTON = "border-[#1677ff]! hover:bg-[#1677ff]/5!";
const SOCIAL_BUTTON = "w-full min-h-12! text-base! text-ink! disabled:border-line-strong! disabled:bg-surface! disabled:text-ink-muted!";

function promptOnce(): boolean {
  try {
    if (localStorage.getItem(PROMPTED_KEY)) return false;
    localStorage.setItem(PROMPTED_KEY, "1");
    return true;
  } catch {
    return false;
  }
}

/**
 * 中国站登录（cn-#97）：默认手机号 + 密码，不发短信；短信验证码登录是次要入口，只发给已注册的手机号。
 * 微信内置浏览器里微信登录放最前；电脑上的微信扫码（wechatWeb，cn-#129）与支付宝登录（cn-#122）在表单下面。注册在 /login/register，忘记密码在 /login/forgot-password。
 */
export function PhoneLoginForm({ sms, wechat, alipay = false, wechatWeb = false }: { sms: boolean; wechat: boolean; alipay?: boolean; wechatWeb?: boolean }) {
  const t = useTranslations("account.phoneAuth");
  const params = useSearchParams();
  const auth = usePhoneAuth();
  const { next, busy, challenge } = auth;
  const [mode, setMode] = useState<"password" | "sms">("password");
  const [phone, setPhone] = useState("");
  const [password, setPassword] = useState("");
  const [challengeId, setChallengeId] = useState<string>();
  const [code, setCode] = useState("");
  const [agreed, setAgreed] = useState(false);
  const reauth = params.get("reauth") === "1";

  // 已登录的买家打开登录页直接回目标页；为敏感操作重新登录（reauth）时留在这里。正在提交时由提交流程自己跳转
  const session = useSession();
  const [submitted, setSubmitted] = useState(false);
  const { leave } = auth;
  useEffect(() => {
    if (session.status === "authenticated" && !reauth && !submitted) leave();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- leave 每次渲染都是新函数，只在会话状态变化时跳转
  }, [session.status, reauth, submitted]);

  const signInWithPassword = (e: FormEvent) => {
    e.preventDefault();
    return auth.run(async () => {
      await accountApi.passwordLogin(phone.trim(), password, challenge.token);
      setSubmitted(true);
      auth.signedIn();
      leave();
    });
  };

  const sendCode = () =>
    auth.run(async () => {
      const r = await accountApi.sendPhoneOtp(phone.trim(), challenge.token);
      challenge.clear();
      setChallengeId(r.challengeId);
      setCode("");
      auth.setCooldown(r.cooldownSeconds ?? 60);
    });

  const signInWithCode = (e: FormEvent) => {
    e.preventDefault();
    if (!challengeId) return sendCode();
    return auth.run(async () => {
      await accountApi.verifyPhoneOtp({ challengeId, phone: phone.trim(), code, challengeToken: challenge.token });
      setSubmitted(true);
      auth.signedIn();
      const status = reauth ? undefined : await accountApi.passwordStatus().catch(() => undefined);
      const offer = status?.available && !status.passwordSet && promptOnce();
      leave(offer ? `/account/password?next=${encodeURIComponent(next)}` : next);
    });
  };

  const switchMode = (to: "password" | "sms") => {
    auth.clearError();
    challenge.clear();
    setChallengeId(undefined);
    setCode("");
    setMode(to);
  };

  const alipayResult = params.get("alipay");
  const alipayMessage =
    alipayResult === "error" ? t("alipayFailed") : alipayResult === "cancelled" ? t("alipayCancelled") : undefined;
  const alipayHref = `/api/buyer/v1/auth/alipay/authorize?next=${encodeURIComponent(next)}`;
  const wechatResult = params.get("wechat");
  const wechatMessage =
    wechatResult === "error" ? t("wechatFailed") : wechatResult === "cancelled" ? t("wechatCancelled") : wechatResult === "conflict" ? t("wechatConflict") : undefined;
  const social = [
    wechatWeb && { method: "WECHAT_PAY" as const, label: t("wechat"), color: WECHAT_BUTTON, href: `/api/buyer/v1/auth/wechat/web/authorize?next=${encodeURIComponent(next)}` },
    alipay && { method: "ALIPAY" as const, label: t("alipay"), color: ALIPAY_BUTTON, href: alipayHref },
  ].filter((s) => s !== false);
  const wechatHref = `/api/buyer/v1/auth/wechat/authorize?next=${encodeURIComponent(next)}`;
  return (
    <div className="mx-auto max-w-sm space-y-6">
      <h1 className="text-2xl font-semibold">{t("signInTitle")}</h1>
      {reauth && <p role="status" className="vs-box p-3 text-sm">{t("reauth")}</p>}
      {params.get("revoked") === "1" && <p role="status" className="vs-box p-3 text-sm">{t("deviceSignedOut")}</p>}
      {wechatMessage && !auth.error && (
        <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">{wechatMessage}</p>
      )}
      {alipayMessage && !auth.error && (
        <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">{alipayMessage}</p>
      )}
      <PhoneAuthError error={auth.error} next={next} />

      {wechat && (
        <div className="space-y-3">
          {agreed ? (
            <Button asChild className="w-full"><a href={wechatHref}>{t("wechat")}</a></Button>
          ) : (
            <Button className="w-full" disabled>{t("wechat")}</Button>
          )}
          <SignupAgreement checked={agreed} onChange={setAgreed} />
          <p className="text-center text-sm text-ink-muted">{t("or")}</p>
        </div>
      )}

      {mode === "password" ? (
        <form onSubmit={signInWithPassword} className="space-y-4" noValidate>
          <TextField label={t("phone")} type="tel" inputMode="tel" autoComplete="username" required value={phone} onChange={(e) => setPhone(e.target.value)} />
          <PasswordField label={t("password")} autoComplete="current-password" value={password} onChange={setPassword} />
          {challenge.widget}
          <Button type="submit" loading={busy} className="w-full" disabled={!phone.trim() || !password || auth.challengePending}>{t("signIn")}</Button>
        </form>
      ) : (
        <form onSubmit={signInWithCode} className="space-y-4" noValidate>
          {challengeId ? (
            <SmsCodeField
              phone={phone.trim()}
              code={code}
              onChange={setCode}
              cooldown={auth.cooldown}
              busy={busy}
              onResend={sendCode}
              onChangePhone={() => switchMode("sms")}
            />
          ) : (
            <TextField label={t("phone")} type="tel" inputMode="tel" autoComplete="tel" required value={phone} onChange={(e) => setPhone(e.target.value)} />
          )}
          {challenge.widget}
          <Button type="submit" loading={busy} className="w-full" disabled={(challengeId ? code.length !== 6 : !phone.trim()) || auth.challengePending}>
            {challengeId ? t("signIn") : t("getCode")}
          </Button>
        </form>
      )}

      <div className="flex justify-between text-sm">
        {sms && (
          <button type="button" className="underline" onClick={() => switchMode(mode === "password" ? "sms" : "password")}>
            {mode === "password" ? t("useSms") : t("usePassword")}
          </button>
        )}
        <Link href={withNext("/login/forgot-password", next)} className="underline">{t("forgot")}</Link>
      </div>
      {social.length > 0 && (
        <div className="space-y-3">
          <p className="text-center text-sm text-ink-muted">{t("or")}</p>
          {social.map((s) => {
            const label = <><BrandIcon method={s.method} size={28} />{s.label}</>;
            const className = `${SOCIAL_BUTTON} ${s.color}`;
            return agreed ? (
              <Button key={s.method} asChild variant="secondary" className={className}><a href={s.href}>{label}</a></Button>
            ) : (
              <Button key={s.method} variant="secondary" className={className} disabled>{label}</Button>
            );
          })}
          {!wechat && <SignupAgreement checked={agreed} onChange={setAgreed} />}
        </div>
      )}
      <p className="border-t border-line pt-4 text-sm">
        {t("noAccount")} <Link href={withNext("/login/register", next)} className="font-medium text-brand-600 underline">{t("goToRegister")}</Link>
      </p>
    </div>
  );
}
