import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { ReturnRequestView } from "@/components/aftersale/request-views";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.orders.orderNo.return");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default async function ReturnRequestPage({
  params,
  searchParams,
}: {
  params: Promise<{ orderNo: string }>;
  searchParams: Promise<{ item?: string }>;
}) {
  const t = await getTranslations("page.orders.orderNo.return");
  const { orderNo } = await params;
  const { item } = await searchParams;
  if (!item) {
    return (
      <p>{t.rich("chooseAnItemFromYour", { link: (chunks) => <a href={`/orders/${encodeURIComponent(orderNo)}`}>{chunks}</a> })}</p>
    );
  }
  return (
    <RequireBuyer next={`/orders/${encodeURIComponent(orderNo)}/return?item=${encodeURIComponent(item)}`}>
      <ReturnRequestView orderNo={orderNo} itemId={item} />
    </RequireBuyer>
  );
}
