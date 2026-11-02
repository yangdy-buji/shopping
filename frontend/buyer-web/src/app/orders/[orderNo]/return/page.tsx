import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { ReturnRequestView } from "@/components/aftersale/request-views";

export const metadata: Metadata = { title: "Return or refund", robots: { index: false } };
export const dynamic = "force-dynamic";

export default async function ReturnRequestPage({
  params,
  searchParams,
}: {
  params: Promise<{ orderNo: string }>;
  searchParams: Promise<{ item?: string }>;
}) {
  const { orderNo } = await params;
  const { item } = await searchParams;
  if (!item) {
    return (
      <p>
        Choose an item from <a href={`/orders/${encodeURIComponent(orderNo)}`}>your order</a>.
      </p>
    );
  }
  return (
    <RequireBuyer next={`/orders/${encodeURIComponent(orderNo)}/return?item=${encodeURIComponent(item)}`}>
      <ReturnRequestView orderNo={orderNo} itemId={item} />
    </RequireBuyer>
  );
}
