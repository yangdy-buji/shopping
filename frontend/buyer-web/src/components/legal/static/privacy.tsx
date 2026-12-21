import Link from "next/link";
import type { LegalIdentity } from "@/lib/site";
import { ContactEmail, LegalPage, TableScroll, MailingAddress, Section } from "@/components/legal/legal-page";
import { POLICY_FACTS } from "@/lib/legal";

/*
 * Privacy Policy（设计变更 iteration-4 #140、#144）：参照主流美国电商隐私声明的结构（收集类别、来源、用途、披露对象、出售 / 共享、
 * 敏感信息、保留、各州权利、授权代理、申诉、儿童、Shine the Light），自行措辞。
 * 必须与实现一致：同意层（必要 / 分析 / 广告，广告类当前未使用）、GPC、privacy_request（45 天，登录即验证，游客只能退出）、
 * 外部处理方（Stripe 含 Stripe Tax、PayPal、3PL 履约中心、EasyPost 与承运商、AWS 含 SES、Cloudflare、Google / Apple 登录、GA4 仅同意后；客服软件选型后再列）、
 * 当前无短信与营销邮件发送、地址在履约记录中加密（账号邮箱与地址簿尚未字段级加密，不写“联系方式已加密”）、
 * 政策更新不承诺邮件通知（POLICY_UPDATE 邮件未实现）。保留期限为设计建议值，到期删除任务未实现（见 review 清单）。
 */
const link = "text-brand-600 underline";

const PROVIDERS: [string, string][] = [
  ["Stripe", "Payment processing, fraud screening of payments, and sales tax calculation (Stripe Tax)"],
  ["PayPal", "Payment processing, only if you choose to pay with PayPal"],
  ["Our third-party fulfillment centers", "Storing, packing and shipping your orders, and receiving returns"],
  ["EasyPost and the shipping carriers it connects to", "Address verification, shipping and return labels, and package tracking"],
  ["Amazon Web Services (United States regions)", "Cloud hosting and storage, and delivery of our emails (Amazon SES)"],
  ["Cloudflare", "Website delivery and security, including protection against bots and attacks"],
  ["Google and Apple", "Signing you in, only if you choose “Continue with Google” or “Continue with Apple”"],
  ["Google Analytics", "Site analytics, only if you allow analytics cookies (never on checkout or payment pages)"],
];

