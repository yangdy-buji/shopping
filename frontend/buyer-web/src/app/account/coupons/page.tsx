import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyCoupons } from "@/components/promotion/coupons";

export const metadata: Metadata = { title: "Your coupons", robots: { index: false } };

export default function MyCouponsPage() {
  return (
    <RequireBuyer next="/account/coupons">
      <div className="mx-auto max-w-3xl">
        <MyCoupons />
      </div>
    </RequireBuyer>
  );
}
