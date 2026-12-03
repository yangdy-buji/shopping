import type { Metadata } from "next";
import { Suspense } from "react";
import { LoginForm } from "@/components/account/login-form";
import { PageSkeleton } from "@/components/ui/states";
import { getTranslations } from "next-intl/server";
import { headers } from "next/headers";
import { getSiteSettings } from "@/lib/site";

// 登录方式随部署的站点设置（cn-#27），不能在构建时固化（构建时后端不可用会落到美国站缺省）
export const dynamic = "force-dynamic";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.login");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default async function LoginPage() {
  // 登录方式是站点参数（cn-#27）：中国站只有手机号验证码，美国站邮箱验证码 + Google / Apple
  const [{ loginMethods }, h] = await Promise.all([getSiteSettings(), headers()]);
  // 微信网页授权只在微信内置浏览器里有效（cn-#28）
  const inWechat = /MicroMessenger/i.test(h.get("user-agent") ?? "");
  return (
    <Suspense fallback={<PageSkeleton />}>
      <LoginForm methods={loginMethods} inWechat={inWechat} />
    </Suspense>
  );
}
