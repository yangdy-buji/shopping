import type { Metadata } from "next";
import { AccountOverview } from "@/components/account/account-overview";
import { RequireBuyer } from "@/components/account/require-buyer";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function AccountPage() {
  return (
    <RequireBuyer next="/account">
      <AccountOverview />
    </RequireBuyer>
  );
}
