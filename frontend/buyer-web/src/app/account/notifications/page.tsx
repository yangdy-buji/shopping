import type { Metadata } from "next";
import { NotificationPreferences } from "@/components/account/notification-preferences";
import { RequireBuyer } from "@/components/account/require-buyer";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.notifications");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function NotificationPreferencesPage() {
  return (
    <RequireBuyer next="/account/notifications">
      <NotificationPreferences />
    </RequireBuyer>
  );
}
