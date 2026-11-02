import Link from "next/link";
import { LegalPage, LegalReview, Section } from "@/components/legal/legal-page";
import { legalMetadata, POLICY_FACTS, requireLegalPages } from "@/lib/legal";

/*
 * Privacy Policy — Draft — pending legal review（用户决定 #3）。
 * 依据：隐私与合规（美国）“政策页面与告知”“系统落地”“留存期限”；实际实现：同意层（必要 / 分析 / 广告）、GPC、
 * privacy_request（45 天）、外部处理方（Stripe、EasyPost、SES、客服工具、AWS 美国区域）。[LEGAL REVIEW] 处须律师确认。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata(
  "Privacy Policy",
  "How Yuanyuan collects, uses, discloses and protects personal information, and the choices you have.",
);

export default async function PrivacyPolicyPage() {
  await requireLegalPages();
  return (
    <LegalPage
      title="Privacy Policy"
      intro={
        <p>
          This Privacy Policy explains how Yuanyuan (&quot;we&quot;, &quot;us&quot;) collects, uses, discloses and
          protects personal information when you visit our website or buy from us, and the choices and rights you
          have. We apply the same privacy choices to all U.S. customers, based on the strictest state requirements
          (including the California Consumer Privacy Act as amended by the CPRA). <LegalReview>Confirm legal entity name and
          scope.</LegalReview>
        </p>
      }
    >
      <Section id="collect" title="Information we collect">
        <p>We collect only what we need to sell, deliver and support your orders:</p>
        <ul className="list-disc space-y-1 pl-6">
          <li>
            <strong>Identifiers and contact details:</strong> your name, email address, phone number and shipping
            address. We sign you in with a one-time code sent to your email (or with Google or Apple if you choose); we
            do not store passwords for customer accounts.
          </li>
          <li>
            <strong>Commercial information:</strong> orders, returns, refunds, coupons you use and support requests.
          </li>
          <li>
            <strong>Payment information:</strong> card details are entered directly into our payment processor&apos;s
            secure form (Stripe). We never see or store your full card number; we keep only a payment reference and
            the card brand and last four digits.
          </li>
          <li>
            <strong>Device and usage information:</strong> IP address, browser type, the device you sign in from and,
            only if you allow analytics cookies, how you use our site.
          </li>
          <li>
            <strong>Approximate location:</strong> derived from your shipping address (to calculate shipping and
            sales tax) and from your IP address (to protect your account). We do not collect precise geolocation.
          </li>
        </ul>
        <p>
          We do not collect Social Security numbers, dates of birth, gender, biometric data or precise geolocation.{" "}
          <LegalReview>Confirm whether any processed data is &quot;sensitive personal information&quot; under CPRA
          (for example, account log-in credentials for social sign-in).</LegalReview>
        </p>
      </Section>

      <Section id="sources" title="Where we get it">
        <p>
          From you (when you create an account, place an order, request a return or contact us), automatically from
          your browser and device, and from service providers that help us run the business, such as our payment
          processor, shipping carriers (tracking and delivery events) and address verification.
        </p>
      </Section>

      <Section id="use" title="How we use it">
        <ul className="list-disc space-y-1 pl-6">
          <li>To process, ship and support your orders, returns and refunds, and to send order and account emails.</li>
          <li>To calculate sales tax and shipping, and to keep financial records required by law.</li>
          <li>To secure accounts and prevent fraud and abuse (for example, new-device alerts and return-abuse checks).</li>
          <li>With your consent, to understand how our site is used and improve it (analytics).</li>
          <li>With your separate consent, to send marketing emails or texts. You can unsubscribe at any time.</li>
          <li>To comply with law and enforce our terms.</li>
        </ul>
      </Section>

      <Section id="disclose" title="How we disclose it">
        <p>
          We disclose personal information to service providers that process it only on our behalf and under contract,
          including: payment processing (Stripe; PayPal when offered), shipping labels and tracking (EasyPost and the
          carriers it connects to), sales tax calculation, email and text delivery, customer support tools, and cloud
          hosting (Amazon Web Services, United States regions). We may also disclose information to comply with law or
          to protect our rights and customers.
        </p>
        <p>
          <strong>We do not sell your personal information.</strong> We do not currently use advertising cookies or
          share personal information for cross-context behavioral advertising. If you allow analytics cookies, we use
          Google Analytics 4 with advertising features and Google signals turned off; the events we send contain
          product IDs, prices, quantities and categories only, never your name, email, phone or address.{" "}
          <LegalReview>Confirm whether consent-based GA4 analytics is a &quot;sale&quot; or &quot;sharing&quot; under
          applicable state laws.</LegalReview>
        </p>
      </Section>

      <Section id="cookies" title="Cookies and Global Privacy Control">
        <p>
          We group cookies into three categories: <strong>strictly necessary</strong> (sign-in, cart, checkout security
          and remembering your cookie choices — always on), <strong>analytics</strong> and <strong>advertising</strong>.
          Analytics and advertising tools are not loaded until you allow them, and they are never loaded on our checkout
          and payment pages. You can change your choice at any time with &quot;Cookie settings&quot; at the bottom of
          every page.
        </p>
        <p>
          If your browser sends a <strong>Global Privacy Control (GPC)</strong> signal, we treat it as a request to opt
          out of the sale and sharing of your personal information for that browser (and for your account if you are
          signed in), keep advertising cookies off, and show that the signal was honored.
        </p>
      </Section>

      <Section id="retention" title="How long we keep it">
        <ul className="list-disc space-y-1 pl-6">
          <li>Orders, payments, refunds and tax records: 7 years (required for accounting and tax).</li>
          <li>Shipping labels and tracking: 2 years. Return photos: 2 years after the return is closed.</li>
          <li>Support conversations: 2 years after the case is closed.</li>
          <li>Marketing consent and withdrawal records: at least 4 years after withdrawal.</li>
          <li>Security and access logs: 1 year. Closed accounts: deleted or de-identified within 30 days, except records we must keep by law.</li>
        </ul>
        <p>
          <LegalReview>Retention periods are proposed values pending legal and accounting confirmation.</LegalReview>
        </p>
      </Section>

      <Section id="rights" title="Your rights and choices">
        <p>Depending on where you live, you may have the right to:</p>
        <ul className="list-disc space-y-1 pl-6">
          <li>Know what personal information we have about you and access a copy (including in a portable format).</li>
          <li>Correct inaccurate personal information.</li>
          <li>Delete personal information, subject to records we must keep by law (for example, tax records).</li>
          <li>Opt out of the sale or sharing of personal information and of targeted advertising.</li>
          <li>Limit the use of sensitive personal information (we do not use it for purposes that require this choice).</li>
          <li>Not be discriminated against for exercising these rights.</li>
        </ul>
        <p>
          To exercise your rights, visit{" "}
          <Link className="text-brand-600 underline" href="/privacy-choices">
            Your Privacy Choices
          </Link>
          . You can opt out without an account. For access, deletion, correction or a copy, sign in so we can verify
          your identity (signing in uses a one-time code sent to your email). We respond within{" "}
          {POLICY_FACTS.privacyResponseDays} days and will tell you if we need more time. You can also email us at{" "}
          <LegalReview>privacy contact email</LegalReview>. <LegalReview>Authorized agent process and the appeal process
          required by some states (for example, Virginia, Colorado and Connecticut).</LegalReview>
        </p>
      </Section>

      <Section id="children" title="Children">
        <p>
          Our site is not directed to children under 13 and you must be an adult to create an account. We do not
          knowingly collect personal information from children; if we learn that we have, we delete it.{" "}
          <LegalReview>Confirm treatment of minors under 16 for sale/sharing.</LegalReview>
        </p>
      </Section>

      <Section id="security" title="Security and where data is stored">
        <p>
          We store production data in the United States and use encrypted connections (HTTPS). Shipping addresses in
          our order-fulfillment records are encrypted at rest, and our support tools show contact details masked by
          default, with access logged. <LegalReview>Field-level encryption of all contact details (account email, address
          book) is planned before launch — confirm wording against the launch state.</LegalReview> No system is perfectly
          secure; if a breach affects you, we will notify you as required by law.
        </p>
      </Section>

      <Section id="changes" title="Changes to this policy">
        <p>
          We review this policy at least every 12 months. If we make material changes, we will update the date above
          and notify account holders. <LegalReview>Notification method (policy-update email is not yet built).</LegalReview>
        </p>
      </Section>

      <Section id="contact" title="Contact us">
        <p>
          Questions about this policy? See{" "}
          <Link className="text-brand-600 underline" href="/contact">
            Contact Us
          </Link>
          . <LegalReview>Company legal name and mailing address.</LegalReview>
        </p>
      </Section>
    </LegalPage>
  );
}
