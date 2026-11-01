import type { Metadata } from "next";
import { Suspense } from "react";
import { RevokeDevice } from "@/components/account/revoke-device";
import { PageSkeleton } from "@/components/ui/states";

export const metadata: Metadata = { title: "Sign out a device", robots: { index: false } };

export default function RevokeDevicePage() {
  return (
    <Suspense fallback={<PageSkeleton />}>
      <RevokeDevice />
    </Suspense>
  );
}
