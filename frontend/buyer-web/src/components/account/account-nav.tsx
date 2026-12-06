"use client";

import Link from "next/link";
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

const MENU_ITEM = "flex min-h-11 items-center rounded-[var(--radius-control)] px-3 text-[15px] font-medium text-ink hover:bg-brand-50 hover:text-brand-700 hover:no-underline";

/**
 * 页头账号入口：未登录显示 Sign in；登录后是“Hi, 名字”，悬停或键盘聚焦时展开账户菜单（订单、账户、消息、登出）。
 * 走查 2026-12-06：此前消息、名字、登出平铺在页头，挤占搜索框，而且没有订单入口；主流做法是收进账户菜单。
 * 菜单只用 CSS 展开（group-hover / focus-within）：点名字仍去账户页，触屏设备不依赖悬停；手机上只留图标，入口在底部标签栏“我的”。
 */
export function AccountNav() {
  const t = useTranslations("account.accountNav");
  const state = useSession();
  const router = useRouter();
  if (state.status !== "authenticated") {
    return (
      <a href="/login" className="flex min-h-11 min-w-11 items-center justify-center gap-1.5 rounded-full px-2.5 text-[15px] font-semibold text-ink hover:bg-surface hover:text-brand-700 sm:px-3">
        <PersonIcon />
        <span className="sr-only sm:not-sr-only">{t("signIn")}</span>
      </a>
    );
  }
  const signOut = () =>
    accountApi.logout().finally(() => {
      notifySessionChanged();
      notifyCartChanged();
      router.push("/");
      router.refresh();
    });
  return (
    <div className="group relative">
      <a
        href="/account"
        className="flex min-h-11 min-w-11 items-center justify-center gap-1.5 rounded-full px-2.5 text-[15px] font-semibold text-ink hover:bg-surface hover:text-brand-700 hover:no-underline md:px-3"
      >
        <PersonIcon />
        <span className="max-md:sr-only md:block md:max-w-[11rem] md:truncate">{t("hi", { displayName: state.session.displayName })}</span>
      </a>
      {/* pt-2 让菜单与入口之间没有空隙，鼠标移过去不会收起 */}
      <div className="invisible absolute right-0 top-full z-40 hidden w-60 pt-2 opacity-0 transition-opacity duration-150 group-focus-within:visible group-focus-within:opacity-100 group-hover:visible group-hover:opacity-100 md:block">
        <ul className="vs-card flex flex-col p-2 shadow-lg" data-testid="account-menu">
          <li>
            <Link href="/orders" className={MENU_ITEM}>{t("yourOrders")}</Link>
          </li>
          <li>
            <Link href="/account" className={MENU_ITEM}>{t("yourAccount")}</Link>
          </li>
          <li>
            <Link href="/account/favorites" className={MENU_ITEM}>{t("savedItems")}</Link>
          </li>
          <li className={MENU_ITEM}>
            <InboxBadge />
          </li>
          <li className="mt-1 border-t border-line pt-1">
            <button type="button" className={`${MENU_ITEM} w-full text-ink-muted`} onClick={signOut}>{t("signOut")}</button>
          </li>
        </ul>
      </div>
    </div>
  );
}
