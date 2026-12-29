import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { PasskeySettings } from "@/components/account/passkey-settings";
import { RequireBuyer } from "@/components/account/require-buyer";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.passkeys");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function PasskeysPage() {
  return (
    <RequireBuyer next="/account/passkeys">
      <PasskeySettings />
    </RequireBuyer>
  );
}
