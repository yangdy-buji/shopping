"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";
import { useEffect, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { accountApi, NAME_MAX } from "@/lib/account";
import { isPasswordAcceptable } from "@/lib/password";
import { useSession } from "@/lib/session";
import { AuthCard } from "./auth-card";
import { PasswordField } from "./password-field";
import { AgreementDialog, SignupAgreement } from "./signup-agreement";
import { SmsCodeField } from "./sms-code-field";
import { PhoneAuthError, usePhoneAuth, withNext } from "./use-phone-auth";

/**
 * 中国站注册（cn-#97）：手机号 + 同意协议 → 短信验证码（通过即建账号并登录）→ 设置密码与昵称（可以以后再说）。
 * 已注册的手机号不发短信，提示去登录。
 */
export function RegisterForm() {
  const t = useTranslations("account.phoneAuth");
  const auth = usePhoneAuth();
  const { next, busy, challenge, leave } = auth;
  const [step, setStep] = useState<"phone" | "code" | "profile">("phone");
  const [phone, setPhone] = useState("");
  const [agreed, setAgreed] = useState(false);
  const [asking, setAsking] = useState(false);
  const [challengeId, setChallengeId] = useState("");
  const [code, setCode] = useState("");
  const [password, setPassword] = useState("");
  const [passwordSaved, setPasswordSaved] = useState(false);
  const [nickname, setNickname] = useState("");

  const session = useSession();
  useEffect(() => {
    if (session.status === "authenticated" && step === "phone") leave();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- leave 每次渲染都是新函数，只在会话状态变化时跳转
  }, [session.status, step]);

  const sendCode = () =>
    auth.run(async () => {
      const r = await accountApi.registerSendCode(phone.trim(), challenge.token);
      challenge.clear();
      setChallengeId(r.challengeId!);
      setCode("");
      setStep("code");
      auth.setCooldown(r.cooldownSeconds ?? 60);
    });

  const register = () =>
    auth.run(async () => {
      await accountApi.register({ challengeId, phone: phone.trim(), code, agreementAccepted: agreed, challengeToken: challenge.token });
      setStep("profile");
      auth.signedIn();
    });

  const saveProfile = () =>
    auth.run(async () => {
      if (password && !passwordSaved) {
        await accountApi.setPassword(password);
        // 昵称不合规要改了再提交时，不重复设密码（已有密码后再设须给旧密码）
        setPasswordSaved(true);
      }
      if (nickname.trim()) {
        await accountApi.updateProfile(nickname.trim());
        auth.signedIn();
      }
      leave();
    });

  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (step === "phone") return agreed ? sendCode() : setAsking(true);
    return step === "code" ? register() : saveProfile();
  };

  return (
    <AuthCard
      title={step === "profile" ? t("profileTitle") : t("registerTitle")}
      aside={step !== "profile" && <><span>{t("haveAccount")}</span><Link href={withNext("/login", next)} className="font-medium text-brand-600 hover:underline">{t("goToSignIn")}</Link></>}
    >
      {step === "profile" && <p role="status" className="vs-box p-3 text-sm">{t("registered")}</p>}
      <PhoneAuthError error={auth.error} next={next} />
      <form onSubmit={submit} className="space-y-4" noValidate>
        {step === "phone" && (
          <>
            <TextField label={t("phone")} hideLabel type="tel" inputMode="tel" autoComplete="tel" required value={phone} onChange={(e) => setPhone(e.target.value)} />
            <SignupAgreement checked={agreed} onChange={setAgreed} />
            {challenge.widget}
            <Button type="submit" loading={busy} className="w-full" disabled={!phone.trim() || auth.challengePending}>{t("getCode")}</Button>
          </>
        )}
        {step === "code" && (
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
                setStep("phone");
              }}
            />
            {challenge.widget}
            <Button type="submit" loading={busy} className="w-full" disabled={code.length !== 6 || auth.challengePending}>{t("register")}</Button>
          </>
        )}
        {step === "profile" && (
          <>
            {!passwordSaved && (
              <PasswordField label={t("newPassword")} autoComplete="new-password" showRules required={false} value={password} onChange={setPassword} />
            )}
            <TextField label={t("nickname")} hint={t("nicknameHint")} autoComplete="nickname" maxLength={NAME_MAX} value={nickname} onChange={(e) => setNickname(e.target.value)} />
            <Button
              type="submit"
              loading={busy}
              className="w-full"
              disabled={(!password && !nickname.trim()) || (password !== "" && !isPasswordAcceptable(password))}
            >
              {t("save")}
            </Button>
            <button type="button" className="w-full text-center text-sm underline" onClick={() => leave()}>{t("later")}</button>
          </>
        )}
      </form>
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
