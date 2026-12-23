import type { Metadata } from "next";
import { Suspense } from "react";
import { PasswordSettings } from "@/components/account/password-settings";
import { RequireBuyer } from "@/components/account/require-buyer";
import { PageSkeleton } from "@/components/ui/states";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.password");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function PasswordPage() {
  return (
    <RequireBuyer next="/account/password">
      <Suspense fallback={<PageSkeleton />}>
        <PasswordSettings />
      </Suspense>
    </RequireBuyer>
  );
}
