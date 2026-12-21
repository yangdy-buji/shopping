import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { getSiteSettings, type LegalIdentity } from "./site";

/**
 * 法律与政策页面（设计变更 iteration-4 #140）：2026-11-02 用户决定“先上线，正式上线前再 review”，取代决定 #3 的草稿隐藏。
 * - 开关 site.legal-pages 迁移 V202612217201 起默认打开；运营关闭时页面 404、页脚不链接。
 * - 正文参照主流美国电商法律文件的结构与通行条款，用自己的措辞写成；事实与实现同源（POLICY_FACTS 与配置）。
 * - 运营主体、联系邮箱与地址来自运行时设置（sys_config site.legal.*），页面不写死；待用户 review 的条款见 docs/legal/review-checklist.md。
 */
export const LEGAL_DRAFT = false;
/**
 * 页面显示的 “Last updated”（修改任何政策正文时同步更新）。修改 Terms of Use 时同时把 sys_config site.legal.terms-version
 * 改为同一日期（yyyy-MM-dd）：注册与下单由后端按该版本记录买家接受的条款（review 跟进 D #204）。
 */
export const LEGAL_LAST_UPDATED = "December 20, 2026";

/** 页脚法律链接；文案在 lib.legal.links.{key}。 */
export const LEGAL_LINKS = [
  { href: "/policies/returns", key: "returns" },
  { href: "/policies/shipping", key: "shipping" },
  { href: "/policies/privacy", key: "privacy" },
  { href: "/policies/notice-at-collection", key: "noticeAtCollection" },
  { href: "/policies/terms", key: "terms" },
  { href: "/policies/accessibility", key: "accessibility" },
  { href: "/policies/intellectual-property", key: "intellectualProperty" },
  { href: "/contact", key: "contact" },
] as const;

/**
 * 政策页面引用的业务事实——必须与实现的配置一致（设计变更 iteration-4 #83）：
 * 退货窗口 aftersale.return-window-days（30）、质量问题 aftersale.quality-window-days（90）、节日延长 aftersale.holiday-extension、
 * 寄回期限 aftersale_timeout_config WAIT_BUYER_RETURN 43200 分钟（30 天）、冷静期 trade.cancel.cooling-period 与发货设置 cooling_minutes（30 分钟）、
 * FTC 无承诺发货上限 30 天、隐私请求答复期限 45 天；FTC 延迟通知回复窗口 fulfillment.ftc.reply-window（3 天）、
 * 新日期不超过原承诺 30 天时未回复视为同意（DelayService，DEEMED）；签收后 48 小时可报未收到（售后 INR）；
 * 拒收 / 无法投递退回到仓：退商品与税、原运费不退（售后 RTS 系统单）。
 * 运费金额、面单费与首扫即退阈值由运营配置，页面不写死数值（以结算页 / 申请页为准）。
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
  delayReplyDays: 3,
  delayDeemedMaxDays: 30,
  notReceivedWaitHours: 48,
} as const;

/** 美国专有的法律页（CCPA 收集说明、无障碍声明）：中国站不链接、页面 404（中国站 C5-2b，cn-#51；§5.13 中国站政策走 CMS 中文版）。 */
const US_ONLY_LEGAL = new Set<string>(["noticeAtCollection", "accessibility"]);

/** 本站页脚的法律链接：中国站去掉美国专有页。 */
export function legalLinksFor(country: string): (typeof LEGAL_LINKS)[number][] {
  return country === "CN" ? LEGAL_LINKS.filter((l) => !US_ONLY_LEGAL.has(l.key)) : [...LEGAL_LINKS];
}

/** “个人信息收集说明”的去处：美国站是 CCPA 收集说明页，中国站没有该页，指向隐私政策。 */
export function collectionNoticeHref(country: string): string {
  return country === "CN" ? "/policies/privacy" : "/policies/notice-at-collection";
}

/** 政策页与公告条引用的事实：退货天数取站点设置（与售后资格判定同源），其余沿用 POLICY_FACTS。 */
export function policyFactsFor(site: { returnWindowDays: number }): Record<keyof typeof POLICY_FACTS, string | number> {
  return { ...POLICY_FACTS, returnWindowDays: site.returnWindowDays };
}

/** 美国专有页在中国站 404。 */
export async function requireUsOnlyLegalPage(): Promise<void> {
  const s = await getSiteSettings();
  if (s.site.country === "CN") notFound();
}

/** 页面级开关：关闭时 404；打开时返回页面引用的运营主体与联系方式。 */
export async function requireLegalPages(): Promise<LegalIdentity> {
  const s = await getSiteSettings();
  if (!s.legalPages) notFound();
  return s.legal;
}

/** 已上线：可被搜索引擎收录（不再 noindex）。 */
export function legalMetadata(title: string, description: string): Metadata {
  return { title, description };
}
