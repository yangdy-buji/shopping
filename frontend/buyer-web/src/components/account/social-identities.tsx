"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { BrandIcon } from "@/components/trade/brand-icons";
import { Button } from "@/components/ui/button";
import { accountApi, type SocialIdentity } from "@/lib/account";
import { useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";

const LABEL: Record<string, string> = { GOOGLE: "Google", APPLE: "Apple" };
/** 可以在账户页绑定的渠道（中国站 cn-#122、cn-#129）：授权回来的结果（/account?alipay=…、?wechat=…）→ 文案。 */
const LINKABLE = [
  {
    provider: "WECHAT", param: "wechat", icon: "WECHAT_PAY", href: "/api/buyer/v1/auth/wechat/web/link",
    results: { linked: "wechatLinked", cancelled: "alipayCancelled", conflict: "wechatConflict", error: "wechatFailed" },
  },
  {
    provider: "ALIPAY", param: "alipay", icon: "ALIPAY", href: "/api/buyer/v1/auth/alipay/link",
    results: { linked: "alipayLinked", cancelled: "alipayCancelled", conflict: "alipayConflict", error: "alipayFailed" },
  },
] as const;

/**
 * 已绑定的 Google、Apple、微信、支付宝登录与解绑（买家端 #19；变更 iteration-5 #333）：解绑后仍可用邮箱或手机号登录，有邮箱的发安全提醒邮件。
 * alipay、wechat：该渠道登录可用，没绑定时显示绑定入口。没有绑定也不能绑定时不显示。
 */
export function SocialIdentities({ alipay = false, wechat = false }: { alipay?: boolean; wechat?: boolean }) {
  const tg = useTranslations("common");
  const t = useTranslations("account.socialIdentities");
  const params = useSearchParams();
  // 从支付宝、微信回来的提示，再做别的操作后不留着
  const [dismissed, setDismissed] = useState(false);
  const returned = LINKABLE.map((c) => ({ results: c.results, result: params.get(c.param) ?? "" })).find((c) => Object.hasOwn(c.results, c.result));
  const result = returned?.result as keyof (typeof LINKABLE)[number]["results"] | undefined;
  const resultKey = !dismissed && returned && result ? returned.results[result] : undefined;
  const [items, setItems] = useState<SocialIdentity[]>([]);
  const [loaded, setLoaded] = useState(false);
  const [busy, setBusy] = useState<string>();
  const [error, setError] = useState<string>();

  useEffect(() => {
    let alive = true;
    accountApi.socialIdentities().then(
      (list) => {
        if (!alive) return;
        setItems(Array.isArray(list) ? list : []);
        setLoaded(true);
      },
      () => undefined,
    );
    return () => {
      alive = false;
    };
  }, []);

  const channel = (provider?: string) => LINKABLE.find((c) => c.provider === provider);
  const has = (provider: string) => items.some((i) => i.provider === provider);
  const linkable = LINKABLE.filter((c) => (c.provider === "ALIPAY" ? alipay : wechat) && loaded && !has(c.provider));
  if (items.length === 0 && !error && linkable.length === 0 && !resultKey) return null;

  async function unbind(provider: string) {
    setBusy(provider);
    setDismissed(true);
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
      {resultKey && <p role={result === "linked" ? "status" : "alert"} className="text-sm">{t(resultKey)}</p>}
      {items.length > 0 && <p className="text-sm">{t(items.every((i) => channel(i.provider)) ? "youCanStillUsePhone" : "youCanStillSignIn")}</p>}
      <ul className="space-y-1">
        {items.map((i) => {
          const c = channel(i.provider);
          return (
            <li key={i.provider} className="flex items-center gap-3">
              {c && <BrandIcon method={c.icon} size={28} />}
              <span>{t("signIn", { value: c ? t(c.param) : LABEL[i.provider ?? ""] ?? i.provider })}</span>
              <Button disabled={busy === i.provider} onClick={() => void unbind(i.provider ?? "")}>{t("remove")}</Button>
            </li>
          );
        })}
        {linkable.map((c) => (
          <li key={c.provider} className="flex items-center gap-3">
            <BrandIcon method={c.icon} size={28} />
            <span>{t("signIn", { value: t(c.param) })}</span>
            <Button asChild><a href={c.href}>{t("link")}</a></Button>
          </li>
        ))}
      </ul>
      {has("WECHAT") && <p className="text-sm text-ink-muted">{t("wechatRemoveNote")}</p>}
      {error && <p role="alert">{error}</p>}
    </div>
  );
}
