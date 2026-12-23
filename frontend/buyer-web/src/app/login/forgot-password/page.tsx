import type { Metadata } from "next";
import { redirect } from "next/navigation";
import { Suspense } from "react";
import { ForgotPasswordForm } from "@/components/account/forgot-password-form";
import { PageSkeleton } from "@/components/ui/states";
import { getTranslations } from "next-intl/server";
import { getSiteSettings } from "@/lib/site";

// 登录方式随部署的站点设置，不能在构建时固化（同 /login）
export const dynamic = "force-dynamic";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.login.forgotPassword");
  return { title: t("metaTitle"), robots: { index: false } };
}

/** 只有开放密码登录的站点（中国站，cn-#88）有这一页，其他站点回登录页。 */
export default async function Page() {
  const { loginMethods } = await getSiteSettings();
  if (!loginMethods.includes("password")) redirect("/login");
  return (
    <Suspense fallback={<PageSkeleton />}>
      <ForgotPasswordForm />
    </Suspense>
  );
}
