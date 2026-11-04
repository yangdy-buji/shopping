import Link from "next/link";
import { ContactEmail, LegalPage, Section } from "@/components/legal/legal-page";
import { legalMetadata, POLICY_FACTS as F, requireLegalPages } from "@/lib/legal";

/*
 * Shipping Policy（设计变更 iteration-4 #140、#145；参照主流美国电商配送政策结构，自行措辞）。
 * 必须与履约配置同源（隐私与合规“配送政策”；docs/design-changes/iteration-2.md #45–#47、iteration-3.md #40、#50）：
 * 运费模板（自营默认：标准按重量；AK / HI / PR 单独费率；军邮 AA / AE / AP、关岛、美属维京群岛不配送；加急不配送非本土），
 * 运输时效表（标准 2–8 个工作日、加急 1–4 个工作日，承运商假日不计），备货默认 2 个工作日、截单时间按仓库，支付后 30 分钟冷静期再打单，
 * FTC：承诺发货日前未发出时发延迟通知（新日期与取消入口），无承诺按 30 天；回复窗口 fulfillment.ftc.reply-window（3 天）；
 * 新日期不超过原承诺 30 天时未回复视为同意，超过 30 天 / 无法给出日期 / 二次及以后延迟须明确同意，否则自动取消退款（DelayService，iteration-3 #50）。
 * 金额由运营配置，页面不写死（以结算页为准）。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata("Shipping Policy", "Where we ship, how long it takes, what it costs and what happens if your order is delayed.");

export default async function ShippingPolicyPage() {
  const legal = await requireLegalPages();
  return (
    <LegalPage
      title="Shipping Policy"
      intro={<p>We ship from our own U.S. warehouses. Your estimated delivery date and shipping cost are shown at checkout before you pay.</p>}
    >
      <Section id="where" title="Where we ship">
        <ul className="list-disc space-y-1 pl-6">
          <li>All 50 states, Washington D.C. and Puerto Rico. Alaska, Hawaii and Puerto Rico have a separate shipping rate.</li>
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
            Each product shows its handling time (usually 2 business days). Orders placed after the warehouse&apos;s
            daily cut-off start processing the next business day.
          </li>
          <li>
            Standard shipping usually takes 2–8 business days in transit and expedited 1–4 business days, depending on
            distance. Business days exclude weekends and U.S. federal holidays.
          </li>
          <li>The delivery estimate at checkout and on your order combines all of these. It is an estimate, not a guarantee.</li>
        </ul>
      </Section>

      <Section id="cost" title="Shipping cost">
        <p>
          Shipping is calculated at checkout from the weight of your items, the shipping speed and the destination,
          and is shown as a separate line with sales tax before you pay. Free-shipping promotions and shipping coupons
          are applied automatically when you qualify. We do not add handling or service fees.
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
          warehouse, up to {F.addressChangesPerOrder} times per order. We show any change in shipping or tax first; if
          the cost would go up, you can cancel for free and order again instead.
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
