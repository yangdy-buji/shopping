"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useState } from "react";
import { AccountNav } from "@/components/account/account-nav";
import { CART_CHANGED_EVENT, tradeApi } from "@/lib/trade";
import { useTranslations } from "next-intl";

/** 角标数字：超过 99 显示 99+。 */
export function countText(n: number): string | undefined {
  if (!Number.isFinite(n) || n <= 0) return undefined;
  return n > 99 ? "99+" : String(Math.floor(n));
}

/**
 * 页头右侧（VS Mall 改版 #622）：账号入口、收藏、购物车（件数角标，珊瑚底可可棕字）。件数读 /cart/count（游客购物车同样有效），
 * 换页与页内加购（CART_CHANGED_EVENT）时刷新；取不到时不显示角标。
 */
export function HeaderActions({ label }: { label: string }) {
  const t = useTranslations("site.headerActions");
  const pathname = usePathname();
  const [count, setCount] = useState(0);

  useEffect(() => {
    let alive = true;
    const refresh = () => {
      tradeApi
        .cartCount()
        .then((r) => alive && setCount(Number(r?.count ?? 0)))
        .catch(() => undefined);
    };
    refresh();
    // 不换页的加购（列表一键加购、详情页加购）也刷新角标（变更 iteration-5 #690）
    window.addEventListener(CART_CHANGED_EVENT, refresh);
    return () => {
      alive = false;
      window.removeEventListener(CART_CHANGED_EVENT, refresh);
    };
  }, [pathname]);

  const text = countText(count);
  return (
    <nav aria-label={label} className="flex flex-wrap items-center justify-end gap-1">
      <AccountNav />
      <Link
        href="/account/favorites"
        aria-label={t("savedItems")}
        className="flex h-11 w-11 items-center justify-center rounded-full text-ink hover:bg-surface hover:text-brand-700"
      >
        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true" focusable="false">
          <path d="M12 20s-7-4.5-7-10a4 4 0 0 1 7-2.5A4 4 0 0 1 19 10c0 5.5-7 10-7 10z" />
        </svg>
      </Link>
      <Link
        href="/cart"
        aria-label={text ? t("cartWithCount", { count }) : t("cart")}
        data-testid="header-cart"
        className="relative flex h-11 w-11 items-center justify-center rounded-full text-ink hover:bg-surface hover:text-brand-700"
      >
        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinejoin="round" aria-hidden="true" focusable="false">
          <path d="M3 4h2l2.5 11h10L20 7H6.5" />
          <circle cx="9" cy="19.5" r="1.4" />
          <circle cx="17" cy="19.5" r="1.4" />
        </svg>
        {text && (
          <span
            aria-hidden="true"
            data-testid="header-cart-count"
            className="absolute right-0.5 top-1 flex h-[18px] min-w-[18px] items-center justify-center rounded-full bg-accent px-1 text-[11px] font-bold text-ink"
          >
            {text}
          </span>
        )}
      </Link>
    </nav>
  );
}
