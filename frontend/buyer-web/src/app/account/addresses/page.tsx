import type { Metadata } from "next";
import { AddressBook } from "@/components/account/address-book";
import { RequireBuyer } from "@/components/account/require-buyer";

export const metadata: Metadata = { title: "Your addresses", robots: { index: false } };

export default function AddressesPage() {
  return (
    <RequireBuyer next="/account/addresses">
      <AddressBook />
    </RequireBuyer>
  );
}