/** 静态正文：政策页的回退内容，也是 CMS 迁移的对比基准（变更 iteration-5 #520）。 */
export function StaticPrivacy({ legal }: { legal: LegalIdentity }) {
  const e = legal.entityName;
  return (
    <LegalPage
      title="Privacy Policy"
      intro={
        <>
          <p>
            This Privacy Policy explains how {e} (&quot;we&quot;, &quot;us&quot;), which operates the VS Goods store,
            collects, uses, discloses and protects personal information when you visit our website, create an account,
            place an order or contact us, and the choices and rights you have.
          </p>
          <p>
            We apply one set of privacy practices to all customers in the United States, designed to meet the strictest
            state requirements (including the California Consumer Privacy Act as amended by the California Privacy
            Rights Act). Our{" "}
            <Link className={link} href="/policies/notice-at-collection">
              Notice at Collection
            </Link>{" "}
            summarizes the categories of information we collect in a table.
          </p>
        </>
      }
    >
      <Section id="collect" title="Information we collect">
        <p>We collect only what we need to sell, deliver and support your orders:</p>
        <ul className="list-disc space-y-1 pl-6">
          <li>
            <strong>Identifiers and contact details:</strong> your name, email address, phone number (if you provide
            one), shipping addresses, account ID and IP address.
          </li>
          <li>
            <strong>Sign-in information:</strong> we sign you in with a one-time code sent to your email, or with Google
            or Apple if you choose, in which case we receive your name, email address and an account identifier from
            them. We do not store passwords for customer accounts.
          </li>
          <li>
            <strong>Commercial information:</strong> products you order, returns and refunds, coupons you use, and
            records of your support requests.
          </li>
          <li>
            <strong>Payment information:</strong> card details are entered directly into our payment processor&apos;s
            secure form (Stripe), and PayPal payments are approved on PayPal. We never see or store your full card number
            or PayPal credentials; we keep a payment reference and, for cards, the card brand and last four digits.
          </li>
          <li>
            <strong>Communications and evidence:</strong> messages you send to support and photos you upload with a
            return or a damaged-item claim.
          </li>
          <li>
            <strong>Device and usage information:</strong> browser and device type, sign-in history and the device you
            sign in from (to protect your account), and, only if you allow analytics cookies, the pages and products you
            view.
          </li>
          <li>
            <strong>Favorites, recently viewed items and back-in-stock alerts:</strong> the items you save, view or ask us
            to watch, so we can show them to you and send the alerts you ask for. If you aren&apos;t signed in, recently
            viewed items stay in your browser until you sign in. We stop keeping recently viewed items, and delete the
            ones we have, if you turn off analytics in Cookie settings. You can clear them at any time in your account.
          </li>
          <li>
            <strong>Approximate location:</strong> derived from your shipping address (to calculate shipping and sales
            tax) and from your IP address (to protect your account). We do not collect precise geolocation.
          </li>
        </ul>
        <p>
          We do not ask for Social Security numbers, driver&apos;s license numbers, dates of birth, gender, biometric
          data or health information.
        </p>
      </Section>

      <Section id="sources" title="Where we get it">
        <p>
          From you (when you create an account, place an order, request a return or contact us); automatically from
          your browser and device; from Google or Apple if you use them to sign in; and from service providers that help
          us run the business, such as our payment processor (payment status), shipping carriers (tracking and delivery
          events) and address verification.
        </p>
      </Section>

      <Section id="use" title="How we use it">
        <ul className="list-disc space-y-1 pl-6">
          <li>To create and secure your account and sign you in.</li>
          <li>To process, ship and support your orders, cancellations, returns and refunds, and to send order and account emails.</li>
          <li>To calculate sales tax and shipping, and to keep the financial and tax records the law requires.</li>
          <li>To detect and prevent fraud, abuse and security incidents (for example, new-device alerts and return-abuse checks).</li>
          <li>To answer your questions and resolve problems.</li>
          <li>With your consent, to understand how the site is used and improve it (analytics).</li>
          <li>To comply with law, respond to lawful requests, and establish or defend legal claims.</li>
        </ul>
        <p>
          We currently send only transactional emails (such as order confirmations, shipping updates and replies to your
          requests) and do not send text messages. If we offer marketing emails or texts in the future, we will ask for
          your separate consent, and every marketing message will include a way to unsubscribe.
        </p>
      </Section>

      <Section id="disclose" title="How we disclose it">
        <p>
          We disclose personal information to service providers that process it only on our behalf and under contracts
          that limit their use of it:
        </p>
        <TableScroll label="Service providers">
          <table className="w-full border-collapse text-left text-sm">
            <caption className="sr-only">Service providers and what they do</caption>
            <thead>
              <tr className="border-b border-line">
                <th scope="col" className="py-2 pr-3">Service provider</th>
                <th scope="col" className="py-2">Purpose</th>
              </tr>
            </thead>
            <tbody>
              {PROVIDERS.map(([name, purpose]) => (
                <tr key={name} className="border-b border-line align-top">
                  <th scope="row" className="py-2 pr-3 font-medium">{name}</th>
                  <td className="py-2">{purpose}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableScroll>
        <p>
          We may also disclose information when required by law or legal process; to protect the rights, property or
          safety of our customers, {e} or others (including fraud prevention); with your direction or consent; and to a
          buyer or successor if our business is reorganized, sold or merged, in which case this policy will continue to
          apply to the information transferred.
        </p>
      </Section>

      <Section id="sale" title="Sale, sharing and targeted advertising">
        <p>
          <strong>We do not sell your personal information,</strong> and in the past 12 months we have not sold it or
          shared it for cross-context behavioral advertising. We do not use advertising cookies or pixels and do not use
          your information for targeted advertising. If you allow analytics cookies, we use Google Analytics with
          advertising features and Google signals turned off; the events we send describe products (IDs, prices,
          quantities and categories) and never include your name, email, phone number or address. We do not sell or share
          the personal information of consumers we know are under 18, or use it for targeted advertising.
        </p>
        <p>
          You can opt out of any sale, sharing or targeted advertising at any time on{" "}
          <Link className={link} href="/privacy-choices">
            Your Privacy Choices
          </Link>
          , without creating an account.
        </p>
      </Section>

      <Section id="sensitive" title="Sensitive personal information">
        <p>
          We do not collect sensitive personal information such as government ID numbers, precise geolocation, health
          or biometric data. Card numbers are collected by Stripe, not by us. We use account sign-in information only to
          provide and secure your account, and we do not use or disclose sensitive personal information to infer
          characteristics about you.
        </p>
      </Section>

      <Section id="cookies" title="Cookies, Global Privacy Control and Do Not Track">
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
          signed in), keep advertising cookies off, and show that the signal was honored. Because there is no common
          standard for older &quot;Do Not Track&quot; browser signals, we respond to GPC instead.
        </p>
      </Section>

      <Section id="retention" title="How long we keep it">
        <p>
          We keep personal information only as long as needed for the purposes above, including legal, tax and
          accounting requirements. Our standard retention periods are:
        </p>
        <ul className="list-disc space-y-1 pl-6">
          <li>Orders, payments, refunds and tax records: 7 years.</li>
          <li>Shipping labels and tracking information: 2 years.</li>
          <li>Return and damage photos: 2 years after the return or claim is closed.</li>
          <li>Support conversations: 2 years after the case is closed.</li>
          <li>Records of your consents and opt-outs: at least 4 years after you withdraw consent.</li>
          <li>Security and access logs: 1 year.</li>
          <li>Recently viewed items: 90 days, and only the latest 200.</li>
          <li>Back-in-stock alerts: 1 year after you sign up. An alert stops after 90 days or one email.</li>
          <li>Favorites: until you remove them or delete your account.</li>
          <li>Your account profile and address book: while your account is open, or until you ask us to delete them.</li>
        </ul>
        <p>
          When you ask us to delete your information, we delete or de-identify it, except for records we must keep by
          law (for example, tax records), which are kept only for the period above. We may keep information longer if
          it is needed for a legal claim, investigation or legal hold.
        </p>
      </Section>

      <Section id="rights" title="Your privacy rights">
        <p>
          Residents of California and of many other states have rights over their personal information. We honor these
          requests from all U.S. customers, wherever you live:
        </p>
        <ul className="list-disc space-y-1 pl-6">
          <li>
            <strong>Know and access:</strong> learn what personal information we have about you, how we use and disclose
            it, and get a copy (including in a portable format).
          </li>
          <li><strong>Correct:</strong> correct inaccurate personal information.</li>
          <li>
            <strong>Delete:</strong> ask us to delete personal information, subject to records we must keep by law.
          </li>
          <li>
            <strong>Opt out:</strong> of the sale or sharing of personal information, targeted advertising, and
            profiling with legal or similarly significant effects (we do none of these).
          </li>
          <li>
            <strong>Limit:</strong> the use of sensitive personal information (we do not use it in ways that require
            this choice).
          </li>
          <li>
            <strong>Non-discrimination:</strong> we will not deny you service, charge you a different price or provide
            a different quality of service because you exercised your rights.
          </li>
        </ul>
        <h3 className="font-semibold">How to submit a request</h3>
        <p>
          Visit{" "}
          <Link className={link} href="/privacy-choices">
            Your Privacy Choices
          </Link>{" "}
          or email <ContactEmail legal={legal} subject="Privacy request" />. You can opt out without an account. For
          access, a copy, correction or deletion, we need to verify your identity: signing in to your account (which
          uses a one-time code sent to your email) verifies a request made on that page; for requests by email, we will
          ask you to confirm control of the email address on your account. We confirm receipt of a request and respond
          within {POLICY_FACTS.privacyResponseDays} days. If we need more time (up to another{" "}
          {POLICY_FACTS.privacyResponseDays} days, where the law allows), we will tell you why.
        </p>
        <h3 className="font-semibold">Authorized agents</h3>
        <p>
          You may use an authorized agent to make a request for you. The agent must provide written permission signed
          by you (or a valid power of attorney), and we may ask you to verify your identity directly and confirm that
          you gave the agent permission. Agents can contact us at <ContactEmail legal={legal} subject="Authorized agent request" />.
        </p>
        <h3 className="font-semibold">Appeals</h3>
        <p>
          If we decline all or part of your request, we will explain why. You can appeal by replying to our decision or
          emailing <ContactEmail legal={legal} subject="Privacy appeal" /> with &quot;Appeal&quot; in the subject line
          within 60 days. We will respond to your appeal in writing within 45 days. If you are not satisfied with the
          outcome, you may contact the attorney general of your state.
        </p>
      </Section>

      <Section id="california" title="Additional information for California residents">
        <p>
          In the past 12 months we have collected the categories of personal information listed in our{" "}
          <Link className={link} href="/policies/notice-at-collection">
            Notice at Collection
          </Link>{" "}
          from the sources and for the purposes described above, and disclosed each category for business purposes only
          to the service providers listed in &quot;How we disclose it&quot;. We do not sell or share personal information
          and do not offer financial incentives in exchange for personal information. Under California&apos;s
          &quot;Shine the Light&quot; law, you may ask whether we disclosed personal information to third parties for
          their own direct marketing; we do not.
        </p>
      </Section>

      <Section id="children" title="Children">
        <p>
          Our store is not directed to children, and you must be an adult to create an account. We do not knowingly
          collect personal information from children under 13; if we learn that we have, we will delete it. Products
          for children are marketed to parents and guardians.
        </p>
      </Section>

      <Section id="security" title="Security and where data is stored">
        <p>
          We store production data in the United States and use encrypted connections (HTTPS). Shipping addresses in
          our order-fulfillment records are encrypted at rest, card data never touches our systems, and our support
          tools show contact details masked by default, with access logged. No system is perfectly secure; if a breach
          affects your personal information, we will notify you as required by law.
        </p>
      </Section>

      <Section id="changes" title="Changes to this policy">
        <p>
          We review this policy at least every 12 months. When we update it, we change the &quot;Last updated&quot; date
          above; if we make material changes, we will also post a notice on our store before the changes take effect.
        </p>
      </Section>

      <Section id="contact" title="Contact us">
        <p>
          Questions about this policy or our privacy practices? Contact {e}{" "}
          <MailingAddress legal={legal} subject="Privacy question" />, or see{" "}
          <Link className={link} href="/contact">
            Contact Us
          </Link>
          .
        </p>
      </Section>
    </LegalPage>
  );
}
