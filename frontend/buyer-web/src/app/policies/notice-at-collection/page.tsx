import Link from "next/link";
import { LegalPage, LegalReview, Section } from "@/components/legal/legal-page";
import { legalMetadata, requireLegalPages } from "@/lib/legal";

/*
 * Notice at Collection — Draft — pending legal review（用户决定 #3）。
 * 依据：隐私与合规（美国）“收集时告知”：注册、结算、订阅表单与 Cookie 横幅就近链接到这里；类别、用途、是否出售 / 共享、留存。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata(
  "Notice at Collection",
  "The categories of personal information we collect, why we collect them and how long we keep them.",
);

const ROWS: { category: string; examples: string; purposes: string; retention: string }[] = [
  {
    category: "Identifiers",
    examples: "Name, email address, phone number, shipping address, account ID, IP address",
    purposes: "Create and secure your account, process and deliver orders, customer support, fraud prevention",
    retention: "While your account is open; order-related copies for 7 years",
  },
  {
    category: "Commercial information",
    examples: "Orders, returns, refunds, coupons, support requests",
    purposes: "Fulfil orders and returns, accounting and tax records, customer support",
    retention: "7 years for orders, payments, refunds and tax; 2 years after a support case closes",
  },
  {
    category: "Payment information",
    examples: "Payment reference, card brand and last four digits (card numbers are handled by Stripe)",
    purposes: "Take payment and issue refunds",
    retention: "7 years with the order record",
  },
  {
    category: "Internet or device activity",
    examples: "Device and browser, sign-in history; with your consent, pages and products viewed",
    purposes: "Account security; with consent, analytics to improve the site",
    retention: "Security logs 1 year; analytics per the analytics provider's settings",
  },
  {
    category: "Approximate location",
    examples: "Derived from shipping address and IP address",
    purposes: "Shipping, sales tax, account security",
    retention: "With the related order or log",
  },
];

export default async function NoticeAtCollectionPage() {
  await requireLegalPages();
  return (
    <LegalPage
      title="Notice at Collection"
      intro={
        <p>
          This notice tells you, at or before the point of collection, which categories of personal information we
          collect and why. More detail is in our{" "}
          <Link className="text-brand-600 underline" href="/policies/privacy">
            Privacy Policy
          </Link>
          .
        </p>
      }
    >
      <Section id="categories" title="What we collect and why">
        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left text-sm">
            <caption className="sr-only">Categories of personal information, purposes and retention</caption>
            <thead>
              <tr className="border-b border-line">
                <th scope="col" className="py-2 pr-3">Category</th>
                <th scope="col" className="py-2 pr-3">Examples</th>
                <th scope="col" className="py-2 pr-3">Purposes</th>
                <th scope="col" className="py-2">Retention</th>
              </tr>
            </thead>
            <tbody>
              {ROWS.map((r) => (
                <tr key={r.category} className="border-b border-line align-top">
                  <th scope="row" className="py-2 pr-3 font-medium">{r.category}</th>
                  <td className="py-2 pr-3">{r.examples}</td>
                  <td className="py-2 pr-3">{r.purposes}</td>
                  <td className="py-2">{r.retention}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <p>
          <LegalReview>Retention periods are proposed values pending legal and accounting confirmation.</LegalReview>
        </p>
      </Section>
      <Section id="sale" title="Sale and sharing">
        <p>
          We do not sell personal information and do not share it for cross-context behavioral advertising. You can
          opt out at any time on{" "}
          <Link className="text-brand-600 underline" href="/privacy-choices">
            Your Privacy Choices
          </Link>{" "}
          or by turning on Global Privacy Control in your browser. We do not collect sensitive personal information for
          purposes that require a right to limit. <LegalReview>Confirm GA4 classification.</LegalReview>
        </p>
      </Section>
      <Section id="incentives" title="Financial incentives">
        <p>
          We do not currently offer discounts in exchange for personal information (such as coupons for signing up
          with your email). If we do, we will post a Notice of Financial Incentive first. <LegalReview />
        </p>
      </Section>
    </LegalPage>
  );
}
