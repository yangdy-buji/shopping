import type { Metadata } from "next";
import { NotificationPreferences } from "@/components/account/notification-preferences";
import { RequireBuyer } from "@/components/account/require-buyer";
import { getTranslations } from "next-intl/server";
import { getSiteSettings } from "@/lib/site";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.notifications");
  const chinaSite = (await getSiteSettings()).site.country === "CN";
  return { title: chinaSite ? t("metaTitleMessages") : t("metaTitle"), robots: { index: false } };
}

export default function NotificationPreferencesPage() {
  return (
    <RequireBuyer next="/account/notifications">
      <NotificationPreferences />
    </RequireBuyer>
  );
}
