import type { Metadata } from "next";
import { AccountOverview } from "@/components/account/account-overview";
import { RequireBuyer } from "@/components/account/require-buyer";

export const metadata: Metadata = { title: "Your account", robots: { index: false } };

export default function AccountPage() {
  return (
    <RequireBuyer next="/account">
      <AccountOverview />
    </RequireBuyer>
  );
}
