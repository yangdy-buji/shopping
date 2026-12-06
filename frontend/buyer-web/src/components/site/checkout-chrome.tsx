"use client";

import { usePathname } from "next/navigation";
import type { ReactNode } from "react";
import { hiddenOn } from "./mobile-tab-bar";

/**
 * 结算与支付页的精简页头（走查 2026-12-06，iteration-5 #809）：付款流程里不显示公告条、搜索框、配送邮编与类目导航，
 * 只留标志、“Secure checkout” 与账户 / 购物车入口，减少跳出（主流做法）。判定与手机标签栏同一个 hiddenOn。
 */
export function HideOnCheckout({ children }: { children: ReactNode }) {
  return hiddenOn(usePathname()) ? null : <>{children}</>;
}

export function OnlyOnCheckout({ children }: { children: ReactNode }) {
  return hiddenOn(usePathname()) ? <>{children}</> : null;
}
