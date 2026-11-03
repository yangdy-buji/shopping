import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyCodes } from "@/components/vouchers/vouchers";

export const metadata: Metadata = { title: "Your digital codes", robots: { index: false } };
export const dynamic = "force-dynamic";

export default async function MyCodesPage({ searchParams }: { searchParams: Promise<{ order?: string }> }) {
  const { order } = await searchParams;
  return (
    <RequireBuyer next={order ? `/account/codes?order=${encodeURIComponent(order)}` : "/account/codes"}>
      <div className="mx-auto max-w-3xl space-y-4">
        <h1 className="text-2xl font-semibold">Your digital codes</h1>
        <MyCodes orderNo={order} />
      </div>
    </RequireBuyer>
  );
}
