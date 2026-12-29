import type { Metadata } from "next";
import { Suspense } from "react";
import { LoginForm } from "@/components/account/login-form";
import { PhoneLoginForm } from "@/components/account/phone-login-form";
import { SocialBindForm } from "@/components/account/social-bind-form";
import { PageSkeleton } from "@/components/ui/states";
import { getTranslations } from "next-intl/server";
import { headers } from "next/headers";
import { canUseAlipayLogin, canUseWechatWebLogin } from "@/lib/device";
import { getSiteSettings } from "@/lib/site";

// 登录方式随部署的站点设置（cn-#27），不能在构建时固化（构建时后端不可用会落到美国站缺省）
export const dynamic = "force-dynamic";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.login");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default async function LoginPage({ searchParams }: { searchParams: Promise<{ wechat?: string; alipay?: string }> }) {
  // 登录方式是站点参数（cn-#27）：中国站手机号 + 密码为主（cn-#97），美国站邮箱验证码 + Google / Apple
  const [{ loginMethods, wechatBrowserLogin, alipayLogin, wechatWebLogin, passkeyLogin }, h, { wechat, alipay }] = await Promise.all([getSiteSettings(), headers(), searchParams]);
  // 微信网页授权只在微信内置浏览器里有效（cn-#28）；公众号没配置时点了必失败，不显示（cn-#121）
  const userAgent = h.get("user-agent") ?? "";
  const inWechat = wechatBrowserLogin && /MicroMessenger/i.test(userAgent);
  // 支付宝（cn-#122）：没配齐时不显示；手机普通浏览器与微信里授权走不通，也不显示
  const alipayHere = alipayLogin && canUseAlipayLogin({ userAgent });
  // 微信扫码（cn-#129）：只在电脑浏览器显示；没配网站应用时不显示
  const wechatWeb = wechatWebLogin && loginMethods.includes("wechat") && canUseWechatWebLogin({ userAgent });
  // 首次登录回来绑定手机号：开放密码登录的站点可用短信或密码确认，其余站点的微信绑定仍用原来的验证码表单
  const bind = alipayLogin && alipay === "bind" ? "alipay" : wechat === "bind" && loginMethods.includes("wechat") && loginMethods.includes("password") ? "wechat" : undefined;
  if (bind) {
    return (
      <Suspense fallback={<PageSkeleton />}>
        <SocialBindForm provider={bind} />
      </Suspense>
    );
  }
  return (
    <Suspense fallback={<PageSkeleton />}>
      {loginMethods.includes("password") ? (
        <PhoneLoginForm sms={loginMethods.includes("phone-otp")} wechat={inWechat && loginMethods.includes("wechat")} alipay={alipayHere} wechatWeb={wechatWeb} passkey={passkeyLogin} />
      ) : (
        <LoginForm methods={loginMethods} inWechat={inWechat} />
      )}
    </Suspense>
  );
}
