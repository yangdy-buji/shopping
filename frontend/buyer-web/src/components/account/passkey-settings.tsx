"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { useLocale, useTranslations } from "next-intl";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { needsChallenge, useChallenge, useChallengeSiteKey } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { TextField } from "@/components/ui/text-field";
import { accountApi, type PasskeyList, type PasskeyRegistrationOptions } from "@/lib/account";
import { formatDateTime } from "@/lib/format";
import { createPasskey, passkeyCancelled, passkeyExists, passkeysHere, rememberPasskeyHere } from "@/lib/passkey";
import { FingerprintIcon } from "./fingerprint-icon";
import { usePasskeySupported } from "./use-passkey-supported";

/** 短信确认之后要做的事：开启本机，或删除某台设备。 */
type Action = { kind: "add" } | { kind: "remove"; id: string };
type Step =
  | { kind: "list" }
  | { kind: "code"; action: Action; challengeId?: string; masked?: string }
  | { kind: "ready"; options: PasskeyRegistrationOptions };

/**
 * 指纹 / 面容登录的管理页（cn-#152）：开启本机、查看与删除设备。开启和删除前先用短信验证码确认本人，确认后 10 分钟内不再问。
 * 本机已开启的标“本机”、不再显示开启按钮（cn-#171）；账号有设备但认不出本机时（换了浏览器、清过数据），按钮降为次要样式。
 * 创建参数在短信确认后先取好，“用指纹或面容确认”这一下点击直接弹出系统确认（苹果浏览器要求）。
 */
