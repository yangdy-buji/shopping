import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { ReturnsView } from "@/components/aftersale/returns-views";

export const metadata: Metadata = { title: "Returns & refunds", robots: { index: false } };
export const dynamic = "force-dynamic";

export default function ReturnsPage() {
  return (
    <RequireBuyer next="/returns">
      <ReturnsView />
    </RequireBuyer>
  );
}
