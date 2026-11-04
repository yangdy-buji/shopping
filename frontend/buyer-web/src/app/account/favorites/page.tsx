import type { Metadata } from "next";
import { SavedItems } from "@/components/assets/saved-items";
import { RequireBuyer } from "@/components/account/require-buyer";

export const metadata: Metadata = { title: "Favorites & recently viewed", robots: { index: false } };

/** 买家端 #18（切片 U1，变更 iteration-5 #211）。 */
export default function FavoritesPage() {
  return (
    <RequireBuyer next="/account/favorites">
      <SavedItems />
    </RequireBuyer>
  );
}