export function PasskeySettings() {
  const tg = useTranslations("common");
  const t = useTranslations("account.passkeys");
  const ta = useTranslations("account.phoneAuth");
  const locale = useLocale();
  const challenge = useChallenge();
  const siteKey = useChallengeSiteKey();
  const supported = usePasskeySupported();
  const [list, setList] = useState<PasskeyList>();
  const [loadError, setLoadError] = useState<unknown>();
  const [step, setStep] = useState<Step>({ kind: "list" });
  const [removing, setRemoving] = useState<string>();
  const [code, setCode] = useState("");
  const [cooldown, setCooldown] = useState(0);
  const [working, setBusy] = useState(false);
  const busy = working || challenge.opening;
  const [error, setError] = useState<string>();
  const [notice, setNotice] = useState<string>();
  /** 系统说本机已开启、但账号有多台分不清是哪一台：这次访问内不再显示开启按钮。 */
  const [onHere, setOnHere] = useState(false);
  const heading = useRef<HTMLHeadingElement>(null);

  const load = () => accountApi.passkeys().then(setList).catch(setLoadError);
  useEffect(() => {
    load();
  }, []);
  useEffect(() => {
    if (cooldown <= 0) return;
    const timer = setTimeout(() => setCooldown((c) => c - 1), 1000);
    return () => clearTimeout(timer);
  }, [cooldown]);

  if (loadError) return <ErrorState error={loadError} onRetry={() => {
    setLoadError(undefined);
    load();
  }} />;
  if (!list) return <PageSkeleton />;

  /** 需要人机验证时直接弹出，通过后自动接着做（cn-#155）。 */
  async function run(work: (challengeToken?: string) => Promise<void>, challengeToken?: string) {
    setBusy(true);
    setError(undefined);
    setNotice(undefined);
    try {
      await work(challengeToken);
      challenge.clear();
    } catch (e) {
      if (challengeToken && needsChallenge(e, siteKey)) {
        challenge.clear();
        setError(ta("challengeFailed"));
      } else if (!challenge.handle(e, (token) => void run(work, token))) {
        challenge.clear();
        setError(errorMessage(e, tg("genericError")));
        if (e instanceof ApiError && e.code === "AUTH_OTP_COOLDOWN") setCooldown(60);
      }
    } finally {
      setBusy(false);
    }
  }

  async function sendCode(action: Action, challengeToken?: string) {
    setStep((s) => (s.kind === "code" ? s : { kind: "code", action }));
    const r = await accountApi.passkeySendCode(challengeToken);
    setCode("");
    setCooldown(r.cooldownSeconds ?? 60);
    setStep({ kind: "code", action, challengeId: r.challengeId, masked: r.maskedPhone });
  }

  async function perform(action: Action) {
    if (action.kind === "add") {
      setStep({ kind: "ready", options: await accountApi.passkeyRegistrationOptions() });
      return;
    }
    await accountApi.removePasskey(action.id);
    backToList();
    setOnHere(false);
    setNotice(t("removed"));
    await load();
  }

  /** 已经确认过短信的直接做，没确认的先发验证码。 */
  const start = (action: Action) =>
    run(async (challengeToken) => {
      try {
        await perform(action);
      } catch (e) {
        if (!(e instanceof ApiError && e.code === "AUTH_PASSKEY_VERIFY_REQUIRED")) throw e;
        await sendCode(action, challengeToken);
      }
    });

  const confirm = (e: FormEvent) => {
    e.preventDefault();
    if (step.kind !== "code" || !step.challengeId) return;
    const { challengeId, action } = step;
    return run(async () => {
      await accountApi.passkeyConfirmCode(challengeId, code);
      await perform(action);
    });
  };

  const create = () => {
    if (step.kind !== "ready") return;
    const { options } = step;
    return run(async () => {
      let made;
      try {
        made = await createPasskey(options);
      } catch (e) {
        if (passkeyCancelled(e)) setNotice(t("cancelled"));
        else if (passkeyExists(e)) {
          const known = options.excludeCredentials ?? [];
          if (known.length === 1) rememberPasskeyHere(known[0]!.id);
          setOnHere(true);
          backToList();
          setNotice(t("alreadyOn"));
        } else setError(t("deviceFailed"));
        return;
      }
      try {
        rememberPasskeyHere((await accountApi.registerPasskey(made)).credentialId);
      } catch (e) {
        // 挑战只能用一次：回到列表重新开始
        backToList();
        throw e;
      }
      backToList();
      setNotice(t("added"));
      await load();
    });
  };

  function backToList() {
    setStep({ kind: "list" });
    setRemoving(undefined);
    setCode("");
    heading.current?.focus();
  }

  const items = list.items ?? [];
  const saved = passkeysHere();
  const isHere = (i: (typeof items)[number]) => !!i.credentialId && saved.includes(i.credentialId);
  const on = items.length > 0 && (onHere || items.some(isHere));
  const full = items.length >= (list.limit ?? 10);
  return (
    <div className="mx-auto max-w-md space-y-6">
      <h1 ref={heading} tabIndex={-1} className="text-2xl font-semibold outline-none">{t("title")}</h1>
      {error && <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">{error}</p>}
      {notice && <p role="status" className="vs-box p-3 text-sm">{notice}</p>}
      {!list.available && <p className="text-sm text-ink-muted">{t("unavailable")}</p>}

      {list.available && step.kind === "list" && (
        <>
          <p className="text-sm leading-6">{t("intro")}</p>
          <p className="text-sm leading-6 text-ink-muted">{t("privacy")}</p>
          {items.length > 0 && (
            <ul className="vs-box divide-y divide-line">
              {items.map((i) => (
                <li key={i.passkeyId} className="space-y-3 p-4">
                  <div className="flex items-center justify-between gap-3">
                    <div>
                      <p className="font-medium">
                        {i.label}
                        {isHere(i) && <span className="ml-2 rounded bg-surface-muted px-2 py-0.5 text-xs font-normal">{t("thisDevice")}</span>}
                      </p>
                      <p className="text-sm text-ink-muted">
                        {i.lastUsedAt ? t("lastUsed", { time: formatDateTime(i.lastUsedAt, locale) }) : t("addedAt", { time: formatDateTime(i.createdAt, locale) })}
                      </p>
                    </div>
                    {removing !== i.passkeyId && (
                      <Button variant="secondary" disabled={busy} aria-label={t("removeDevice", { device: i.label ?? "" })} onClick={() => setRemoving(i.passkeyId)}>{t("remove")}</Button>
                    )}
                  </div>
                  {removing === i.passkeyId && (
                    <div className="space-y-3 text-sm">
                      <p>{t("removeAsk")}</p>
                      <div className="flex gap-3">
                        <Button variant="danger" loading={busy} onClick={() => start({ kind: "remove", id: i.passkeyId! })}>{t("removeConfirm")}</Button>
                        <Button variant="ghost" disabled={busy} onClick={() => setRemoving(undefined)}>{ta("cancel")}</Button>
                      </div>
                    </div>
                  )}
                </li>
              ))}
            </ul>
          )}
          {supported === false && <p className="text-sm">{t("unsupported")}</p>}
          {on && <p className="text-sm text-ink-muted">{t("otherDevices")}</p>}
          {supported && !on && full && <p className="text-sm">{t("full", { limit: String(list.limit ?? 10) })}</p>}
          {supported && !on && !full && items.length > 0 && <p className="text-sm text-ink-muted">{t("notListed")}</p>}
          {supported && !on && !full && (
            <Button className="w-full" variant={items.length > 0 ? "secondary" : "primary"} loading={busy && !removing} disabled={busy} onClick={() => start({ kind: "add" })}>{t("turnOn")}</Button>
          )}
          {challenge.widget}
        </>
      )}

      {step.kind === "code" && (
        <form onSubmit={confirm} className="space-y-4" noValidate>
          <p className="text-sm">
            {step.masked ? t.rich("codeSent", { strong: () => <strong>{step.masked}</strong> }) : t("codeWhy")}
          </p>
          <TextField
            label={ta("code")}
            inputMode="numeric"
            autoComplete="one-time-code"
            maxLength={6}
            required
            value={code}
            onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))}
          />
          <button
            type="button"
            className="min-h-11 text-sm font-medium text-brand-600 disabled:text-ink-muted"
            disabled={busy || cooldown > 0}
            onClick={() => run((challengeToken) => sendCode(step.action, challengeToken))}
          >
            {cooldown > 0 ? ta("resendIn", { seconds: String(cooldown) }) : step.challengeId ? ta("resend") : ta("getCode")}
          </button>
          {challenge.widget}
          <Button type="submit" className="w-full" loading={busy} disabled={!step.challengeId || code.length !== 6}>{t("next")}</Button>
          <Button type="button" variant="ghost" className="w-full" disabled={busy} onClick={backToList}>{ta("cancel")}</Button>
        </form>
      )}

      {step.kind === "ready" && (
        <div className="space-y-4 text-center">
          <div className="flex justify-center"><FingerprintIcon size={56} /></div>
          <p className="text-sm leading-6">{t("readyHint")}</p>
          <Button className="w-full" loading={busy} onClick={create}>{t("useNow")}</Button>
          <Button variant="ghost" className="w-full" disabled={busy} onClick={backToList}>{ta("cancel")}</Button>
        </div>
      )}
    </div>
  );
}
