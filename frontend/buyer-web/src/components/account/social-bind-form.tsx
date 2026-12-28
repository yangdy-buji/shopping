"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";
import { useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { accountApi } from "@/lib/account";
import { AuthCard } from "./auth-card";
import { PasswordField } from "./password-field";
import { AgreementDialog, SignupAgreement } from "./signup-agreement";
import { SmsCodeField } from "./sms-code-field";
import { PhoneAuthError, usePhoneAuth, withNext } from "./use-phone-auth";

/** 各渠道的绑定接口与说明；其余文案、步骤相同。 */
const PROVIDERS = {
  alipay: { bind: accountApi.alipayBindPhone, why: "alipayBindWhy", passwordWhy: "alipayBindPasswordWhy" },
  wechat: { bind: accountApi.wechatBindPhone, why: "wechatBindWhy", passwordWhy: "wechatBindPasswordWhy" },
} as const;

/**
 * 支付宝、微信首次登录绑定手机号（中国站 cn-#122、cn-#129，/login?alipay=bind、/login?wechat=bind）：短信验证码（没有账号的同时注册），或已有账号用登录密码确认、不发短信。
 * 绑定令牌在服务端会话里，过期后回登录页重来。
 */
export function SocialBindForm({ provider }: { provider: keyof typeof PROVIDERS }) {
  const channel = PROVIDERS[provider];
  const t = useTranslations("account.phoneAuth");
  const auth = usePhoneAuth();
  const { next, busy, challenge } = auth;
  const [mode, setMode] = useState<"sms" | "password">("sms");
  const [phone, setPhone] = useState("");
  const [password, setPassword] = useState("");
  const [challengeId, setChallengeId] = useState<string>();
  const [code, setCode] = useState("");
  const [agreed, setAgreed] = useState(false);
  const [asking, setAsking] = useState(false);

  const sendCode = () =>
    auth.run(async () => {
      const r = await accountApi.sendWechatBindOtp(phone.trim(), challenge.token);
      challenge.clear();
      setChallengeId(r.challengeId);
      setCode("");
      auth.setCooldown(r.cooldownSeconds ?? 60);
    });

  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (mode === "sms" && !challengeId) return agreed ? sendCode() : setAsking(true);
    return auth.run(async () => {
      const proof = mode === "password" ? { password } : { challengeId, code, agreementAccepted: agreed };
      await channel.bind({ phone: phone.trim(), ...proof, challengeToken: challenge.token });
      auth.signedIn();
      auth.leave();
    });
  };

  const switchMode = (to: "sms" | "password") => {
    auth.clearError();
    challenge.clear();
    setChallengeId(undefined);
    setCode("");
    setMode(to);
  };

  const ready = mode === "password" ? !!phone.trim() && !!password : challengeId ? code.length === 6 : !!phone.trim();
  return (
    <AuthCard title={t("socialBindTitle")}>
      <p role="status" className="vs-box p-3 text-sm">{t(mode === "sms" ? channel.why : channel.passwordWhy)}</p>
      <PhoneAuthError error={auth.error} next={next} />
      <form onSubmit={submit} className="space-y-4" noValidate>
        {mode === "sms" && challengeId ? (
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
          <TextField label={t("phone")} hideLabel type="tel" inputMode="tel" autoComplete="tel" required value={phone} onChange={(e) => setPhone(e.target.value)} />
        )}
        {mode === "password" && <PasswordField label={t("password")} hideLabel autoComplete="current-password" value={password} onChange={setPassword} />}
        {mode === "sms" && !challengeId && <SignupAgreement checked={agreed} onChange={setAgreed} />}
        {challenge.widget}
        <Button type="submit" loading={busy} className="w-full" disabled={!ready || auth.challengePending}>
          {mode === "sms" && !challengeId ? t("getCode") : t("socialBindSubmit")}
        </Button>
      </form>
      <div className="flex justify-between text-sm">
        <button type="button" className="cursor-pointer text-brand-600 hover:underline" onClick={() => switchMode(mode === "sms" ? "password" : "sms")}>
          {mode === "sms" ? t("socialBindUsePassword") : t("socialBindUseSms")}
        </button>
        <Link href={withNext("/login", next)} className="text-brand-600 hover:underline">{t("backToSignIn")}</Link>
      </div>
      {asking && (
        <AgreementDialog
          onCancel={() => setAsking(false)}
          onAgree={() => {
            setAgreed(true);
            setAsking(false);
            void sendCode();
          }}
        />
      )}
    </AuthCard>
  );
}
