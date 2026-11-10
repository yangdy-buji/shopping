import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyRecallItems } from "@/components/recall/recall-views";
import { useTranslations } from "next-intl";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.recalls");
  return {
    title: t("metaTitle"),
    robots: { index: false },
  };
}
export const dynamic = "force-dynamic";

/** 我受召回影响的商品（全部召回）与领取补救（变更 iteration-5 #72）。 */
export default function AccountRecallsPage() {
  const t = useTranslations("page.account.recalls");
  return (
    <RequireBuyer next="/account/recalls">
      <div className="space-y-4">
        <h1 className="text-2xl font-semibold">{t("recalledItems")}</h1>
        <MyRecallItems />
      </div>
    </RequireBuyer>
  );
}
