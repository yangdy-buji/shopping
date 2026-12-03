"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { accountApi, type SessionItem } from "@/lib/account";
import { notifySessionChanged } from "@/lib/session";
import { notifyCartChanged } from "@/lib/trade";
import { useSiteCountry } from "@/components/site/site-params";
import { ProfileForm } from "./profile-form";
import { SocialIdentities } from "./social-identities";
import { useTranslations } from "next-intl";

/** 账号概览：资料（显示名）、地址、券、客服、消息、改邮箱 / 隐私选择 / 注销入口、登录设备列表与远程登出、登出全部设备。 */
export function AccountOverview() {
  const t = useTranslations("account.accountOverview");
  const chinaSite = useSiteCountry() === "CN";
  const router = useRouter();
  const [sessions, setSessions] = useState<SessionItem[] | null>(null);
  const [error, setError] = useState<unknown>();
  const load = () => accountApi.sessions().then(setSessions).catch(setError);
  useEffect(() => {
    load();
  }, []);

  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!sessions) return <PageSkeleton />;
  return (
    <div className="space-y-8">
      <h1 className="text-2xl font-semibold">{t("yourAccount")}</h1>
      <section aria-labelledby="profile-h" className="space-y-2">
        <h2 id="profile-h" className="text-lg font-semibold">{t("profile")}</h2>
        <ProfileForm />
      </section>
      <section aria-labelledby="addr-h" className="space-y-2">
        <h2 id="addr-h" className="text-lg font-semibold">{t("addresses")}</h2>
        <a href="/account/addresses" className="underline">{t("manageYourAddresses")}</a>
      </section>
      <section aria-labelledby="pm-h" className="space-y-2">
        <h2 id="pm-h" className="text-lg font-semibold">{t("paymentMethods")}</h2>
        <a href="/account/payment-methods" className="underline">{t("manageSavedCards")}</a>
      </section>
      <section aria-labelledby="saved-h" className="space-y-2">
        <h2 id="saved-h" className="text-lg font-semibold">{t("favoritesRecentlyViewed")}</h2>
        <Link href="/account/favorites" className="underline">{t("yourFavoritesBackInStock")}</Link>
      </section>
      <section aria-labelledby="voucher-h" className="space-y-2">
        <h2 id="voucher-h" className="text-lg font-semibold">{t("vouchersDigitalCodes")}</h2>
        {chinaSite && (
          <>
            <Link href="/account/invoices" className="underline">{t("yourInvoices")}</Link>{" · "}
          </>
        )}
        <Link href="/account/vouchers" className="underline">{t("yourVouchers")}</Link>{" "}
        ·{" "}
        <Link href="/account/codes" className="underline">{t("yourDigitalCodes")}</Link>
      </section>
      <section aria-labelledby="coupon-h" className="space-y-2">
        <h2 id="coupon-h" className="text-lg font-semibold">{t("coupons")}</h2>
        <a href="/account/coupons" className="underline">{t("viewYourCoupons")}</a>{" "}
        ·{" "}
        <a href="/coupons" className="underline">{t("couponCenter")}</a>
      </section>
      <section aria-labelledby="cs-h" className="space-y-2">
        <h2 id="cs-h" className="text-lg font-semibold">{t("customerService")}</h2>
        <Link href="/account/cases" className="underline">{t("yourSupportRequests")}</Link>{" "}
        ·{" "}
        <Link href="/account/cases/new" className="underline">{t("contactUs")}</Link>
      </section>
      <section aria-labelledby="rev-h" className="space-y-2">
        <h2 id="rev-h" className="text-lg font-semibold">{t("reviews")}</h2>
        <Link href="/account/reviews" className="underline">{t("reviewYourPurchases")}</Link>
      </section>
      <section aria-labelledby="msg-h" className="space-y-2">
        <h2 id="msg-h" className="text-lg font-semibold">{t("messages")}</h2>
        <Link href="/account/messages" className="underline">{t("yourMessages")}</Link> ·{" "}
        <Link href="/account/recalls" className="underline">{t("recalledItems")}</Link>
      </section>
      <section aria-labelledby="sec-h" className="space-y-2">
        <h2 id="sec-h" className="text-lg font-semibold">{t("signInAndPrivacy")}</h2>
        <SocialIdentities />
        <Link href="/account/email" className="underline">{t("changeYourEmail")}</Link>{" "}
        ·{" "}
        <Link href="/account/notifications" className="underline">{t("emailPreferences")}</Link>{" "}
        ·{" "}
        <Link href="/privacy-choices" className="underline">{t("yourPrivacyChoices")}</Link>{" "}
        ·{" "}
        <Link href="/account/close" className="underline">{t("closeYourAccount")}</Link>
      </section>
      <section aria-labelledby="dev-h" className="space-y-3">
        <h2 id="dev-h" className="text-lg font-semibold">{t("signedInDevices")}</h2>
        <ul className="divide-y divide-line rounded-lg border border-line">
          {sessions.map((s) => (
            <li key={s.sessionId} className="flex items-center justify-between p-4">
              <div>
                <p className="font-medium">
                  {s.deviceLabel} {s.current && <span className="ml-2 text-xs text-ink-muted">{t("thisDevice")}</span>}
                </p>
                <p className="text-sm text-ink-muted">{t("signedIn")}{s.createdAt ? new Date(s.createdAt).toLocaleString("en-US") : ""}</p>
              </div>
              {!s.current && (
                <Button variant="secondary" onClick={() => accountApi.revokeSession(s.sessionId!).then(load)}>{t("signOut")}</Button>
              )}
            </li>
          ))}
        </ul>
        <Button variant="danger" onClick={() => accountApi.logoutAll().then(() => { notifySessionChanged(); notifyCartChanged(); router.push("/login"); })}>{t("signOutOfAllDevices")}</Button>
      </section>
    </div>
  );
}
