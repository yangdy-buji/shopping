import Link from "next/link";
import { GuestContactForm } from "@/components/cs/guest-contact-form";
import { ContactEmail, LegalPage, Section } from "@/components/legal/legal-page";
import { legalMetadata, requireLegalPages } from "@/lib/legal";

/*
 * Contact Us（设计变更 iteration-4 #140、#141）：邮箱、实体名与地址来自 sys_config site.legal.*；地址未配置时不显示占位，改为请通过邮箱联系。
 * 依据：隐私与合规“联系我们”（客服邮箱、联系表单、客服时间与时区、公司实体地址）。联系表单复用已登录买家的站内咨询
 * （/account/cases/new → BuyerCaseApi 建工单）；游客用下方联系表单（GUEST 工单，限频 + 人机验证，设计变更 iteration-4 #304）。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata("Contact Us", "How to reach Yuanyuan customer support.");

export default async function ContactPage() {
  const legal = await requireLegalPages();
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
        <p>Not signed in? Send us a message here and we&apos;ll reply by email.</p>
        <GuestContactForm />
      </Section>
      <Section id="email" title="Email">
        <p>
          Email us at <ContactEmail legal={legal} />. We usually reply within 1 business day. Please include your order
          number if your question is about an order, and never send full card numbers by email.
        </p>
      </Section>
      <Section id="hours" title="Hours">
        <p>
          Our support team answers messages Monday to Friday, 9 a.m. – 6 p.m. Pacific Time, except U.S. federal
          holidays. You can send a message at any time.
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
      <Section id="address" title="Company information">
        <p>Yuanyuan is operated by {legal.entityName}.</p>
        {legal.address ? (
          <address className="not-italic" data-testid="legal-address">
            {legal.entityName}
            <br />
            {legal.address}
          </address>
        ) : (
          <p data-testid="legal-address-email">
            For legal notices and written correspondence, please contact us by email at{" "}
            <ContactEmail legal={legal} subject="Legal notice" /> and we will reply with a postal address if needed.
          </p>
        )}
      </Section>
    </LegalPage>
  );
}
