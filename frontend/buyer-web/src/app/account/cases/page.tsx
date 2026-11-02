import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyCases } from "@/components/cs/cases";

export const metadata: Metadata = { title: "Your support requests", robots: { index: false } };

export default function MyCasesPage() {
  return (
    <RequireBuyer next="/account/cases">
      <div className="mx-auto max-w-3xl">
        <MyCases />
      </div>
    </RequireBuyer>
  );
}
