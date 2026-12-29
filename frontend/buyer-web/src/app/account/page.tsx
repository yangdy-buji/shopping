import type { Metadata } from "next";
import { AccountOverview } from "@/components/account/account-overview";
import { RequireBuyer } from "@/components/account/require-buyer";
import { headers } from "next/headers";
import { getTranslations } from "next-intl/server";
import { canUseAlipayLogin, canUseWechatWebLogin } from "@/lib/device";
import { getSiteSettings } from "@/lib/site";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default async function AccountPage() {
  const [{ alipayLogin, wechatWebLogin, passkeyLogin }, h] = await Promise.all([getSiteSettings(), headers()]);
  const userAgent = h.get("user-agent") ?? "";
  const alipay = alipayLogin && canUseAlipayLogin({ userAgent });
  const wechat = wechatWebLogin && canUseWechatWebLogin({ userAgent });
  return (
    <RequireBuyer next="/account">
      <AccountOverview alipay={alipay} wechat={wechat} passkey={passkeyLogin} />
    </RequireBuyer>
  );
}
