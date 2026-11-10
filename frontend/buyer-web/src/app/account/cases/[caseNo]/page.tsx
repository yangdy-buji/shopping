import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { CaseDetailView } from "@/components/cs/cases";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.cases.caseNo");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default async function CaseDetailPage({ params }: { params: Promise<{ caseNo: string }> }) {
  const { caseNo } = await params;
  return (
    <RequireBuyer next={`/account/cases/${encodeURIComponent(caseNo)}`}>
      <div className="mx-auto max-w-3xl">
        <CaseDetailView caseNo={caseNo} />
      </div>
    </RequireBuyer>
  );
}
