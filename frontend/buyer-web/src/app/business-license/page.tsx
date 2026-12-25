import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { getTranslations } from "next-intl/server";
import { LegalPage } from "@/components/legal/legal-page";
import { getSiteSettings } from "@/lib/site";

/*
 * 营业执照主体信息页（中国站，cn-#114）：页脚“营业执照”链接的去处。字段按《网络交易监督管理办法》第十二条第一项：统一社会信用代码、名称、
 * 企业类型、法定代表人、住所、注册资本；没配的项不显示。没配信用代码（美国站）时 404。
 */
/** 设置在运行时读取（缓存 60 秒），避免构建期无后端把 404 固化。 */
export const dynamic = "force-dynamic";
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.businessLicense");
  return { title: t("title"), description: t("metaDescription") };
}

export default async function BusinessLicensePage() {
  const { footer, legal } = await getSiteSettings();
  if (!footer.businessLicenseCreditCode) notFound();
  const t = await getTranslations("page.businessLicense");
  const rows: [string, string | undefined][] = [
    [t("name"), legal.entityPending ? undefined : legal.entityName],
    [t("creditCode"), footer.businessLicenseCreditCode],
    [t("companyType"), footer.businessLicenseCompanyType],
    [t("legalRepresentative"), footer.businessLicenseLegalRepresentative],
    [t("registeredCapital"), footer.businessLicenseRegisteredCapital],
    [t("address"), legal.address],
  ];
  return (
    <LegalPage title={t("title")} lastUpdated={null} intro={<p>{t("intro")}</p>}>
      <dl className="divide-y divide-line border-y border-line" data-testid="license-details">
        {rows.map(([label, value]) =>
          value ? (
            <div key={label} className="grid gap-1 py-3.5 sm:grid-cols-[11rem_1fr] sm:gap-4">
              <dt className="text-ink-muted">{label}</dt>
              <dd className="break-words">{value}</dd>
            </div>
          ) : null,
        )}
      </dl>
      {footer.businessLicenseUrl && (
        <p>
          <a className="text-brand-600 underline" href={footer.businessLicenseUrl} target="_blank" rel="noopener noreferrer">
            {t("viewLicense")}
          </a>
        </p>
      )}
    </LegalPage>
  );
}
