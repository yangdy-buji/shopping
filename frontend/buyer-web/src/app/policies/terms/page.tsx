import Link from "next/link";
import { LegalPage, LegalReview, Section } from "@/components/legal/legal-page";
import { legalMetadata, POLICY_FACTS as F, requireLegalPages } from "@/lib/legal";

/*
 * Terms of Use — Draft — pending legal review（用户决定 #3）。
 * 依据实现：邮箱验证码 / 社交登录、结算时计价计税（Stripe Tax，降级时按州基础税率估算并事后补算）、划线价只用核验的 MSRP 或前期价、
 * 付款即下单、冷静期取消、只开放已购评价（评价随后续迭代）、成年人注册（COPPA）。争议解决、责任限制、适用法律须律师起草。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata("Terms of Use", "The terms that apply when you use the Yuanyuan website and buy from us.");

export default async function TermsPage() {
  await requireLegalPages();
  return (
    <LegalPage
      title="Terms of Use"
      intro={
        <p>
          These terms apply when you use our website or place an order with Yuanyuan. By using the site you agree to
          them. <LegalReview>Entity name, effective date and acceptance mechanics (the version accepted is recorded at
          sign-up and checkout).</LegalReview>
        </p>
      }
    >
      <Section id="eligibility" title="Accounts">
        <p>
          You must be at least 18 years old (or the age of majority where you live) to create an account or buy. We
          sign you in with a one-time code sent to your email, or with Google or Apple. Keep access to your email
          secure; you are responsible for activity on your account. We may suspend accounts involved in fraud or abuse.
        </p>
      </Section>

      <Section id="orders" title="Orders, prices and taxes">
        <ul className="list-disc space-y-1 pl-6">
          <li>
            Prices are in U.S. dollars. Sales tax and shipping are calculated at checkout from your shipping address and
            shown before you pay. We do not charge mandatory service or handling fees.
          </li>
          <li>
            A &quot;was&quot; or compare-at price is shown only when it is a verified manufacturer&apos;s suggested
            retail price or a price we actually charged before.
          </li>
          <li>
            Your order is placed when you pay. We may cancel an order and refund you in full, for example if an item
            is out of stock, a price was clearly wrong, or we suspect fraud. <LegalReview>Order acceptance and pricing-error
            language.</LegalReview>
          </li>
          <li>
            If tax cannot be calculated precisely at checkout because our tax service is unavailable, we charge an
            estimate based on your state&apos;s rate and reconcile it afterwards. <LegalReview>Disclosure of estimated tax and
            whether differences are refunded or absorbed.</LegalReview>
          </li>
          <li>Limits per customer may apply and are shown on the product page.</li>
        </ul>
      </Section>

      <Section id="payment" title="Payment">
        <p>
          Payments are processed by Stripe (and PayPal when offered). Card details go directly to the payment processor
          and are not stored by us.
        </p>
      </Section>

      <Section id="cancel-returns" title="Cancellations, shipping and returns">
        <p>
          You can cancel within {F.coolingOffMinutes} minutes after payment for a full refund. Shipping and returns are
          governed by our{" "}
          <Link className="text-brand-600 underline" href="/policies/shipping">
            Shipping Policy
          </Link>{" "}
          and{" "}
          <Link className="text-brand-600 underline" href="/policies/returns">
            Returns & Refunds
          </Link>
          , which are part of these terms.
        </p>
      </Section>

      <Section id="content" title="Reviews and content">
        <p>
          Product reviews are coming soon. When they launch, only customers who bought a product can review it, one
          review per product family. We do not pay for positive
          reviews or remove reviews because they are negative; incentivized reviews are labeled. You may not post
          unlawful, misleading or infringing content. <LegalReview>Review license grant and moderation terms (16 CFR 465).</LegalReview>
        </p>
      </Section>

      <Section id="use" title="Acceptable use">
        <p>
          Do not misuse the site: no scraping that burdens our systems, no attempts to access other accounts, no
          reselling restricted items, no fraudulent orders, returns or chargebacks, and no interference with security
          features.
        </p>
      </Section>

      <Section id="ip" title="Intellectual property">
        <p>
          The site, its design and content are owned by us or our licensors. Product names and brands belong to their
          owners. To report infringement, visit{" "}
          <Link className="text-brand-600 underline" href="/contact">
            Contact Us
          </Link>
          . <LegalReview>DMCA designated agent and notice-and-takedown process.</LegalReview>
        </p>
      </Section>

      <Section id="warranty" title="Warranties and liability">
        <p>
          <LegalReview>Disclaimer of implied warranties (subject to manufacturer warranties shown on the product page and
          Magnuson-Moss requirements) and limitation of liability, drafted by counsel.</LegalReview>
        </p>
      </Section>

      <Section id="disputes" title="Disputes and governing law">
        <p>
          If you have a problem, contact us first — most issues are resolved quickly.{" "}
          <LegalReview>Governing law, venue, any arbitration agreement and class-action waiver, and opt-out procedure.</LegalReview>
        </p>
      </Section>

      <Section id="changes" title="Changes">
        <p>
          We may update these terms. Material changes apply to orders placed after the change, and we will notify
          account holders. <LegalReview>Notification method.</LegalReview>
        </p>
      </Section>
    </LegalPage>
  );
}
