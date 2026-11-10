import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyVouchers } from "@/components/vouchers/vouchers";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.vouchers");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function MyVouchersPage() {
  return (
    <RequireBuyer next="/account/vouchers">
      <div className="mx-auto max-w-3xl">
        <MyVouchers />
      </div>
    </RequireBuyer>
  );
}
