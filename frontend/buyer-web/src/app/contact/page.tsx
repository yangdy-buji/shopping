import type { Metadata } from "next";
import Link from "next/link";
import { GuestContactForm } from "@/components/cs/guest-contact-form";
import { ContactEmail, LegalPage, Section } from "@/components/legal/legal-page";
import { legalMetadata, requireLegalPages } from "@/lib/legal";
import { getSiteSettings } from "@/lib/site";
import { getTranslations } from "next-intl/server";

/*
 * Contact Us（设计变更 iteration-4 #140、#141）：邮箱、实体名与地址来自 sys_config site.legal.*；地址未配置时不显示占位，改为请通过邮箱联系。
 * 依据：隐私与合规“联系我们”（客服邮箱、联系表单、客服时间与时区、公司实体地址）。联系表单复用已登录买家的站内咨询
 * （/account/cases/new → BuyerCaseApi 建工单）；游客用下方联系表单（GUEST 工单，限频 + 人机验证，设计变更 iteration-4 #304）。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.contact");
  return legalMetadata(t("metaTitle"), t("metaDescription"));
}

export default async function ContactPage() {
  const t = await getTranslations("page.contact");
  const legal = await requireLegalPages();
  // 中国站客服时段读站点设置（serviceHours，cn-#15）；没配时用美国站文案
  const site = await getSiteSettings();
  // 中国站（C5-2c，cn-#52）：没有美国东部时间与“隐私选择”，个人信息权利经客服与隐私政策；邮箱与运营主体未配置时不显示
  const cn = site.site.country === "CN";
  return (
    <LegalPage title={t("contactUs")} lastUpdated={cn ? null : undefined} intro={<p>{t("weAreHappyToHelp")}</p>}>
      <Section id="message" title={t("sendUsAMessage")}>
        <p>{t.rich("signedInCustomersCanSend", { link: (chunks) => <Link className="text-brand-600 underline" href="/account/cases/new">{chunks}</Link>, link2: (chunks) => <Link className="text-brand-600 underline" href="/account/cases">{chunks}</Link>, link3: (chunks) => <Link className="text-brand-600 underline" href="/orders">{chunks}</Link> })}</p>
        <p>{t("notSignedInSendUs")}</p>
        <GuestContactForm />
      </Section>
      {legal.contactEmail ? (
        <Section id="email" title={t("email")}>
          <p>{t.rich("emailUsAtWeUsually", { contactEmail: () => <ContactEmail legal={legal} /> })}</p>
        </Section>
      ) : null}
      {/* 客服电话（站点设置 servicePhone）：配了才显示，给买家一个表单之外能找到人的渠道（买家视角 review 2026-12-22，cn-#84） */}
      {site.footer.servicePhone ? (
        <Section id="phone" title={t("phone")}>
          <p>
            <a className="text-brand-600 underline" href={`tel:${site.footer.servicePhone.replace(/[^0-9+]/g, "")}`} data-testid="contact-phone">
              {site.footer.servicePhone}
            </a>
          </p>
        </Section>
      ) : null}
      <Section id="hours" title={t("hours")}>
        <p>{site.footer.serviceHours ? t("supportHours", { hours: site.footer.serviceHours }) : cn ? t("sendAMessageAnyTime") : t("ourSupportTeamAnswersMessages")}</p>
      </Section>
      <Section id="privacy" title={t("privacyRequests")}>
        {cn ? (
          <p>{t.rich("personalInfoRightsCn", { link: (chunks) => <Link className="text-brand-600 underline" href="/account/cases/new">{chunks}</Link>, link2: (chunks) => <Link className="text-brand-600 underline" href="/policies/privacy">{chunks}</Link> })}</p>
        ) : (
          <p>{t.rich("toAccessDeleteOrCorrect", { link: (chunks) => <Link className="text-brand-600 underline" href="/privacy-choices">{chunks}</Link> })}</p>
        )}
      </Section>
      {legal.entityPending ? null : (
      <Section id="address" title={t("companyInformation")}>
        <p>{t("vsMallIsOperatedBy", { entityName: legal.entityName })}</p>
        {legal.address ? (
          <address className="not-italic" data-testid="legal-address">
            {legal.entityName}
            <br />
            {legal.address}
          </address>
        ) : (
          <p data-testid="legal-address-email">{t.rich("forLegalNoticesAndWritten", { contactEmail: () => <ContactEmail legal={legal} subject={t("legalNoticeSubject")} /> })}</p>
        )}
      </Section>
      )}
    </LegalPage>
  );
}
