import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyVouchers } from "@/components/vouchers/vouchers";

export const metadata: Metadata = { title: "Your vouchers", robots: { index: false } };

export default function MyVouchersPage() {
  return (
    <RequireBuyer next="/account/vouchers">
      <div className="mx-auto max-w-3xl">
        <MyVouchers />
      </div>
    </RequireBuyer>
  );
}
