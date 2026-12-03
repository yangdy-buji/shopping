import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyInvoices } from "@/components/trade/invoices";
import { getTranslations } from "next-intl/server";

/** 我的发票（中国站 C4-2c1，cn-#45）：美国站接口 404，页面显示空列表。 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.invoices");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function MyInvoicesPage() {
  return (
    <RequireBuyer next="/account/invoices">
      <div className="mx-auto max-w-3xl">
        <MyInvoices />
      </div>
    </RequireBuyer>
  );
}
