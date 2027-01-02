"use client";

import clsx from "clsx";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent, type ReactNode } from "react";
import { BrandIcon } from "@/components/trade/brand-icons";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { accountApi, type PasskeyLoginOptions } from "@/lib/account";
import { useSession } from "@/lib/session";
import { getPasskey, passkeyCancelled, rememberPasskeyHere } from "@/lib/passkey";
import { AuthCard } from "./auth-card";
import { FingerprintIcon } from "./fingerprint-icon";
import { PasswordField } from "./password-field";
import { AgreementDialog, SignupAgreement } from "./signup-agreement";
import { usePasskeySupported } from "./use-passkey-supported";
import { PhoneAuthError, usePhoneAuth, withNext } from "./use-phone-auth";

/** 本机已提示过设密码；只提示一次，不每次登录都打断。 */
const PROMPTED_KEY = "vs.password-prompted";

/** 等指纹 / 面容确认的最长时间：有的浏览器报告支持却一直不返回。 */
const PASSKEY_WAIT_MS = 60_000;

/** 三个入口并排时按文字长短分宽度，不折行。 */
const OTHER_METHOD = "flex-auto whitespace-nowrap border-line-strong! px-3! text-ink! hover:bg-surface-muted!";

type Mode = "password" | "sms";
const MODES: Mode[] = ["password", "sms"];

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
 * 中国站登录（cn-#97）：默认手机号 + 密码，不发短信；短信验证码登录在第二个页签，只发给已注册的手机号。
 * 微信内置浏览器里微信登录放最前；电脑上的微信扫码（wechatWeb，cn-#129）与支付宝登录（cn-#122）在表单下面，没勾选协议时点了弹出同意框（cn-#143）。
 * 指纹 / 面容登录（passkey，cn-#152）只在本机支持时显示，只能登录已有账号，不需要勾选协议。注册在 /login/register，忘记密码在 /login/forgot-password。
 */
