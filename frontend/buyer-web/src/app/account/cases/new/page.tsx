import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { ContactSupportForm } from "@/components/cs/cases";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.cases.new");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default async function NewCasePage({ searchParams }: { searchParams: Promise<{ orderNo?: string }> }) {
  const { orderNo } = await searchParams;
  const next = orderNo ? `/account/cases/new?orderNo=${encodeURIComponent(orderNo)}` : "/account/cases/new";
  return (
    <RequireBuyer next={next}>
      <div className="mx-auto max-w-2xl">
        <ContactSupportForm orderNo={orderNo} />
      </div>
    </RequireBuyer>
  );
}
