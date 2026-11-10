import type { Metadata } from "next";
import { redirect } from "next/navigation";
import { RequireBuyer } from "@/components/account/require-buyer";
import { ComplaintForm } from "@/components/cs/complaint-form";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.cases.complaint");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

/** 发起投诉（迭代 5 切片 5D）：从订单详情进入，必须带订单号。 */
export default async function ComplaintPage({ searchParams }: { searchParams: Promise<{ orderNo?: string; offerId?: string }> }) {
  const { orderNo, offerId } = await searchParams;
  if (!orderNo) redirect("/orders");
  const q = `orderNo=${encodeURIComponent(orderNo)}${offerId ? `&offerId=${encodeURIComponent(offerId)}` : ""}`;
  return (
    <RequireBuyer next={`/account/cases/complaint?${q}`}>
      <div className="mx-auto max-w-2xl">
        <ComplaintForm orderNo={orderNo} offerId={offerId} />
      </div>
    </RequireBuyer>
  );
}
