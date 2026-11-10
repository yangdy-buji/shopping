import type { Metadata } from "next";
import { EmailChange } from "@/components/account/email-change";
import { RequireBuyer } from "@/components/account/require-buyer";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.email");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function EmailChangePage() {
  return (
    <RequireBuyer next="/account/email">
      <EmailChange />
    </RequireBuyer>
  );
}
