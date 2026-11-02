import Link from "next/link";
import { LegalPage, LegalReview, Section } from "@/components/legal/legal-page";
import { legalMetadata, requireLegalPages } from "@/lib/legal";

/*
 * Contact Us — Draft — pending legal review（用户决定 #3）。
 * 依据：隐私与合规“联系我们”（客服邮箱、联系表单、客服时间与时区、公司实体地址）。联系表单复用已登录买家的站内咨询
 * （/account/cases/new → BuyerCaseApi 建工单）；游客只给邮箱（现有建单接口需要登录，设计变更 iteration-4 #86）。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata("Contact Us", "How to reach Yuanyuan customer support.");

export default async function ContactPage() {
  await requireLegalPages();
  return (
    <LegalPage title="Contact Us" intro={<p>We are happy to help with orders, returns, accessibility or privacy questions.</p>}>
      <Section id="message" title="Send us a message">
        <p>
          Signed-in customers can{" "}
          <Link className="text-brand-600 underline" href="/account/cases/new">
            send a message to support
          </Link>{" "}
          and follow the replies under{" "}
          <Link className="text-brand-600 underline" href="/account/cases">
            My support requests
          </Link>
          . For help with a specific order, open it from{" "}
          <Link className="text-brand-600 underline" href="/orders">
            your orders
          </Link>{" "}
          and choose &quot;Contact support&quot;.
        </p>
      </Section>
      <Section id="email" title="Email">
        <p>
          <LegalReview>Customer support email address</LegalReview>. We reply to email within{" "}
          <LegalReview>1 business day</LegalReview>.
        </p>
      </Section>
      <Section id="hours" title="Hours">
        <p>
          Monday to Friday, 9 a.m. – 6 p.m. Pacific Time, except U.S. federal holidays. <LegalReview>Confirm support hours.</LegalReview>
        </p>
      </Section>
      <Section id="privacy" title="Privacy requests">
        <p>
          To access, delete or correct your personal information, or to opt out of sale and sharing, visit{" "}
          <Link className="text-brand-600 underline" href="/privacy-choices">
            Your Privacy Choices
          </Link>
          .
        </p>
      </Section>
      <Section id="address" title="Mailing address">
        <p>
          <LegalReview>Company legal name and physical mailing address (must match the address in marketing email footers).</LegalReview>
        </p>
      </Section>
    </LegalPage>
  );
}
