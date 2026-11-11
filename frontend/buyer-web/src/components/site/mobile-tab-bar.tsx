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
          className={`flex min-h-12 items-center justify-center gap-1 text-sm ${t.active ? "font-semibold text-brand-700" : "text-ink"}`}
        >
          {t.label}
          {t.href === "/account" && text && (
            <span className="rounded-full bg-accent px-1.5 text-xs font-bold text-ink" aria-label={`${text} unread messages`}>
              {text}
            </span>
          )}
        </Link>
      ))}
    </nav>
  );
}
