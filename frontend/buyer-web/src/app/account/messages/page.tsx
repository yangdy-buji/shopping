import type { Metadata } from "next";
import { MessageCenter } from "@/components/account/message-center";
import { RequireBuyer } from "@/components/account/require-buyer";

export const metadata: Metadata = { title: "Messages", robots: { index: false } };

export default function MessagesPage() {
  return (
    <RequireBuyer next="/account/messages">
      <MessageCenter />
    </RequireBuyer>
  );
}
