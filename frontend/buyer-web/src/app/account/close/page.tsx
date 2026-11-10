import type { Metadata } from "next";
import { CloseAccount } from "@/components/account/close-account";
import { RequireBuyer } from "@/components/account/require-buyer";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.close");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function CloseAccountPage() {
  return (
    <RequireBuyer next="/account/close">
      <CloseAccount />
    </RequireBuyer>
  );
}
