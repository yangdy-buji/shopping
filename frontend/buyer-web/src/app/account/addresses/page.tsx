import type { Metadata } from "next";
import { AddressBook } from "@/components/account/address-book";
import { RequireBuyer } from "@/components/account/require-buyer";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.addresses");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function AddressesPage() {
  return (
    <RequireBuyer next="/account/addresses">
      <AddressBook />
    </RequireBuyer>
  );
}
