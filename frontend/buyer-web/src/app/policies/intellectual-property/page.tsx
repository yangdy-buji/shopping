import Link from "next/link";
import { ContactEmail, LegalPage, MailingAddress, Section } from "@/components/legal/legal-page";
import { legalMetadata, requireLegalPages } from "@/lib/legal";

/*
 * Intellectual Property Policy（迭代 5 切片 5D；客服 §3.3“通知—下架—反通知—恢复”）。参照 17 U.S.C. §512 与主流电商（Amazon、eBay、Etsy）
 * 知识产权政策结构自行措辞：通知要素、反通知要素、10–14 个工作日的恢复等待、重复侵权、商标与仿冒、虚假通知责任。
 * 指定代理人（版权局登记）是外部条件：登记前以运营主体与联系邮箱 / 邮寄地址作为联系渠道（docs/legal/review-checklist.md）。
 * 页面引用的规则与实现一致：等待期 sys_config cs.counter-notice.wait-business-days（10，夹在 10–14）；表单要素见 cs NoticeRules。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata(
  "Intellectual Property Policy",
  "How to report copyright or trademark infringement, and how to send a counter-notice.",
);

export default async function IntellectualPropertyPage() {
  const legal = await requireLegalPages();
  return (
    <LegalPage
      title="Intellectual Property Policy"
      intro={
        <p>
          {legal.entityName} respects the intellectual property rights of others and expects the same from the sellers and
          customers who use our store. This policy explains how rights owners can report infringement and how a seller can
          respond.
        </p>
      }
    >
      <Section id="report" title="How to report infringement">
        <p>
          The fastest way to report a listing is our{" "}
          <Link className="text-brand-600 underline" href="/report?kind=COPYRIGHT">
            online report form
          </Link>
          . You can also send a written notice {<MailingAddress legal={legal} subject="Copyright notice" />}.
        </p>
        <p>Under the Digital Millennium Copyright Act (17 U.S.C. §512(c)(3)), a copyright notice must include:</p>
        <ol className="list-decimal space-y-1 pl-6">
          <li>a physical or electronic signature of the copyright owner or a person authorized to act for the owner;</li>
          <li>a description of the copyrighted work you believe has been infringed;</li>
          <li>the address (URL) of each page where the material appears, so we can find it;</li>
          <li>your name, mailing address, telephone number and email address;</li>
          <li>a statement that you have a good-faith belief that the use is not authorized by the owner, its agent or the law; and</li>
          <li>
            a statement that the information in the notice is accurate and, under penalty of perjury, that you are the owner or
            authorized to act for the owner.
          </li>
        </ol>
        <p>
          Notices that are missing required information may not be processed; we will tell you what is missing. We review
          complete notices within 2 business days.
        </p>
      </Section>
      <Section id="trademark" title="Trademarks and counterfeit items">
        <p>
          To report a trademark infringement, use the same form and give the trademark, its registration number and country,
          and the listings involved. To report a counterfeit, prohibited or unsafe item, use the form or the &quot;Report an
          issue with this item&quot; link on the product page. Selling counterfeit goods is never allowed in our store.
        </p>
      </Section>
      <Section id="takedown" title="What happens next">
        <p>
          When we receive a valid notice, we remove or disable access to the listing and let the seller know. We keep a record
          of the notice. We may share a copy of the notice, including your name, with the seller or the person who provided the
          material.
        </p>
      </Section>
      <Section id="counter-notice" title="Counter-notices">
        <p>
          If your material was removed because of a copyright notice and you believe it was removed by mistake or
          misidentification, you may send a counter-notice to <ContactEmail legal={legal} subject="Counter-notice" />. Under
          17 U.S.C. §512(g)(3), it must include:
        </p>
        <ol className="list-decimal space-y-1 pl-6">
          <li>your physical or electronic signature;</li>
          <li>a description of the material that was removed and where it appeared before it was removed;</li>
          <li>
            a statement under penalty of perjury that you have a good-faith belief the material was removed as a result of a
            mistake or misidentification;
          </li>
          <li>your name, address and telephone number; and</li>
          <li>
            a statement that you consent to the jurisdiction of the federal district court for your address (or, if you are
            outside the United States, any judicial district in which we may be found), and that you will accept service of
            process from the person who sent the original notice or their agent.
          </li>
        </ol>
        <p>
          We forward a copy of a valid counter-notice to the person who sent the original notice. Unless they tell us within
          10 business days that they have filed a court action to restrain the alleged infringement, we may restore the
          material no sooner than 10 and no later than 14 business days after we receive the counter-notice.
        </p>
      </Section>
      <Section id="repeat-infringers" title="Repeat infringers">
        <p>
          We track valid notices against each seller. In appropriate circumstances, we will suspend or terminate the accounts
          and listings of sellers who repeatedly infringe the rights of others.
        </p>
      </Section>
      <Section id="misrepresentation" title="False notices">
        <p>
          Under 17 U.S.C. §512(f), anyone who knowingly and materially misrepresents that material is infringing, or that it
          was removed by mistake, may be liable for damages, including costs and attorneys&apos; fees. If you are not sure
          whether material infringes your rights, please consider consulting a lawyer first.
        </p>
      </Section>
      <Section id="contact" title="Contact">
        <p>
          Questions about this policy? Contact {legal.entityName} at <ContactEmail legal={legal} subject="Intellectual property" />.
        </p>
      </Section>
    </LegalPage>
  );
}
