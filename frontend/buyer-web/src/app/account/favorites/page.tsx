import type { Metadata } from "next";
import { SavedItems } from "@/components/assets/saved-items";
import { RequireBuyer } from "@/components/account/require-buyer";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.favorites");
  return { title: t("metaTitle"), robots: { index: false } };
}

/** 买家端 #18（切片 U1，变更 iteration-5 #211）。 */
export default function FavoritesPage() {
  return (
    <RequireBuyer next="/account/favorites">
      <SavedItems />
    </RequireBuyer>
  );
}
