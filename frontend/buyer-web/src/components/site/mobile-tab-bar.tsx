"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useState } from "react";
import { badgeText, inboxApi } from "@/lib/inbox";

/** 结算与支付页不显示标签栏：不把买家带离付款流程，也不挡住付款按钮。 */
export function hiddenOn(pathname: string | null): boolean {
  return !!pathname && (pathname.startsWith("/checkout") || pathname.startsWith("/pay"));
}

/**
 * 手机底部标签栏（买家端“全局规范”：首页、类目、购物车、我的；未读角标在“我的”，#23；变更 iteration-5 #334）。
 * 桌面不显示（顶栏已有同样的入口）。未登录时取未读数失败，不显示角标。
 */
export function MobileTabBar() {
  const pathname = usePathname();
  const [unread, setUnread] = useState(0);

  useEffect(() => {
    let alive = true;
    inboxApi
      .unreadCount()
      .then((r) => alive && setUnread(Number(r.unread ?? 0)))
      .catch(() => undefined);
    return () => {
      alive = false;
    };
  }, [pathname]);

  if (hiddenOn(pathname)) return null;
  const text = badgeText(unread);
  const tabs = [
    { href: "/", label: "Home", active: pathname === "/" },
    { href: "/c", label: "Categories", active: !!pathname?.startsWith("/c") },
    { href: "/cart", label: "Cart", active: !!pathname?.startsWith("/cart") },
    { href: "/account", label: "Account", active: !!pathname?.startsWith("/account") },
  ];
  return (
    <nav
      aria-label="Main"
      className="fixed inset-x-0 bottom-0 z-30 grid grid-cols-4 border-t border-line bg-white md:hidden"
    >
      {tabs.map((t) => (
        <Link
          key={t.href}
          href={t.href}
          aria-current={t.active ? "page" : undefined}
          className={`flex min-h-12 items-center justify-center gap-1 text-sm ${t.active ? "font-semibold text-ink" : "text-ink"}`}
        >
          {t.label}
          {t.href === "/account" && text && (
            <span className="rounded-full bg-ink px-1.5 text-xs text-white" aria-label={`${text} unread messages`}>
              {text}
            </span>
          )}
        </Link>
      ))}
    </nav>
  );
}
