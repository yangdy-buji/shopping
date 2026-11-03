import type { Metadata } from "next";
import { CloseAccount } from "@/components/account/close-account";
import { RequireBuyer } from "@/components/account/require-buyer";

export const metadata: Metadata = { title: "Close your account", robots: { index: false } };

export default function CloseAccountPage() {
  return (
    <RequireBuyer next="/account/close">
      <CloseAccount />
    </RequireBuyer>
  );
}
