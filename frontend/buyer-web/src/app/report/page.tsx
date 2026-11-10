import type { Metadata } from "next";
import Link from "next/link";
import { ReportForm } from "@/components/cs/report-form";
import { REPORT_KINDS } from "@/lib/cs";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.report");
  return {
    title: t("metaTitle"),
    description: t("metaDescription"),
  };
}
export const dynamic = "force-dynamic";

/** 举报与侵权通知（公开页面，游客可用；迭代 5 切片 5D）。商品页“Report an issue with this item”带 offerId 进入。 */
export default async function ReportPage({ searchParams }: { searchParams: Promise<{ offerId?: string; kind?: string }> }) {
  const t = await getTranslations("page.report");
  const { offerId, kind } = await searchParams;
  const validOffer = offerId && /^\d{1,19}$/.test(offerId) ? offerId : undefined;
  const validKind = REPORT_KINDS.some((k) => k.value === kind) ? kind : undefined;
  return (
    <div className="mx-auto max-w-3xl space-y-4">
      <h1 className="text-2xl font-semibold">{t("reportAnItemOrInfringement")}</h1>
      <p className="text-sm text-ink-muted">{t.rich("tellUsAboutAProhibited", { link: (chunks) => <Link className="underline" href="/orders">{chunks}</Link>, link2: (chunks) => <Link className="underline" href="/policies/intellectual-property">{chunks}</Link> })}</p>
      <ReportForm offerId={validOffer} defaultKind={validKind} />
    </div>
  );
}
