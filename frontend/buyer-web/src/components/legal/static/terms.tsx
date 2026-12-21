import Link from "next/link";
import type { LegalIdentity } from "@/lib/site";
import { ContactEmail, LegalPage, MailingAddress, Section } from "@/components/legal/legal-page";
import { POLICY_FACTS as F } from "@/lib/legal";

/*
 * Terms of Use（设计变更 iteration-4 #140、#143）：参照主流美国电商“使用条件”的结构与通行条款，自行措辞。
 * 依据实现：邮箱验证码 / Google、Apple 登录（无密码）、结算时计价计税（Stripe Tax，降级时按州基础税率估算、事后内部补算，不向买家补收）、
 * 划线价只用核验的 MSRP 或前期价、付款即扣款、冷静期 30 分钟取消、评价随后续迭代、成年人注册（COPPA）、Stripe 卡 / Apple Pay / Google Pay。
 * 争议解决（仲裁、集体诉讼放弃、30 天退出）、责任限制、适用法律为高风险条款，正式上线前由用户 review（docs/legal/review-checklist.md）。
 * 运营主体、邮箱与地址来自 sys_config site.legal.*。
 */
const link = "text-brand-600 underline";

/** 静态正文：政策页的回退内容，也是 CMS 迁移的对比基准（变更 iteration-5 #520）。 */
export function StaticTerms({ legal }: { legal: LegalIdentity }) {
  const e = legal.entityName;
  return (
    <LegalPage
      title="Terms of Use"
      intro={
        <>
          <p>
            Welcome to VS Goods. The VS Goods website and related services (the &quot;Store&quot;) are operated by {e}, a Wyoming limited
            liability company (&quot;{e}&quot;, &quot;we&quot;, &quot;us&quot; or &quot;our&quot;). These Terms of Use (the
            &quot;Terms&quot;) are a legal agreement between you and {e} and apply whenever you visit the Store, create
            an account or place an order.
          </p>
          <p className="rounded border border-line bg-surface-muted px-4 py-3">
            <strong>Please read the &quot;Dispute resolution and arbitration&quot; section carefully.</strong> Except
            for small-claims matters and the other exceptions described there, it requires you and us to resolve
            disputes through final, binding, individual arbitration rather than in court, and it waives the right to a
            jury trial and to take part in a class action. You can opt out of arbitration within 30 days, as explained
            in that section.
          </p>
        </>
      }
    >
      <Section id="agreement" title="Agreeing to these Terms">
        <p>
          By using the Store, signing in, or placing an order, you agree to these Terms and to the policies they refer
          to, which form part of them: our{" "}
          <Link className={link} href="/policies/privacy">
            Privacy Policy
          </Link>
          ,{" "}
          <Link className={link} href="/policies/returns">
            Returns &amp; Refunds
          </Link>{" "}
          policy and{" "}
          <Link className={link} href="/policies/shipping">
            Shipping Policy
          </Link>
          . If you do not agree, please do not use the Store. Terms that are shown on a product page or a promotion
          (for example, a product&apos;s return window or a coupon&apos;s conditions) also apply to that product or
          promotion.
        </p>
      </Section>

      <Section id="eligibility" title="Eligibility and your account">
        <ul className="list-disc space-y-1 pl-6">
          <li>
            You must be at least 18 years old (or the age of majority where you live) to create an account or buy from
            us. The Store is intended for customers in the United States.
          </li>
          <li>
            We sign you in with a one-time code sent to your email address, or with Google or Apple if you choose. We do
            not use passwords for customer accounts, so keep access to your email account secure. You are responsible
            for activity on your account and for keeping your contact and shipping details accurate.
          </li>
          <li>
            Tell us promptly if you believe someone else has accessed your account. We may suspend or close accounts
            involved in fraud, abuse or a violation of these Terms.
          </li>
        </ul>
      </Section>

      <Section id="communications" title="Electronic communications">
        <p>
          When you use the Store or contact us, you communicate with us electronically. You agree that we may provide
          notices, order and shipping updates, receipts and other communications to you by email or on the Store, and
          that these satisfy any legal requirement that such communications be in writing. We send marketing messages
          only if you separately agree to receive them, and you can unsubscribe at any time.
        </p>
      </Section>

      <Section id="products" title="Product information">
        <p>
          We work to describe and picture products accurately, but colors may look different on your screen and some
          product information is supplied by brands and manufacturers. If an item you receive is not as described, your
          remedy is to return it under our{" "}
          <Link className={link} href="/policies/returns">
            Returns &amp; Refunds
          </Link>{" "}
          policy, which gives you {F.qualityWindowDays} days from delivery for items that are defective, damaged or
          not as described. Product availability can change at any time, and per-customer quantity limits may apply as
          shown on the product page.
        </p>
      </Section>

      <Section id="pricing" title="Prices, promotions and pricing errors">
        <ul className="list-disc space-y-1 pl-6">
          <li>
            Prices are in U.S. dollars. Sales tax and shipping are calculated from your shipping address and shown as
            separate lines at checkout before you pay. We do not charge mandatory service, convenience or handling fees.
          </li>
          <li>
            A &quot;was&quot;, &quot;list&quot; or compare-at price is shown only when it is a verified
            manufacturer&apos;s suggested retail price or a price at which we actually offered the item before.
          </li>
          <li>
            Coupons and promotions are subject to the conditions shown with them, cannot be exchanged for cash, and may
            be adjusted on a return as described in our Returns &amp; Refunds policy.
          </li>
          <li>
            Despite our efforts, a small number of items may be mispriced. If the correct price is higher than the price
            you paid, we will either contact you before shipping to ask whether you want the item at the correct price,
            or cancel the order and give you a full refund. We will never charge you more than the total you approved at
            checkout without your consent.
          </li>
        </ul>
      </Section>

      <Section id="orders" title="Orders and payment">
        <ul className="list-disc space-y-1 pl-6">
          <li>
            Your order is placed when you complete payment at checkout, and we charge your payment method at that time.
            You will receive an email confirming your order. We may decline or cancel an order, in whole or in part,
            before it ships (for example, if an item is unavailable, a price or description was clearly wrong, or we
            suspect fraud or a violation of these Terms); if we do, we refund the amount charged for the cancelled items
            in full.
          </li>
          <li>
            Payments are processed by Stripe and PayPal. We accept the cards, wallets (such as Apple Pay and Google Pay)
            and PayPal options shown at checkout. Card details are entered directly into Stripe&apos;s secure form, and
            PayPal payments are approved on PayPal; we do not store your card details or PayPal credentials. By paying,
            you confirm that you are authorized to use the payment method.
          </li>
          <li>
            Sales tax is calculated by our tax service. If that service is temporarily unavailable, we charge an estimate
            based on your state&apos;s rate; we will not charge you any additional tax after your order is placed.
          </li>
        </ul>
      </Section>

      <Section id="cancel-returns" title="Cancellations, shipping, title and returns">
        <p>
          You can cancel an order within {F.coolingOffMinutes} minutes after payment for a full refund, and request
          cancellation after that as described in our Returns &amp; Refunds policy. Delivery estimates, shipping
          destinations and what happens if an order is delayed are described in our{" "}
          <Link className={link} href="/policies/shipping">
            Shipping Policy
          </Link>
          . Title to and risk of loss for physical items pass to you when the item is delivered to your shipping
          address; if a package is lost or damaged in transit, we will refund or replace it as described in our
          Returns &amp; Refunds policy.
        </p>
      </Section>

      <Section id="content" title="Reviews and other content you submit">
        <p>
          Only customers who bought a product can review it. We do not pay for positive reviews, and we do not remove or
          suppress reviews because they are negative; any review written in exchange for an incentive is labeled. If you submit reviews, questions, photos or other content, you
          confirm that it is yours to share, accurate to your experience and lawful, and you grant {e} a non-exclusive,
          royalty-free, worldwide license to use, reproduce, display and adapt it in connection with the Store. We may
          remove content that is unlawful, infringing, abusive, off-topic or that contains personal information.
        </p>
      </Section>

      <Section id="use" title="Acceptable use">
        <p>When using the Store, you agree not to:</p>
        <ul className="list-disc space-y-1 pl-6">
          <li>break the law or infringe anyone&apos;s rights;</li>
          <li>access another person&apos;s account, or probe, scan or test the security of our systems without permission;</li>
          <li>use bots, scrapers or other automated means that burden the Store or bypass its limits;</li>
          <li>place fraudulent orders, make false return or non-delivery claims, or file chargebacks in bad faith;</li>
          <li>buy items for resale where the product page prohibits it, or circumvent per-customer limits; or</li>
          <li>upload malware or interfere with the Store&apos;s operation or security features.</li>
        </ul>
      </Section>

      <Section id="ip" title="Intellectual property and copyright complaints">
        <p>
          The Store, including its design, text, graphics, logos and software, is owned by {e} or its licensors and is
          protected by intellectual property laws. We grant you a limited, revocable, non-transferable license to use
          the Store for personal shopping. Product names and brands belong to their respective owners.
        </p>
        <p>
          If you believe content on the Store infringes your copyright, send a notice under the Digital Millennium
          Copyright Act to our copyright agent <MailingAddress legal={legal} subject="Copyright notice" />. Include:
          your contact information; a description of the copyrighted work; the address of the page where the material
          appears; a statement that you have a good-faith belief the use is not authorized by the owner, its agent or
          the law; a statement, under penalty of perjury, that the information in your notice is accurate and that you
          are the owner or authorized to act for the owner; and your physical or electronic signature. We may remove
          the material and, where appropriate, terminate repeat infringers. For other intellectual property concerns,
          contact us at the same address. You can also use our{" "}
          <Link className="text-brand-600 underline" href="/report?kind=COPYRIGHT">
            online notice form
          </Link>
          ; see our{" "}
          <Link className="text-brand-600 underline" href="/policies/intellectual-property">
            Intellectual Property Policy
          </Link>{" "}
          for how notices and counter-notices are handled.
        </p>
      </Section>

      <Section id="warranty" title="Warranties and disclaimers">
        <p>
          Many products come with a manufacturer&apos;s warranty; where a written warranty applies, its terms are
          shown on or linked from the product page before you buy. Except for those warranties, any express warranty
          we give in writing, and rights you have under applicable law that cannot be waived, the Store and all
          products and services are provided &quot;as is&quot; and &quot;as available.&quot;{" "}
          <strong>
            To the fullest extent permitted by law, {e} disclaims all other warranties, express or implied, including
            implied warranties of merchantability, fitness for a particular purpose and non-infringement, and does not
            promise that the Store will be uninterrupted or error-free.
          </strong>{" "}
          Some states do not allow the exclusion of implied warranties, so some of these exclusions may not apply to
          you.
        </p>
      </Section>

      <Section id="liability" title="Limitation of liability">
        <p>
          <strong>
            To the fullest extent permitted by law, {e} and its affiliates, officers, employees and suppliers will not
            be liable for any indirect, incidental, special, consequential or punitive damages, or for lost profits,
            data or goodwill, arising out of or related to the Store or these Terms, even if we were told such damages
            were possible. Our total liability for any claim arising out of or related to the Store, a product or these
            Terms is limited to the greater of (a) the amount you paid us for the product or order giving rise to the
            claim, or (b) US $100.
          </strong>{" "}
          These limits do not apply to liability for death or personal injury caused by our negligence, for fraud, or
          to any liability that cannot be limited under applicable law. Some states do not allow these limitations, so
          they may not apply to you.
        </p>
      </Section>

      <Section id="indemnity" title="Indemnity">
        <p>
          To the extent permitted by law, you agree to defend and indemnify {e} against third-party claims, losses and
          reasonable costs (including attorneys&apos; fees) that arise from your fraudulent use of the Store, your
          content, or your knowing violation of these Terms or of the law.
        </p>
      </Section>

      <Section id="disputes" title="Dispute resolution and arbitration">
        <h3 className="font-semibold">Talk to us first</h3>
        <p>
          Most concerns can be resolved quickly through support. Before starting arbitration or a small-claims case,
          you or we must first send a written notice of the dispute that describes the claim and the relief sought, and
          give the other side 60 days to try to resolve it informally. Send your notice{" "}
          <MailingAddress legal={legal} subject="Notice of dispute" />, including your name, the email address on your
          account and any order number. We will send any notice to the email address on your account.
        </p>
        <h3 className="font-semibold">Agreement to arbitrate</h3>
        <p>
          You and {e} agree that any dispute, claim or controversy arising out of or relating to these Terms, the Store,
          or any product or service sold through it (a &quot;Dispute&quot;) will be resolved by binding individual
          arbitration instead of in court, except that (a) either party may bring an individual claim in small-claims
          court if it qualifies, and (b) either party may seek an injunction in court to stop infringement or misuse of
          intellectual property. The Federal Arbitration Act governs the interpretation and enforcement of this
          agreement. The arbitrator decides all issues, except that a court decides questions about whether the class
          action waiver below is enforceable and whether a Dispute falls within the small-claims or intellectual
          property exceptions.
        </p>
        <h3 className="font-semibold">How arbitration works</h3>
        <p>
          The arbitration will be administered by the American Arbitration Association (AAA) under its Consumer
          Arbitration Rules, available at adr.org. Fees are allocated as those rules provide for consumer disputes, and
          we will reimburse your filing fee for any claim of US $10,000 or less unless the arbitrator finds the claim
          frivolous. The arbitration may be conducted on written submissions, by video or by phone, or in person in the
          county where you live. The arbitrator may award the same individual relief a court could, including
          attorneys&apos; fees where the law allows, but only in favor of the individual party seeking relief and only
          to the extent needed for that party&apos;s individual claim. If 25 or more similar Disputes are filed by or
          with the help of the same law firm or coordinated group, they may be administered in batches under the
          AAA&apos;s mass-arbitration procedures, and the statute of limitations is paused for claims awaiting a batch.
        </p>
        <h3 className="font-semibold">Class action and jury trial waiver</h3>
        <p>
          <strong>
            You and {e} each agree to bring Disputes only in an individual capacity, and not as a plaintiff or class
            member in any purported class, collective, consolidated or representative proceeding. You and {e} each
            waive the right to a jury trial.
          </strong>{" "}
          If this class action waiver is found unenforceable for a particular claim, that claim (and only that claim)
          will proceed in court, and will be stayed until any arbitrable claims are decided. Likewise, any request for
          public injunctive relief (relief whose main purpose is to benefit the general public rather than you
          individually) will be decided by a court, not an arbitrator, and will be stayed until any arbitrable claims
          are decided.
        </p>
        <h3 className="font-semibold">Your right to opt out</h3>
        <p>
          You can reject this agreement to arbitrate by emailing <ContactEmail legal={legal} subject="Arbitration opt-out" />{" "}
          within 30 days after you first accept these Terms, with your name, the email address on your account and a
          clear statement that you want to opt out of arbitration. Opting out does not affect any other part of these
          Terms or any earlier arbitration agreement with us.
        </p>
        <h3 className="font-semibold">Changes to this section</h3>
        <p>
          If we change this section, we will post the change at least 30 days before it takes effect, and the change
          will not apply to a Dispute of which we already had notice.
        </p>
      </Section>

      <Section id="law" title="Governing law and venue">
        <p>
          These Terms are governed by the Federal Arbitration Act, applicable federal law and, to the extent not
          preempted, the laws of the state in which you reside, without regard to conflict-of-law rules. For any
          Dispute that is not arbitrated, you and we agree to the jurisdiction of the state and federal courts in the
          county in which you reside.
        </p>
      </Section>

      <Section id="termination" title="Suspension and termination">
        <p>
          You may stop using the Store at any time and may ask us to delete your account through{" "}
          <Link className={link} href="/privacy-choices">
            Your Privacy Choices
          </Link>
          . We may suspend or end your access if you violate these Terms or if needed to prevent fraud or harm. Sections
          that by their nature should survive (including payment obligations, intellectual property, disclaimers,
          limitation of liability, indemnity and dispute resolution) survive termination. We will still complete or
          refund orders you have already paid for.
        </p>
      </Section>

      <Section id="changes" title="Changes to these Terms">
        <p>
          We may update these Terms from time to time. We will post the updated Terms with a new &quot;Last
          updated&quot; date, and for material changes we will give additional notice, such as a notice on the Store.
          Changes apply from the date they are posted and do not apply to orders placed before that date. Continuing to
          use the Store after a change means you accept the updated Terms.
        </p>
      </Section>

      <Section id="general" title="General terms">
        <p>
          These Terms, together with the policies referred to above, are the entire agreement between you and {e} about
          the Store. If any provision is found unenforceable, the rest remain in effect. Our failure to enforce a
          provision is not a waiver. You may not transfer your rights under these Terms; we may assign them to an
          affiliate or to a successor of our business. We are not responsible for delays caused by events beyond our
          reasonable control. California residents may contact the Complaint Assistance Unit of the Division of
          Consumer Services of the California Department of Consumer Affairs in writing at 1625 North Market Blvd.,
          Suite N 112, Sacramento, CA 95834, or by telephone at (800) 952-5210.
        </p>
      </Section>

      <Section id="contact" title="Contact us">
        <p>
          The Store is operated by {e}. You can reach us{" "}
          <MailingAddress legal={legal} />, or see{" "}
          <Link className={link} href="/contact">
            Contact Us
          </Link>
          .
        </p>
      </Section>
    </LegalPage>
  );
}
