import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { VoucherDetailView } from "@/components/vouchers/vouchers";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.vouchers.voucherNo");
  return { title: t("metaTitle"), robots: { index: false } };
}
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
