"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useTranslations } from "next-intl";
import { useEffect, useState } from "react";
import { useConsent } from "@/components/consent/consent-provider";
import { hiddenOn } from "@/components/site/mobile-tab-bar";
import { Button } from "@/components/ui/button";
import { accountApi } from "@/lib/account";
import { useSession } from "@/lib/session";
import { FingerprintIcon } from "./fingerprint-icon";
import { usePasskeySupported } from "./use-passkey-supported";

/** 本机已经提示过（点了开启或以后再说），不再打扰。 */
export const PASSKEY_PROMPTED_KEY = "vs.passkey-prompted";

/** 登录、设密码、付款、扫码取件时不打断。 */
const QUIET = ["/login", "/pickup", "/account/password", "/account/passkeys"];

function prompted(): boolean {
  try {
    return localStorage.getItem(PASSKEY_PROMPTED_KEY) !== null;
  } catch {
    // 记不住就不提示，免得每次都弹
    return true;
  }
}

function remember() {
  try {
    localStorage.setItem(PASSKEY_PROMPTED_KEY, "1");
  } catch {
    // 记不住时 prompted() 已经不提示
  }
}

/** 登录后提示一次“下次用指纹或面容登录”（cn-#152）。放在根布局：微信、支付宝登录是跳转回来的，不经过登录表单。 */
export function PasskeyPrompt({ enabled }: { enabled: boolean }) {
  const [fresh, setFresh] = useState(false);
  // eslint-disable-next-line react-hooks/set-state-in-effect -- localStorage 只有浏览器有，挂载后才能读
  useEffect(() => setFresh(enabled && !prompted()), [enabled]);
  const supported = usePasskeySupported(fresh);
  return fresh && supported ? <Prompt onDone={() => setFresh(false)} /> : null;
}

function Prompt({ onDone }: { onDone: () => void }) {
  const t = useTranslations("account.passkeyPrompt");
  const pathname = usePathname();
  const signedIn = useSession().status === "authenticated";
  const quiet = hiddenOn(pathname) || QUIET.some((p) => pathname?.startsWith(p));
  // 新买家先处理 Cookie 横幅，处理完再提示，免得被它盖住
  const { asking } = useConsent();
  const ask = signedIn && !quiet && !asking;
  const [offer, setOffer] = useState(false);

  useEffect(() => {
    if (!ask || offer) return;
    let alive = true;
    accountApi.passkeys().then(
      (l) => {
        if (!alive) return;
        if (l.available && (l.items ?? []).length === 0) setOffer(true);
        else if (l.available) {
          remember();
          onDone();
        }
      },
      () => undefined,
    );
    return () => {
      alive = false;
    };
  }, [ask, offer, onDone]);

  const close = () => {
    remember();
    onDone();
  };

  if (!ask || !offer) return null;
  return (
    <section aria-labelledby="passkey-prompt-h" className="vs-card fixed inset-x-4 bottom-20 z-30 space-y-3 p-4 shadow-lg md:inset-x-auto md:right-6 md:bottom-6 md:w-88">
      <div className="flex items-start gap-3">
        <FingerprintIcon size={32} />
        <div className="space-y-1">
          <h2 id="passkey-prompt-h" className="font-semibold">{t("title")}</h2>
          <p className="text-sm text-ink-muted">{t("text")}</p>
        </div>
      </div>
      <div className="flex gap-3">
        <Button type="button" variant="secondary" className="flex-1" onClick={close}>{t("later")}</Button>
        <Button asChild className="flex-1"><Link href="/account/passkeys" onClick={close}>{t("turnOn")}</Link></Button>
      </div>
    </section>
  );
}
