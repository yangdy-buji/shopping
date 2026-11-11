"use client";

import { useRouter } from "next/navigation";
import { InboxBadge } from "@/components/account/inbox-badge";
import { accountApi } from "@/lib/account";
import { notifySessionChanged, useSession } from "@/lib/session";
import { notifyCartChanged } from "@/lib/trade";
import { useTranslations } from "next-intl";

function PersonIcon() {
  return (
    <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true" focusable="false">
      <circle cx="12" cy="8" r="4" />
      <path d="M4 21c1-4 4.5-6 8-6s7 2 8 6" />
    </svg>
  );
}

/** 页头账号入口：未登录显示 Sign in，登录后显示消息（未读角标）、名字与登出。 */
export function AccountNav() {
  const t = useTranslations("account.accountNav");
  const state = useSession();
  const router = useRouter();
  if (state.status !== "authenticated") {
    return (
      <a href="/login" className="flex min-h-11 items-center gap-1.5 rounded-full px-3 text-[15px] font-semibold text-ink hover:bg-surface hover:text-brand-700">
        <PersonIcon />
        {t("signIn")}
      </a>
    );
  }
  return (
    <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-sm font-medium">
      {/* 手机上消息入口收起（底部标签栏“我的”已有未读角标），名字只留图标，避免页头横向溢出 */}
      <span className="hidden md:inline-flex"><InboxBadge /></span>
      <a href="/account" className="flex min-h-11 items-center gap-1.5 text-ink hover:text-brand-700 hover:underline">
        <PersonIcon />
        <span className="sr-only md:not-sr-only">{t("hi", { displayName: state.session.displayName })}</span>
      </a>
      <button className="min-h-11 text-ink-muted hover:text-ink" onClick={() => accountApi.logout().finally(() => { notifySessionChanged(); notifyCartChanged(); router.push("/"); router.refresh(); })}>{t("signOut")}</button>
    </div>
  );
}
