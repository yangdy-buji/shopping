import Link from "next/link";
import type { LegalIdentity } from "@/lib/site";
import { ContactEmail, LegalPage, Section } from "@/components/legal/legal-page";
import { POLICY_FACTS as F } from "@/lib/legal";

/*
 * Shipping Policy（设计变更 iteration-4 #140、#145；参照主流美国电商配送政策结构，自行措辞）。
 * 必须与履约配置同源（隐私与合规“配送政策”；docs/design-changes/iteration-2.md #45–#47、iteration-3.md #40、#50）：
 * 官网口径（iteration-5 #660–#664、#679，CMS 第 2 版 V202612226603；第 3 版 V202612229530 只改措辞：3PL 发货，不宣称自营仓，决定 A4、#804）：Standard 全美 $5.95、满 $75 免运费（营销 FREE_SHIPPING 活动）、
 * Expedited $14.95；AK / HI / PR 单独费率；军邮 AA / AE / AP、关岛、美属维京群岛不配送；加急只配本土；
 * 1–3 个工作日发出（仓库备货与截单），运输时效 Standard 3–7、Expedited 2–3 个工作日（时效表 V202612226602，承运商假日不计），支付后 30 分钟冷静期再打单，
 * FTC：承诺发货日前未发出时发延迟通知（新日期与取消入口），无承诺按 30 天；回复窗口 fulfillment.ftc.reply-window（3 天）；
 * 新日期不超过原承诺 30 天时未回复视为同意，超过 30 天 / 无法给出日期 / 二次及以后延迟须明确同意，否则自动取消退款（DelayService，iteration-3 #50）。
 * 金额与时效按官网写在正文里：运营改运费模板、包邮门槛或时效表时须同步发布新的政策版本（CMS），结算页金额以实际计算为准。
 */
/** 配送政策最新版本（第 3 版，V202612229530，变更 iteration-5 #804：不再宣称自营仓）的生效日（其余政策页仍用 LEGAL_LAST_UPDATED）。 */
export const SHIPPING_LAST_UPDATED = "November 29, 2026";

/** 静态正文：政策页的回退内容，也是 CMS 迁移的对比基准（变更 iteration-5 #520）。 */
export function StaticShipping({ legal }: { legal: LegalIdentity }) {
  return (
    <LegalPage
      title="Shipping Policy"
      lastUpdated={SHIPPING_LAST_UPDATED}
      intro={<p>We ship from U.S. fulfillment centers to addresses in the United States. Your estimated delivery date and shipping cost are shown at checkout before you pay.</p>}
    >
      <Section id="where" title="Where we ship">
        <ul className="list-disc space-y-1 pl-6">
          <li>All 50 states, Washington D.C. and Puerto Rico. Orders to Alaska, Hawaii and Puerto Rico have a separate shipping rate, shown at checkout.</li>
          <li>
            We currently do not ship to military addresses (APO/FPO/DPO), Guam, the U.S. Virgin Islands, or outside the
            United States. Checkout tells you if an address cannot be delivered to.
          </li>
          <li>Expedited shipping is available only within the contiguous United States.</li>
        </ul>
      </Section>

      <Section id="when" title="Processing and delivery times">
        <ul className="list-disc space-y-1 pl-6">
          <li>
            After you pay, we wait {F.coolingOffMinutes} minutes before preparing your order so you can cancel or
            change the address.
          </li>
          <li>
            Orders ship within 1–3 business days. Orders placed after the fulfillment center&apos;s daily cut-off start processing
            the next business day.
          </li>
          <li>
            Once shipped, Standard shipping takes 3–7 business days and Expedited shipping takes 2–3 business days.
            Business days exclude weekends and U.S. federal holidays.
          </li>
          <li>The delivery estimate at checkout and on your order combines all of these. It is an estimate, not a guarantee.</li>
        </ul>
      </Section>

      <Section id="cost" title="Shipping cost">
        <ul className="list-disc space-y-1 pl-6">
          <li>
            <strong>Standard (3–7 business days):</strong> $5.95, free on orders of $75 or more.
          </li>
          <li>
            <strong>Expedited (2–3 business days):</strong> $14.95.
          </li>
        </ul>
        <p>
          Alaska, Hawaii and Puerto Rico have a separate rate. Shipping is shown as a separate line with sales tax
          before you pay. Free shipping and shipping coupons are applied automatically when you qualify. We do not add
          handling or service fees.
        </p>
      </Section>

      <Section id="tracking" title="Tracking">
        <p>
          You will get an email when your order ships. Tracking is available on your{" "}
          <Link className="text-brand-600 underline" href="/orders">
            order page
          </Link>
          .
        </p>
      </Section>

      <Section id="delays" title="If your order is delayed">
        <p>
          We follow the FTC&apos;s Mail, Internet, or Telephone Order Merchandise Rule. If we cannot ship your order by
          the date we promised (or within {F.noPromiseShipDays} days if no date was given), we will email you before
          that date with a new expected ship date and the option to cancel the delayed items for a full refund. You can
          respond from the link in the email (no sign-in needed) or on your order page by the time stated in the email,
          usually within {F.delayReplyDays} days.
        </p>
        <ul className="list-disc space-y-1 pl-6">
          <li>
            <strong>First delay of up to {F.delayDeemedMaxDays} days:</strong> if you do not respond, we treat your
            silence as agreement to wait until the new date. You can still request cancellation from your order page before it ships.
          </li>
          <li>
            <strong>Longer or repeated delays:</strong> if the new date is more than {F.delayDeemedMaxDays} days after
            the original one, if we cannot give a new date, or if the order is delayed again, we need your express
            agreement. For a repeated delay, we need it by the previous ship date. If you do not agree in time, we cancel
            the delayed items and refund you automatically. If you agree to wait, you can still cancel any time before
            the items ship.
          </li>
          <li>Refunds for cancelled items go back to your original payment method promptly.</li>
        </ul>
      </Section>

      <Section id="address" title="Changing your address">
        <p>
          You can change the shipping address from the order page after payment and before the order leaves the
          fulfillment center, up to {F.addressChangesPerOrder} times per order. We show any change in shipping or tax first; if
          the cost would go up, you can cancel for free and order again instead.
        </p>
      </Section>

      <Section id="returns" title="Returns">
        <p>
          You can return most items within {F.returnWindowDays} days of delivery. See our{" "}
          <Link className="text-brand-600 underline" href="/policies/returns">
            Returns &amp; Refunds policy
          </Link>
          .
        </p>
      </Section>

      <Section id="problems" title="Lost or damaged packages">
        <p>
          See{" "}
          <Link className="text-brand-600 underline" href="/policies/returns#not-received">
            Missing, damaged or not received
          </Link>{" "}
          in our Returns & Refunds policy. Shipping questions? Email <ContactEmail legal={legal} subject="Shipping question" />.
        </p>
      </Section>
    </LegalPage>
  );
}
