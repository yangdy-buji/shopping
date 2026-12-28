"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";
import { useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { accountApi } from "@/lib/account";
import { isPasswordAcceptable } from "@/lib/password";
import { AuthCard } from "./auth-card";
import { PasswordField } from "./password-field";
import { SmsCodeField } from "./sms-code-field";
import { PhoneAuthError, usePhoneAuth, withNext } from "./use-phone-auth";

/** 忘记密码（中国站 cn-#97）：短信验证码 + 新密码；完成后其他设备退出，本机直接登录。也可用来给没设过密码的账号设密码。 */
export function ForgotPasswordForm() {
  const t = useTranslations("account.phoneAuth");
  const auth = usePhoneAuth();
  const { next, busy, challenge } = auth;
  const [phone, setPhone] = useState("");
  const [challengeId, setChallengeId] = useState<string>();
  const [code, setCode] = useState("");
  const [password, setPassword] = useState("");

  const sendCode = () =>
    auth.run(async () => {
      const r = await accountApi.resetSendCode(phone.trim(), challenge.token);
      challenge.clear();
      setChallengeId(r.challengeId);
      setCode("");
      auth.setCooldown(r.cooldownSeconds ?? 60);
    });

  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (!challengeId) return sendCode();
    return auth.run(async () => {
      await accountApi.resetPassword({ challengeId, phone: phone.trim(), code, newPassword: password });
      auth.signedIn();
      auth.leave();
    });
  };

  return (
    <AuthCard
      title={t("forgotTitle")}
      aside={<Link href={withNext("/login", next)} className="font-medium text-brand-600 hover:underline">{t("backToSignIn")}</Link>}
    >
      <PhoneAuthError error={auth.error} next={next} />
      <form onSubmit={submit} className="space-y-4" noValidate>
        {challengeId ? (
          <>
            <SmsCodeField
              phone={phone.trim()}
              code={code}
              onChange={setCode}
              cooldown={auth.cooldown}
              busy={busy}
              onResend={sendCode}
              onChangePhone={() => {
                auth.clearError();
                setChallengeId(undefined);
              }}
            />
            <PasswordField label={t("newPassword")} autoComplete="new-password" showRules value={password} onChange={setPassword} />
            <p className="text-sm text-ink-muted">{t("othersSignedOut")}</p>
          </>
        ) : (
          <TextField label={t("phone")} hideLabel type="tel" inputMode="tel" autoComplete="tel" required value={phone} onChange={(e) => setPhone(e.target.value)} />
        )}
        {challenge.widget}
        <Button
          type="submit"
          loading={busy}
          className="w-full"
          disabled={(challengeId ? code.length !== 6 || !isPasswordAcceptable(password) : !phone.trim()) || auth.challengePending}
        >
          {challengeId ? t("resetAndSignIn") : t("getCode")}
        </Button>
      </form>
    </AuthCard>
  );
}
