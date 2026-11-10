import type { Metadata } from "next";
import { Suspense } from "react";
import { RevokeDevice } from "@/components/account/revoke-device";
import { PageSkeleton } from "@/components/ui/states";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.sessions.revoke");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function RevokeDevicePage() {
  return (
    <Suspense fallback={<PageSkeleton />}>
      <RevokeDevice />
    </Suspense>
  );
}
