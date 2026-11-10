import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyCases } from "@/components/cs/cases";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.cases");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function MyCasesPage() {
  return (
    <RequireBuyer next="/account/cases">
      <div className="mx-auto max-w-3xl">
        <MyCases />
      </div>
    </RequireBuyer>
  );
}
