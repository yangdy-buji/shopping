"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useState } from "react";
import { badgeText, inboxApi } from "@/lib/inbox";
import { useSession } from "@/lib/session";
import { useTranslations } from "next-intl";

/** 结算与支付页不显示标签栏：不把买家带离付款流程，也不挡住付款按钮。 */
export function hiddenOn(pathname: string | null): boolean {
  return !!pathname && (pathname.startsWith("/checkout") || pathname.startsWith("/pay"));
}

const ICON_PATHS: Record<string, string[]> = {
  "/": ["M4 11l8-7 8 7", "M6 10v9h12v-9"],
  "/c": ["M4 5h7v7H4z", "M13 5h7v7h-7z", "M4 14h7v6H4z", "M13 14h7v6h-7z"],
  "/cart": ["M3 4h2l2.5 11h10L20 7H6.5", "M9 19.5h.01", "M17 19.5h.01"],
  "/account": ["M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8z", "M4 21c1-4 4.5-6 8-6s7 2 8 6"],
};

function TabIcon({ href }: { href: string }) {
  return (
    <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false">
      {(ICON_PATHS[href] ?? []).map((d) => (
        <path key={d} d={d} />
      ))}
    </svg>
  );
}

/**
 * 手机底部标签栏（买家端“全局规范”：首页、类目、购物车、我的；未读角标在“我的”，#23；变更 iteration-5 #334）。
 * 桌面不显示（顶栏已有同样的入口）。登录后才取未读数。
 */
export function MobileTabBar() {
  const tr = useTranslations("site.mobileTabBar");
  const pathname = usePathname();
  const session = useSession();
  const signedIn = session.status === "authenticated";
  const [unread, setUnread] = useState(0);

  useEffect(() => {
    if (!signedIn) return;
    let alive = true;
    inboxApi
      .unreadCount()
      .then((r) => alive && setUnread(Number(r.unread ?? 0)))
      .catch(() => undefined);
    return () => {
      alive = false;
    };
  }, [pathname, signedIn]);

  if (hiddenOn(pathname)) return null;
  const text = signedIn ? badgeText(unread) : undefined;
  const tabs = [
    { href: "/", label: tr("home"), active: pathname === "/" },
    { href: "/c", label: tr("categories"), active: pathname === "/c" || !!pathname?.startsWith("/c/") },
    { href: "/cart", label: tr("cart"), active: !!pathname?.startsWith("/cart") },
    { href: "/account", label: tr("account"), active: !!pathname?.startsWith("/account") },
  ];
  return (
    <nav
      aria-label={tr("main")}
      className="fixed inset-x-0 bottom-0 z-30 grid grid-cols-4 border-t border-line bg-surface md:hidden"
    >
      {tabs.map((t) => (
        <Link
          key={t.href}
          href={t.href}
          aria-current={t.active ? "page" : undefined}
          className={`relative flex min-h-14 flex-col items-center justify-center gap-0.5 pb-[env(safe-area-inset-bottom)] text-xs hover:no-underline ${t.active ? "font-bold text-brand-700" : "font-medium text-ink-muted"}`}
        >
          {/* 图标 + 文字（走查 2026-12-06：纯文字标签栏不像导航，也不好点） */}
          <TabIcon href={t.href} />
          {t.label}
          {t.href === "/account" && text && (
            <span className="absolute left-1/2 top-1 ml-2 rounded-full bg-accent px-1.5 text-[11px] font-bold text-ink" aria-label={`${text} unread messages`}>
              {text}
            </span>
          )}
        </Link>
      ))}
    </nav>
  );
}
