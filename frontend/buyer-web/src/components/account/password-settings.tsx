"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { useEffect, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { accountApi, reauthUrl, safeNext, type PasswordStatus } from "@/lib/account";
import { isPasswordAcceptable } from "@/lib/password";
import { PasswordField } from "./password-field";

/** 设置或修改登录密码（中国站 cn-#90）：修改要给当前密码，不发短信；首次设置要求 15 分钟内登录过。完成后其他设备退出。 */
export function PasswordSettings() {
  const tg = useTranslations("common");
  const t = useTranslations("account.phoneAuth");
  const router = useRouter();
  const nextParam = useSearchParams().get("next");
  const next = nextParam ? safeNext(nextParam) : undefined;
  const [status, setStatus] = useState<PasswordStatus>();
  const [loadError, setLoadError] = useState<unknown>();
  const [current, setCurrent] = useState("");
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const [done, setDone] = useState(false);

  const load = () => accountApi.passwordStatus().then(setStatus).catch(setLoadError);
  useEffect(() => {
    load();
  }, []);

  if (loadError) return <ErrorState error={loadError} onRetry={() => {
    setLoadError(undefined);
    load();
  }} />;
  if (!status) return <PageSkeleton />;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(undefined);
    try {
      await accountApi.setPassword(password, status.passwordSet ? current : undefined);
      if (next) router.replace(next);
      else setDone(true);
    } catch (err) {
      if (err instanceof ApiError && err.code === "AUTH_REAUTH_REQUIRED") {
        router.push(reauthUrl("/account/password"));
        return;
      }
      setError(errorMessage(err, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="mx-auto max-w-sm space-y-6">
      <h1 className="text-2xl font-semibold">{status.passwordSet ? t("changePasswordTitle") : t("setPasswordTitle")}</h1>
      {!status.available ? (
        <p className="text-sm text-ink-muted">{t("passwordUnavailable")}</p>
      ) : done ? (
        <p role="status" className="rounded border border-success-700 p-3 text-success-700">{t("passwordSaved")}</p>
      ) : (
        <form onSubmit={submit} className="space-y-4" noValidate>
          {error && <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">{error}</p>}
          {!status.passwordSet && <p className="text-sm">{t("setPasswordWhy")}</p>}
          {status.passwordSet && (
            <PasswordField label={t("currentPassword")} autoComplete="current-password" value={current} onChange={setCurrent} />
          )}
          <PasswordField label={t("newPassword")} autoComplete="new-password" showRules value={password} onChange={setPassword} />
          <p className="text-sm text-ink-muted">{t("othersSignedOut")}</p>
          <Button type="submit" loading={busy} className="w-full" disabled={!isPasswordAcceptable(password) || (status.passwordSet && !current)}>{t("save")}</Button>
          {status.passwordSet && <p className="text-sm"><Link href="/login/forgot-password?next=%2Faccount" className="underline">{t("forgot")}</Link></p>}
          {next && !status.passwordSet && (
            <button type="button" className="w-full text-center text-sm underline" onClick={() => router.replace(next)}>{t("later")}</button>
          )}
        </form>
      )}
    </div>
  );
}
