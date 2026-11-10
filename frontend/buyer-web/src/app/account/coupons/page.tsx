import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyCoupons } from "@/components/promotion/coupons";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.coupons");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function MyCouponsPage() {
  return (
    <RequireBuyer next="/account/coupons">
      <div className="mx-auto max-w-3xl">
        <MyCoupons />
      </div>
    </RequireBuyer>
  );
}
