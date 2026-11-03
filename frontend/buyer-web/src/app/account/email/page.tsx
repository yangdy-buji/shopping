import type { Metadata } from "next";
import { EmailChange } from "@/components/account/email-change";
import { RequireBuyer } from "@/components/account/require-buyer";

export const metadata: Metadata = { title: "Change your email", robots: { index: false } };

export default function EmailChangePage() {
  return (
    <RequireBuyer next="/account/email">
      <EmailChange />
    </RequireBuyer>
  );
}
