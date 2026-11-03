import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { VoucherDetailView } from "@/components/vouchers/vouchers";

export const metadata: Metadata = { title: "Voucher", robots: { index: false } };
export const dynamic = "force-dynamic";

export default async function VoucherPage({ params }: { params: Promise<{ voucherNo: string }> }) {
  const { voucherNo } = await params;
  return (
    <RequireBuyer next={`/account/vouchers/${encodeURIComponent(voucherNo)}`}>
      <div className="mx-auto max-w-2xl">
        <VoucherDetailView voucherNo={voucherNo} />
      </div>
    </RequireBuyer>
  );
}
