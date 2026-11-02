import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { getSiteSettings } from "./site";

/**
 * 法律与政策页面（用户决定 #3）：按设计与实际实现起草，Draft — pending legal review。
 * - 开关 site.legal-pages 默认关闭：关闭时页面 404、页脚不链接；
 * - 草稿期间页面一律 noindex，并在页面顶部显著标注草稿；律师审阅、替换正文后把 LEGAL_DRAFT 改为 false，再由运营开启开关。
 * - 正文中不确定的法律措辞用 <LegalReview> 标注为 [LEGAL REVIEW]。
 */
export const LEGAL_DRAFT = true;
export const LEGAL_DRAFT_LABEL = "Draft — pending legal review";
/** 草稿版本（页面显示的 “Last updated”）。 */
export const LEGAL_DRAFT_DATE = "December 2026 (draft)";

export const LEGAL_LINKS = [
  { href: "/policies/returns", label: "Returns & Refunds" },
  { href: "/policies/shipping", label: "Shipping Policy" },
  { href: "/policies/privacy", label: "Privacy Policy" },
  { href: "/policies/notice-at-collection", label: "Notice at Collection" },
  { href: "/policies/terms", label: "Terms of Use" },
  { href: "/policies/accessibility", label: "Accessibility" },
  { href: "/contact", label: "Contact Us" },
] as const;

/**
 * 政策页面引用的业务事实——必须与实现的配置一致（设计变更 iteration-4 #83）：
 * 退货窗口 aftersale.return-window-days（30）、质量问题 aftersale.quality-window-days（90）、节日延长 aftersale.holiday-extension、
 * 寄回期限 aftersale_timeout_config WAIT_BUYER_RETURN 43200 分钟（30 天）、冷静期 trade.cancel.cooling-period 与发货设置 cooling_minutes（30 分钟）、
 * FTC 无承诺发货上限 30 天、隐私请求答复期限 45 天。运费金额、面单费与首扫即退阈值由运营配置，页面不写死数值（以结算页 / 申请页为准）。
 */
export const POLICY_FACTS = {
  returnWindowDays: 30,
  qualityWindowDays: 90,
  holidayOrderMonths: "November or December",
  holidayReturnBy: "January 31 of the following year",
  shipBackDays: 30,
  inspectionBusinessDays: "1–3",
  coolingOffMinutes: 30,
  noPromiseShipDays: 30,
  privacyResponseDays: 45,
  addressChangesPerOrder: 2,
} as const;

/** 页面级开关：关闭时 404。 */
export async function requireLegalPages(): Promise<void> {
  const s = await getSiteSettings();
  if (!s.legalPages) notFound();
}

/** 草稿期间不被搜索引擎收录。 */
export function legalMetadata(title: string, description: string): Metadata {
  return { title, description, robots: LEGAL_DRAFT ? { index: false, follow: false } : undefined };
}
