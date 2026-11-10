"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { accountApi, type SocialIdentity } from "@/lib/account";
import { useTranslations } from "next-intl";

const LABEL: Record<string, string> = { GOOGLE: "Google", APPLE: "Apple" };

/**
 * 已绑定的 Google、Apple 登录与解绑（买家端 #19；变更 iteration-5 #333）：解绑后仍可用邮箱验证码登录，并发安全提醒邮件。没有绑定时不显示。
 */
export function SocialIdentities() {
  const tg = useTranslations("common");
  const t = useTranslations("account.socialIdentities");
  const [items, setItems] = useState<SocialIdentity[]>([]);
  const [busy, setBusy] = useState<string>();
  const [error, setError] = useState<string>();

  useEffect(() => {
    let alive = true;
    accountApi.socialIdentities().then(
      (list) => alive && setItems(Array.isArray(list) ? list : []),
      () => undefined,
    );
    return () => {
      alive = false;
    };
  }, []);

  if (items.length === 0 && !error) return null;

  async function unbind(provider: string) {
    setBusy(provider);
    setError(undefined);
    try {
      await accountApi.unbindSocial(provider);
      setItems((list) => list.filter((i) => i.provider !== provider));
    } catch (e) {
      setError(errorMessage(e, tg("genericError")));
    } finally {
      setBusy(undefined);
    }
  }

  return (
    <div className="space-y-2">
      <p className="text-sm">{t("youCanStillSignIn")}</p>
      <ul className="space-y-1">
        {items.map((i) => (
          <li key={i.provider} className="flex items-center gap-3">
            <span>{t("signIn", { value: LABEL[i.provider ?? ""] ?? i.provider })}</span>
            <Button disabled={busy === i.provider} onClick={() => void unbind(i.provider ?? "")}>{t("remove")}</Button>
          </li>
        ))}
      </ul>
      {error && <p role="alert">{error}</p>}
    </div>
  );
}
