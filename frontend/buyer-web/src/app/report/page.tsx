import type { Metadata } from "next";
import Link from "next/link";
import { ReportForm } from "@/components/cs/report-form";
import { REPORT_KINDS } from "@/lib/cs";

export const metadata: Metadata = {
  title: "Report an item or infringement",
  description: "Report a prohibited, unsafe or counterfeit item, or send a copyright or trademark notice.",
};
export const dynamic = "force-dynamic";

/** 举报与侵权通知（公开页面，游客可用；迭代 5 切片 5D）。商品页“Report an issue with this item”带 offerId 进入。 */
export default async function ReportPage({ searchParams }: { searchParams: Promise<{ offerId?: string; kind?: string }> }) {
  const { offerId, kind } = await searchParams;
  const validOffer = offerId && /^\d{1,19}$/.test(offerId) ? offerId : undefined;
  const validKind = REPORT_KINDS.some((k) => k.value === kind) ? kind : undefined;
  return (
    <div className="mx-auto max-w-3xl space-y-4">
      <h1 className="text-2xl font-semibold">Report an item or infringement</h1>
      <p className="text-sm text-ink-muted">
        Tell us about a prohibited, unsafe or counterfeit item, or send a copyright or trademark notice. For problems with your
        own order, please{" "}
        <Link className="underline" href="/orders">
          open the order
        </Link>{" "}
        and choose &quot;File a complaint&quot;. Read our{" "}
        <Link className="underline" href="/policies/intellectual-property">
          Intellectual Property Policy
        </Link>{" "}
        for what a notice must include.
      </p>
      <ReportForm offerId={validOffer} defaultKind={validKind} />
    </div>
  );
}
