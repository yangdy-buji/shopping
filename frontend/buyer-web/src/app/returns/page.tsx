import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { ReturnsView } from "@/components/aftersale/returns-views";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.returns");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default function ReturnsPage() {
  return (
    <RequireBuyer next="/returns">
      <ReturnsView />
    </RequireBuyer>
  );
}
