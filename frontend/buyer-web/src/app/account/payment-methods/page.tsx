import type { Metadata } from "next";
import { PaymentMethods } from "@/components/account/payment-methods";
import { RequireBuyer } from "@/components/account/require-buyer";

export const metadata: Metadata = { title: "Payment methods", robots: { index: false } };

export default function PaymentMethodsPage() {
  return (
    <RequireBuyer next="/account/payment-methods">
      <div className="mx-auto max-w-3xl">
        <PaymentMethods />
      </div>
    </RequireBuyer>
  );
}