export function PhoneLoginForm({ sms, wechat, alipay = false, wechatWeb = false, passkey = false }: { sms: boolean; wechat: boolean; alipay?: boolean; wechatWeb?: boolean; passkey?: boolean }) {
  const t = useTranslations("account.phoneAuth");
  const params = useSearchParams();
  const auth = usePhoneAuth();
  const { next, busy, challenge } = auth;
  const [mode, setMode] = useState<Mode>("password");
  const [phone, setPhone] = useState("");
  const [password, setPassword] = useState("");
  const [challengeId, setChallengeId] = useState<string>();
  const [code, setCode] = useState("");
  const [agreed, setAgreed] = useState(false);
  /** 没勾选协议就点了微信 / 支付宝：要去的授权地址，弹窗打开着。 */
  const [asking, setAsking] = useState<string>();
  const reauth = params.get("reauth") === "1";
  const passkeyHere = usePasskeySupported(passkey) === true;
  const [passkeyNotDone, setPasskeyNotDone] = useState(false);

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
    dropPasskey();
    return auth.run(async (challengeToken) => {
      await accountApi.passwordLogin(phone.trim(), password, challengeToken);
      setSubmitted(true);
      auth.signedIn();
      leave();
    });
  };

  const sendCode = () => {
    dropPasskey();
    return auth.run(async (challengeToken) => {
      const r = await accountApi.sendPhoneOtp(phone.trim(), challengeToken);
      setChallengeId(r.challengeId);
      setCode("");
      auth.setCooldown(r.cooldownSeconds ?? 60);
    });
  };

  const signInWithCode = (e: FormEvent) => {
    e.preventDefault();
    if (!challengeId) return;
    dropPasskey();
    return auth.run(async (challengeToken) => {
      await accountApi.verifyPhoneOtp({ challengeId, phone: phone.trim(), code, challengeToken });
      setSubmitted(true);
      auth.signedIn();
      const status = reauth ? undefined : await accountApi.passwordStatus().catch(() => undefined);
      const offer = status?.available && !status.passwordSet && promptOnce();
      leave(offer ? `/account/password?next=${encodeURIComponent(next)}` : next);
    });
  };

  /** 等系统确认指纹 / 面容时不锁住别的登录方式：改用其他方式、离开页面或 60 秒没响应就取消。 */
  const waiting = useRef<AbortController>(undefined);
  const dropPasskey = () => {
    const w = waiting.current;
    waiting.current = undefined;
    w?.abort();
    setPasskeyNotDone(false);
  };
  useEffect(() => () => waiting.current?.abort(), []);

  const signInWithPasskey = async () => {
    dropPasskey();
    const mine = new AbortController();
    waiting.current = mine;
    let options: PasskeyLoginOptions | undefined;
    await auth.run(async () => {
      options = await accountApi.passkeyLoginOptions();
    });
    if (!options || waiting.current !== mine) return;
    const timer = setTimeout(() => mine.abort(), PASSKEY_WAIT_MS);
    let signed: Awaited<ReturnType<typeof getPasskey>>;
    try {
      signed = await getPasskey(options, mine.signal);
    } catch (e) {
      if (waiting.current !== mine) return;
      // 取消、没响应和“本机没有开启过”浏览器不区分，给同一句说明
      if (passkeyCancelled(e)) setPasskeyNotDone(true);
      else await auth.run(() => Promise.reject(e));
      return;
    } finally {
      clearTimeout(timer);
    }
    if (waiting.current !== mine) return;
    await auth.run(async () => {
      await accountApi.passkeyLogin(signed.body);
      if (signed.here) rememberPasskeyHere(signed.body.credentialId);
      setSubmitted(true);
      auth.signedIn();
      leave();
    });
  };

  const switchMode = (to: Mode) => {
    if (to === mode) return;
    auth.clearError();
    challenge.clear();
    // 已发的验证码留着：切过去看一眼再切回来不用重新等短信
    setMode(to);
  };

  const changePhone = (value: string) => {
    setPhone(value);
    // 验证码跟手机号走，换了号码要重新获取
    if (value.trim() !== phone.trim()) {
      setChallengeId(undefined);
      setCode("");
      auth.setCooldown(0);
    }
  };

  const onTabKey = (e: KeyboardEvent) => {
    if (e.key !== "ArrowLeft" && e.key !== "ArrowRight") return;
    e.preventDefault();
    const to = mode === "password" ? "sms" : "password";
    switchMode(to);
    document.getElementById(`login-tab-${to}`)?.focus();
  };

  const alipayResult = params.get("alipay");
  const alipayMessage =
    alipayResult === "error" ? t("alipayFailed") : alipayResult === "cancelled" ? t("alipayCancelled") : undefined;
  const alipayHref = `/api/buyer/v1/auth/alipay/authorize?next=${encodeURIComponent(next)}`;
  const wechatResult = params.get("wechat");
  const wechatMessage =
    wechatResult === "error" ? t("wechatFailed") : wechatResult === "cancelled" ? t("wechatCancelled") : wechatResult === "conflict" ? t("wechatConflict") : undefined;
  const wechatHref = `/api/buyer/v1/auth/wechat/authorize?next=${encodeURIComponent(next)}`;
  const social = [
    wechatWeb && { method: "WECHAT_PAY" as const, label: t("wechat"), short: t("wechatShort"), href: `/api/buyer/v1/auth/wechat/web/authorize?next=${encodeURIComponent(next)}` },
    alipay && { method: "ALIPAY" as const, label: t("alipay"), short: t("alipayShort"), href: alipayHref },
  ].filter((s) => s !== false);

  /** 微信、支付宝入口：已勾选协议是直接跳转的链接，没勾选时点了先问是否同意（cn-#143）。 */
  const authorize = (href: string, label: string, content: ReactNode, look: { variant?: "secondary"; className: string }) =>
    agreed ? (
      <Button key={href} asChild {...look}><a href={href} aria-label={label}>{content}</a></Button>
    ) : (
      <Button key={href} type="button" {...look} aria-label={label} aria-haspopup="dialog" onClick={() => setAsking(href)}>{content}</Button>
    );

  const phoneField = (autoComplete: "username" | "tel") => (
    <TextField label={t("phone")} hideLabel type="tel" inputMode="tel" autoComplete={autoComplete} required value={phone} onChange={(e) => changePhone(e.target.value)} />
  );

  const form =
    mode === "password" ? (
      <form onSubmit={signInWithPassword} className="space-y-4" noValidate>
        {phoneField("username")}
        <PasswordField label={t("password")} hideLabel autoComplete="current-password" value={password} onChange={setPassword} />
        <p className="text-right text-sm"><Link href={withNext("/login/forgot-password", next)} className="text-brand-600 hover:underline">{t("forgot")}</Link></p>
        {challenge.widget}
        <Button type="submit" loading={busy} className="w-full" disabled={!phone.trim() || !password}>{t("signIn")}</Button>
      </form>
    ) : (
      <form onSubmit={signInWithCode} className="space-y-4" noValidate>
        {phoneField("tel")}
        <TextField
          label={t("code")}
          hideLabel
          inputMode="numeric"
          autoComplete="one-time-code"
          maxLength={6}
          required
          value={code}
          onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))}
          className="pr-32"
          trailing={
            <button
              type="button"
              className="h-11 cursor-pointer px-3 text-sm font-medium text-brand-600 disabled:cursor-not-allowed disabled:text-ink-muted"
              disabled={!phone.trim() || busy || auth.cooldown > 0}
              onClick={sendCode}
            >
              {auth.cooldown > 0 ? t("resendIn", { seconds: String(auth.cooldown) }) : challengeId ? t("resend") : t("getCode")}
            </button>
          }
        />
        {challengeId && <p role="status" className="text-sm text-ink-muted">{t.rich("codeSent", { strong: () => <strong>{phone.trim()}</strong> })}</p>}
        {challenge.widget}
        <Button type="submit" loading={busy} className="w-full" disabled={!challengeId || code.length !== 6}>{t("signIn")}</Button>
      </form>
    );

  return (
    <AuthCard
      title={t("signInTitle")}
      aside={<><span>{t("noAccount")}</span><Link href={withNext("/login/register", next)} className="font-medium text-brand-600 hover:underline">{t("goToRegister")}</Link></>}
    >
      {reauth && <p role="status" className="vs-box p-3 text-sm">{t("reauth")}</p>}
      {params.get("revoked") === "1" && <p role="status" className="vs-box p-3 text-sm">{t("deviceSignedOut")}</p>}
      {wechatMessage && !auth.error && (
        <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">{wechatMessage}</p>
      )}
      {alipayMessage && !auth.error && (
        <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">{alipayMessage}</p>
      )}
      <PhoneAuthError error={auth.error} next={next} />
      {passkeyNotDone && <p role="status" className="vs-box p-3 text-sm">{t("passkeyNotDone")}</p>}

      {wechat && (
        <div className="space-y-3">
          {authorize(wechatHref, t("wechat"), t("wechat"), { className: "w-full" })}
          <SignupAgreement checked={agreed} onChange={setAgreed} />
          <Divider>{t("or")}</Divider>
        </div>
      )}

      {sms ? (
        <>
          <div role="tablist" aria-label={t("signInMethods")} className="flex border-b border-line" onKeyDown={onTabKey}>
            {MODES.map((m) => (
              <button
                key={m}
                type="button"
                role="tab"
                id={`login-tab-${m}`}
                aria-selected={mode === m}
                aria-controls="login-panel"
                tabIndex={mode === m ? 0 : -1}
                onClick={() => switchMode(m)}
                className={clsx(
                  "-mb-px min-h-11 flex-1 cursor-pointer border-b-[3px] text-base transition-colors duration-150",
                  mode === m ? "border-brand-600 font-semibold text-brand-600" : "border-transparent text-ink-muted hover:text-ink",
                )}
              >
                {m === "password" ? t("tabPassword") : t("tabSms")}
              </button>
            ))}
          </div>
          <div role="tabpanel" id="login-panel" aria-labelledby={`login-tab-${mode}`}>{form}</div>
        </>
      ) : (
        form
      )}

      {(social.length > 0 || passkeyHere) && (
        <div className="space-y-4">
          <Divider>{t("otherMethods")}</Divider>
          <div className="flex gap-3">
            {social.map((s) =>
              authorize(s.href, s.label, <><BrandIcon method={s.method} size={24} />{s.short}</>, {
                variant: "secondary",
                className: OTHER_METHOD,
              }),
            )}
            {passkeyHere && (
              <Button type="button" variant="secondary" className={OTHER_METHOD} aria-label={t("passkey")} disabled={busy} onClick={signInWithPasskey}>
                <FingerprintIcon />{t("passkeyShort")}
              </Button>
            )}
          </div>
          {!wechat && social.length > 0 && <SignupAgreement checked={agreed} onChange={setAgreed} />}
        </div>
      )}

      {asking && (
        <AgreementDialog
          href={asking}
          onCancel={() => setAsking(undefined)}
          onAgree={() => {
            setAgreed(true);
            setAsking(undefined);
          }}
        />
      )}
    </AuthCard>
  );
}

function Divider({ children }: { children: ReactNode }) {
  return (
    <div className="flex items-center gap-3 text-sm text-ink-muted">
      <span aria-hidden="true" className="h-px flex-1 bg-line" />
      {children}
      <span aria-hidden="true" className="h-px flex-1 bg-line" />
    </div>
  );
}
