import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { ServiceOrderView } from "@/components/services/services";

export const metadata: Metadata = { title: "Your service appointment", robots: { index: false } };

export default async function ServiceOrderPage({ params }: { params: Promise<{ workOrderNo: string }> }) {
  const { workOrderNo } = await params;
  return (
    <RequireBuyer next={`/account/services/${encodeURIComponent(workOrderNo)}`}>
      <div className="mx-auto max-w-3xl">
        <ServiceOrderView workOrderNo={workOrderNo} />
      </div>
    </RequireBuyer>
  );
}
