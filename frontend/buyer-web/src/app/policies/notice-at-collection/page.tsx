import Link from "next/link";
import { ContactEmail, LegalPage, Section, TableScroll } from "@/components/legal/legal-page";
import { legalMetadata, requireLegalPages } from "@/lib/legal";

/*
 * Notice at Collection（设计变更 iteration-4 #140、#144）：隐私与合规（美国）“收集时告知”——注册、结算与 Cookie 横幅就近链接到这里。
 * 按 CCPA 法定类别列出：示例、来源、用途、披露对象（仅服务提供方）、是否出售 / 共享、保留期限；与隐私政策同源。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata(
  "Notice at Collection",
  "The categories of personal information we collect, why we collect them, who we disclose them to and how long we keep them.",
);

const link = "text-brand-600 underline";

type Row = { category: string; examples: string; sources: string; purposes: string; disclosedTo: string; retention: string };

const ROWS: Row[] = [
  {
    category: "Identifiers",
    examples: "Name, email address, phone number, shipping address, account ID, IP address",
    sources: "You; your device; Google or Apple if you use them to sign in",
    purposes: "Create and secure your account, process and deliver orders, customer support, fraud prevention",
    disclosedTo: "Payment processor, shipping and address-verification providers, email delivery, customer support software, cloud hosting",
    retention: "While your account is open; copies in order records for 7 years",
  },
  {
    category: "Customer records (California Civil Code § 1798.80)",
    examples: "Name, address, phone number, card brand and last four digits",
    sources: "You; our payment processor",
    purposes: "Take payment, issue refunds, deliver orders",
    disclosedTo: "Payment processor, shipping providers, cloud hosting",
    retention: "7 years with the order record",
  },
  {
    category: "Commercial information",
    examples: "Orders, returns, refunds, coupons used, support requests",
    sources: "You; our systems",
    purposes: "Fulfill orders and returns, accounting and tax records, customer support",
    disclosedTo: "Payment and tax-calculation processor, shipping providers, customer support software, cloud hosting",
    retention: "7 years for orders, payments, refunds and tax; 2 years after a support case closes",
  },
  {
    category: "Internet or other electronic network activity",
    examples:
      "Browser and device type, sign-in history; recently viewed items unless you turn off analytics; favorites and back-in-stock alerts; with your consent, pages and products viewed in analytics",
    sources: "Your browser and device",
    purposes:
      "Account security and fraud prevention; showing your saved and recently viewed items and sending alerts you ask for; with consent, analytics to improve the site",
    disclosedTo: "Cloud hosting; Google Analytics only if you allow analytics cookies",
    retention:
      "Security logs 1 year; analytics data up to 14 months; recently viewed items 90 days; back-in-stock alerts 1 year; favorites until removed",
  },
  {
    category: "Approximate geolocation",
    examples: "State and ZIP code derived from your shipping address or IP address",
    sources: "You; your device",
    purposes: "Shipping, sales tax, account security",
    disclosedTo: "Tax-calculation and shipping providers, cloud hosting",
    retention: "With the related order or log",
  },
  {
    category: "Audio, electronic or visual information",
    examples: "Photos you upload with a return or damaged-item claim",
    sources: "You",
    purposes: "Review returns and claims",
    disclosedTo: "Cloud hosting, customer support software",
    retention: "2 years after the return or claim is closed",
  },
  {
    category: "Sensitive personal information",
    examples: "Account sign-in through a one-time email code or Google / Apple (we do not store passwords)",
    sources: "You; Google or Apple",
    purposes: "Only to sign you in and secure your account",
    disclosedTo: "Email delivery (for one-time codes), cloud hosting",
    retention: "While your account is open",
  },
];

export default async function NoticeAtCollectionPage() {
  const legal = await requireLegalPages();
  return (
    <LegalPage
      title="Notice at Collection"
      intro={
        <p>
          {legal.entityName} gives this notice at or before the point where we collect personal information — for
          example, when you sign in, check out or choose your cookie settings. It lists the categories we collect, why,
          who we disclose them to and how long we keep them. Our{" "}
          <Link className={link} href="/policies/privacy">
            Privacy Policy
          </Link>{" "}
          has the full details.
        </p>
      }
    >
      <Section id="categories" title="What we collect and why">
        <TableScroll label="Categories of personal information we collect">
          <table className="w-full border-collapse text-left text-sm">
            <caption className="sr-only">
              Categories of personal information, sources, purposes, recipients and retention
            </caption>
            <thead>
              <tr className="border-b border-line">
                <th scope="col" className="py-2 pr-3">Category</th>
                <th scope="col" className="py-2 pr-3">Examples</th>
                <th scope="col" className="py-2 pr-3">Sources</th>
                <th scope="col" className="py-2 pr-3">Purposes</th>
                <th scope="col" className="py-2 pr-3">Disclosed to (service providers)</th>
                <th scope="col" className="py-2 pr-3">Sold or shared?</th>
                <th scope="col" className="py-2">Retention</th>
              </tr>
            </thead>
            <tbody>
              {ROWS.map((r) => (
                <tr key={r.category} className="border-b border-line align-top">
                  <th scope="row" className="py-2 pr-3 font-medium">{r.category}</th>
                  <td className="py-2 pr-3">{r.examples}</td>
                  <td className="py-2 pr-3">{r.sources}</td>
                  <td className="py-2 pr-3">{r.purposes}</td>
                  <td className="py-2 pr-3">{r.disclosedTo}</td>
                  <td className="py-2 pr-3">No</td>
                  <td className="py-2">{r.retention}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableScroll>
        <p>
          We may keep information longer when the law requires it or when it is needed for a legal claim or
          investigation. We do not collect government ID numbers, precise geolocation, biometric or health information.
        </p>
      </Section>
      <Section id="sale" title="Sale and sharing">
        <p>
          We do not sell personal information and do not share it for cross-context behavioral advertising. You can
          opt out of any future sale or sharing at any time on{" "}
          <Link className={link} href="/privacy-choices">
            Your Privacy Choices
          </Link>{" "}
          or by turning on Global Privacy Control in your browser. We use sensitive personal information only to sign
          you in and secure your account, so there is nothing to limit.
        </p>
      </Section>
      <Section id="incentives" title="Financial incentives">
        <p>
          We do not offer discounts or other benefits in exchange for personal information (such as coupons for signing
          up with your email). If we do in the future, we will post a Notice of Financial Incentive first and ask for
          your opt-in consent.
        </p>
      </Section>
      <Section id="contact" title="Questions">
        <p>
          Email <ContactEmail legal={legal} subject="Privacy question" />.
        </p>
      </Section>
    </LegalPage>
  );
}
