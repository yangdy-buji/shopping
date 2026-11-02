import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { ReturnDetailView } from "@/components/aftersale/returns-views";

export const metadata: Metadata = { title: "Return details", robots: { index: false } };
export const dynamic = "force-dynamic";

export default async function ReturnDetailPage({ params }: { params: Promise<{ aftersaleNo: string }> }) {
  const { aftersaleNo } = await params;
  return (
    <RequireBuyer next={`/returns/${encodeURIComponent(aftersaleNo)}`}>
      <ReturnDetailView aftersaleNo={aftersaleNo} />
    </RequireBuyer>
  );
}
