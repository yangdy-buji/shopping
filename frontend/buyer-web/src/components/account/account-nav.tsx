"use client";

import { useRouter } from "next/navigation";
import { InboxBadge } from "@/components/account/inbox-badge";
import { accountApi } from "@/lib/account";
import { useSession } from "@/lib/session";
import { useTranslations } from "next-intl";

/** 页头账号入口：未登录显示 Sign in，登录后显示消息（未读角标）、名字与登出。 */
export function AccountNav() {
  const t = useTranslations("account.accountNav");
  const state = useSession();
  const router = useRouter();
  if (state.status !== "authenticated") {
    return (
      <a href="/login" className="text-sm text-ink-muted hover:text-ink">{t("signIn")}</a>
    );
  }
  return (
    <div className="flex items-center gap-4 text-sm">
      <InboxBadge />
      <a href="/account" className="text-ink hover:underline">{t("hi", { displayName: state.session.displayName })}
      </a>
      <button className="text-ink-muted hover:text-ink" onClick={() => accountApi.logout().finally(() => { router.push("/"); router.refresh(); })}>{t("signOut")}</button>
    </div>
  );
}
