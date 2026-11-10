import type { Metadata } from "next";
import { PaymentMethods } from "@/components/account/payment-methods";
import { RequireBuyer } from "@/components/account/require-buyer";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.paymentMethods");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function PaymentMethodsPage() {
  return (
    <RequireBuyer next="/account/payment-methods">
      <div className="mx-auto max-w-3xl">
        <PaymentMethods />
      </div>
    </RequireBuyer>
  );
}
