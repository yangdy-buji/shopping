import type { Metadata } from "next";
import { MessageCenter } from "@/components/account/message-center";
import { RequireBuyer } from "@/components/account/require-buyer";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.messages");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function MessagesPage() {
  return (
    <RequireBuyer next="/account/messages">
      <MessageCenter />
    </RequireBuyer>
  );
}
