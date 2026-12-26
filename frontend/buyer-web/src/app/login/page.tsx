import type { Metadata } from "next";
import { Suspense } from "react";
import { LoginForm } from "@/components/account/login-form";
import { AlipayBindForm } from "@/components/account/alipay-bind-form";
import { PhoneLoginForm } from "@/components/account/phone-login-form";
import { PageSkeleton } from "@/components/ui/states";
import { getTranslations } from "next-intl/server";
import { headers } from "next/headers";
import { canUseAlipayLogin } from "@/lib/device";
import { getSiteSettings } from "@/lib/site";

// 登录方式随部署的站点设置（cn-#27），不能在构建时固化（构建时后端不可用会落到美国站缺省）
export const dynamic = "force-dynamic";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.login");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default async function LoginPage({ searchParams }: { searchParams: Promise<{ wechat?: string; alipay?: string }> }) {
  // 登录方式是站点参数（cn-#27）：中国站手机号 + 密码为主（cn-#97），美国站邮箱验证码 + Google / Apple
  const [{ loginMethods, wechatBrowserLogin, alipayLogin }, h, { wechat, alipay }] = await Promise.all([getSiteSettings(), headers(), searchParams]);
  // 微信网页授权只在微信内置浏览器里有效（cn-#28）；公众号没配置时点了必失败，不显示（cn-#121）
  const userAgent = h.get("user-agent") ?? "";
  const inWechat = wechatBrowserLogin && /MicroMessenger/i.test(userAgent);
  // 支付宝（cn-#122）：没配齐时不显示；手机普通浏览器与微信里授权走不通，也不显示
  const alipayHere = alipayLogin && canUseAlipayLogin({ userAgent });
  if (alipayLogin && alipay === "bind") {
    return (
      <Suspense fallback={<PageSkeleton />}>
        <AlipayBindForm />
      </Suspense>
    );
  }
  return (
    <Suspense fallback={<PageSkeleton />}>
      {/* 微信首次登录回来绑定手机号（?wechat=bind）仍用原来的验证码表单 */}
      {loginMethods.includes("password") && wechat !== "bind" ? (
        <PhoneLoginForm sms={loginMethods.includes("phone-otp")} wechat={inWechat && loginMethods.includes("wechat")} alipay={alipayHere} />
      ) : (
        <LoginForm methods={loginMethods} inWechat={inWechat} />
      )}
    </Suspense>
  );
}
