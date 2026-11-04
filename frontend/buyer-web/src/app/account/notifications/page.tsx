import type { Metadata } from "next";
import { NotificationPreferences } from "@/components/account/notification-preferences";
import { RequireBuyer } from "@/components/account/require-buyer";

export const metadata: Metadata = { title: "Email preferences", robots: { index: false } };

export default function NotificationPreferencesPage() {
  return (
    <RequireBuyer next="/account/notifications">
      <NotificationPreferences />
    </RequireBuyer>
  );
}
