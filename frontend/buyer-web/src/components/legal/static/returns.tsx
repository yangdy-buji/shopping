import Link from "next/link";
import type { LegalIdentity } from "@/lib/site";
import { ContactEmail, LegalPage, Section } from "@/components/legal/legal-page";
import { POLICY_FACTS as F } from "@/lib/legal";

/*
 * Returns & Refunds Policy（设计变更 iteration-4 #140、#145；参照主流美国电商退货政策结构，自行措辞）。
 * 必须与实现一致（docs/design-changes/iteration-3.md、aftersale ReturnPolicyEngine、sys_config aftersale.*）：
 * 签收后 30 天（无签收按自动完成起算）、质量问题 90 天、11–12 月下单延至次年 1 月 31 日、政策内自动批准、预付面单或二维码、
 * 买家原因面单费从退款扣（商品包邮退除外）、30 天内寄出、符合条件的在承运商首扫后退款否则到仓后 1–3 个工作日、
 * 低价或运费高于货值免退货、冷静期 30 分钟一键取消、之后申请取消（拦截成功即退）、签收 48 小时后可报未收到。
 * 原运费：未发货整单取消全退，其他情况默认不退、我方原因可追加（售后“运费”）；拒收 / 无法投递退回：退商品与税、原运费不退；
 * 退款按实付（订单级优惠按 RefundCalculator.split 分摊到行）；退主商品未退赠品按赠品原价扣减；丢件由买家选择退款或补发（未选默认退款）。首扫即退的金额与风控条件是内部阈值，页面不公开。
 */
/** 退货政策最新版本（第 2 版，V202612229530，变更 iteration-5 #804：“our warehouse” 改为 “the fulfillment center”）的生效日。 */
export const RETURNS_LAST_UPDATED = "November 29, 2026";

/** 静态正文：政策页的回退内容，也是 CMS 迁移的对比基准（变更 iteration-5 #520）。 */
export function StaticReturns({ legal }: { legal: LegalIdentity }) {
  return (
    <LegalPage
      title="Returns & Refunds"
      lastUpdated={RETURNS_LAST_UPDATED}
      intro={
        <p>
          Most items can be returned within {F.returnWindowDays} days of delivery. Start a return from your{" "}
          <Link className="text-brand-600 underline" href="/orders">
            orders
          </Link>{" "}
          and we will tell you right away whether it is approved and how to send it back.
        </p>
      }
    >
      <Section id="window" title="Return windows">
        <ul className="list-disc space-y-1 pl-6">
          <li>
            <strong>{F.returnWindowDays} days</strong> from delivery for any reason (for example, you changed your mind
            or ordered by mistake). If a package has no delivery scan, the window starts when the order is completed.
            Some products allow a shorter window or are not returnable; this is shown on the product page before you
            buy.
          </li>
          <li>
            <strong>{F.qualityWindowDays} days</strong> from delivery if an item is defective, damaged in shipping, not
            as described, or the wrong or missing item was sent.
          </li>
          <li>
            <strong>Holiday returns:</strong> items bought in {F.holidayOrderMonths} can be returned until{" "}
            {F.holidayReturnBy}, if that is later than the normal window.
          </li>
        </ul>
        <p>Windows end at 11:59 p.m. Pacific Time on the last day.</p>
      </Section>

      <Section id="how" title="How to return an item">
        <ol className="list-decimal space-y-1 pl-6">
          <li>Go to your order, choose &quot;Return or refund&quot;, select the items and a reason. Some reasons ask for a photo.</li>
          <li>
            Requests within the window are approved instantly. Requests outside our standard policy are reviewed by our
            team, who will contact you.
          </li>
          <li>
            Choose a prepaid return label to print, or a QR code to show at the carrier&apos;s location where the carrier
            supports it.
          </li>
          <li>Ship the item within {F.shipBackDays} days of approval. You can follow the return on the return details page.</li>
        </ol>
      </Section>

      <Section id="cost" title="Return shipping cost">
        <p>
          Returns are free when the problem is ours (defective, damaged, not as described, wrong or missing item) and
          when the product page says the item has free returns. For other reasons, the cost of the prepaid label is
          deducted from your refund; the exact amount is shown before you submit the request.
        </p>
        <p>
          If shipping an item back would cost more than the item is worth, or for some low-priced items, we may refund
          you without asking you to send it back.
        </p>
      </Section>

      <Section id="refunds" title="Refunds">
        <ul className="list-disc space-y-1 pl-6">
          <li>Refunds go back to your original payment method, including the sales tax charged on the returned items.</li>
          <li>
            You are refunded what you actually paid for the returned items: order-level discounts and coupons are
            shared across the items they applied to, so the refund for an item reflects its share of the discount.
          </li>
          <li>
            For many returns we issue the refund as soon as the carrier first scans your package. Otherwise, we refund
            within {F.inspectionBusinessDays} business days after the return arrives at the fulfillment center.
          </li>
          <li>
            If the item we receive is not the item we sent, or is missing parts or has damage that was not reported, we
            may reduce the refund and will show you the reason and photos.
          </li>
          <li>
            If you cancel before your order ships, shipping charges are refunded in full. For returns, original shipping
            charges are not refunded unless the return is because of our error (defective, damaged, not as described,
            wrong or missing item), in which case we refund them too; if a refund for our error does not include the original
            shipping, contact support and we will add it.
          </li>
          <li>
            If a free gift came with your purchase and you return the main item, please return the gift too; otherwise
            we deduct the price the gift was valued at in your order from your refund, as shown in the request before you submit it.
          </li>
          <li>
            If you refuse a package or it cannot be delivered and is returned to us, we refund the items and their sales
            tax once it arrives back at the fulfillment center; original shipping charges are not refunded.
          </li>
          <li>Your bank may take a few business days to post the refund.</li>
        </ul>
      </Section>

      <Section id="not-received" title="Missing, damaged or not received">
        <p>
          If tracking shows your package was delivered but you cannot find it, wait {F.notReceivedWaitHours} hours (packages are sometimes
          marked delivered early), then choose &quot;Package not received&quot; on the order. Depending on the
          situation we will refund you, send a replacement, or have our support team contact you. If the carrier
          confirms a package is lost, we let you choose a refund or a replacement; if you do not choose, we refund you.
          If an item arrives
          damaged or with parts missing, request a refund or replacement within {F.qualityWindowDays} days.
        </p>
      </Section>

      <Section id="cancel" title="Cancelling an order">
        <p>
          You can cancel an order instantly, with a full refund, within {F.coolingOffMinutes} minutes after payment.
          After that you can request cancellation from the order page: if the order has not left the fulfillment center we try
          to stop it and refund you as soon as it is stopped; if it has already shipped, you can return it after
          delivery.
        </p>
      </Section>

      <Section id="gifts" title="Gifts">
        <p>
          Returns for gift orders are started by the person who placed the order, and refunds go to the original
          payment method. If you received a gift, please ask the person who sent it to start the return.
        </p>
      </Section>

      <Section id="questions" title="Questions">
        <p>
          If you disagree with a decision on your return, choose &quot;Contact support&quot; on the return details page
          or visit{" "}
          <Link className="text-brand-600 underline" href="/contact">
            Contact Us
          </Link>
          {" "}or email <ContactEmail legal={legal} subject="Return question" />. This policy does not limit any rights you
          have under applicable law, including any longer return or warranty rights in your state.
        </p>
      </Section>
    </LegalPage>
  );
}
