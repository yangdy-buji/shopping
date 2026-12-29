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
import { useLocale, useTranslations } from "next-intl";
import { formatDateTime } from "@/lib/format";

const CARD = "vs-card p-5";
const CARD_TITLE = "text-lg font-bold";
const LINKS = "mt-2 flex flex-col";
const LINK = "inline-flex min-h-9 items-center font-medium text-brand-600 hover:text-brand-700 hover:underline";

/** 账号概览：资料（显示名）、地址、券、客服、消息、改邮箱 / 隐私选择 / 注销入口、登录设备列表与远程登出、登出全部设备。alipay、wechat：可以绑定支付宝、微信登录（cn-#122、cn-#129）；passkey：本站开放指纹 / 面容登录（cn-#152）。 */
export function AccountOverview({ alipay = false, wechat = false, passkey = false }: { alipay?: boolean; wechat?: boolean; passkey?: boolean }) {
  const t = useTranslations("account.accountOverview");
  const locale = useLocale();
  const chinaSite = useSiteCountry() === "CN";
  const router = useRouter();
  const [sessions, setSessions] = useState<SessionItem[] | null>(null);
  const [error, setError] = useState<unknown>();
  const load = () => accountApi.sessions().then(setSessions).catch(setError);
  useEffect(() => {
    load();
  }, []);

  const leave = () => {
    notifySessionChanged();
    notifyCartChanged();
    router.push("/login");
  };

  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!sessions) return <PageSkeleton />;
  return (
    <div className="space-y-6">
      <h1 className="text-2xl font-bold md:text-[28px]">{t("yourAccount")}</h1>
      {/* 账户首页（走查 2026-12-06）：入口排成卡片，订单放在第一位；此前是一长串下划线链接，而且没有订单入口 */}
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
        <section aria-labelledby="orders-h" className={CARD}>
          <h2 id="orders-h" className={CARD_TITLE}>{t("orders")}</h2>
          <ul className={LINKS}>
            <li><Link href="/orders" className={LINK}>{t("yourOrders")}</Link></li>
            <li><Link href="/returns" className={LINK}>{t("returnsAndRefunds")}</Link></li>
          </ul>
        </section>
        <section aria-labelledby="addr-h" className={CARD}>
          <h2 id="addr-h" className={CARD_TITLE}>{t("addresses")}</h2>
          <ul className={LINKS}>
            <li><a href="/account/addresses" className={LINK}>{t("manageYourAddresses")}</a></li>
          </ul>
        </section>
        {/* 中国站只有微信支付、支付宝，没有存卡（cn-trial 走查 #20） */}
        {!chinaSite && (
          <section aria-labelledby="pm-h" className={CARD}>
            <h2 id="pm-h" className={CARD_TITLE}>{t("paymentMethods")}</h2>
            <ul className={LINKS}>
              <li><a href="/account/payment-methods" className={LINK}>{t("manageSavedCards")}</a></li>
            </ul>
          </section>
        )}
        <section aria-labelledby="saved-h" className={CARD}>
          <h2 id="saved-h" className={CARD_TITLE}>{t("favoritesRecentlyViewed")}</h2>
          <ul className={LINKS}>
            <li><Link href="/account/favorites" className={LINK}>{t("yourFavoritesBackInStock")}</Link></li>
          </ul>
        </section>
        <section aria-labelledby="coupon-h" className={CARD}>
          <h2 id="coupon-h" className={CARD_TITLE}>{t("coupons")}</h2>
          <ul className={LINKS}>
            <li><a href="/account/coupons" className={LINK}>{t("viewYourCoupons")}</a></li>
            <li><a href="/coupons" className={LINK}>{t("couponCenter")}</a></li>
          </ul>
        </section>
        <section aria-labelledby="voucher-h" className={CARD}>
          <h2 id="voucher-h" className={CARD_TITLE}>{t("vouchersDigitalCodes")}</h2>
          <ul className={LINKS}>
            {chinaSite && <li><Link href="/account/invoices" className={LINK}>{t("yourInvoices")}</Link></li>}
            <li><Link href="/account/vouchers" className={LINK}>{t("yourVouchers")}</Link></li>
            <li><Link href="/account/codes" className={LINK}>{t("yourDigitalCodes")}</Link></li>
          </ul>
        </section>
        <section aria-labelledby="cs-h" className={CARD}>
          <h2 id="cs-h" className={CARD_TITLE}>{t("customerService")}</h2>
          <ul className={LINKS}>
            <li><Link href="/account/cases" className={LINK}>{t("yourSupportRequests")}</Link></li>
            <li><Link href="/account/cases/new" className={LINK}>{t("contactUs")}</Link></li>
          </ul>
        </section>
        <section aria-labelledby="rev-h" className={CARD}>
          <h2 id="rev-h" className={CARD_TITLE}>{t("reviews")}</h2>
          <ul className={LINKS}>
            <li><Link href="/account/reviews" className={LINK}>{t("reviewYourPurchases")}</Link></li>
          </ul>
        </section>
        <section aria-labelledby="msg-h" className={CARD}>
          <h2 id="msg-h" className={CARD_TITLE}>{t("messages")}</h2>
          <ul className={LINKS}>
            <li><Link href="/account/messages" className={LINK}>{t("yourMessages")}</Link></li>
            <li><Link href="/account/recalls" className={LINK}>{t("recalledItems")}</Link></li>
          </ul>
        </section>
      </div>
      <div className="grid gap-4 lg:grid-cols-2">
        <section aria-labelledby="profile-h" className={`${CARD} space-y-3`}>
          <h2 id="profile-h" className={CARD_TITLE}>{t("profile")}</h2>
          <ProfileForm />
        </section>
        <section aria-labelledby="sec-h" className={`${CARD} space-y-3`}>
          <h2 id="sec-h" className={CARD_TITLE}>{t("signInAndPrivacy")}</h2>
          <SocialIdentities alipay={alipay} wechat={wechat} />
          <ul className={LINKS}>
            {chinaSite && <li><Link href="/account/password" className={LINK}>{t("signInPassword")}</Link></li>}
            {passkey && <li><Link href="/account/passkeys" className={LINK}>{t("passkeys")}</Link></li>}
            {/* 中国站用手机号 / 微信登录，没有邮箱可改；通知走短信与站内信（cn-trial 复测 #26） */}
            {!chinaSite && <li><Link href="/account/email" className={LINK}>{t("changeYourEmail")}</Link></li>}
            <li><Link href="/account/notifications" className={LINK}>{chinaSite ? t("messageSettings") : t("emailPreferences")}</Link></li>
            {/* 隐私选择页按美国州法写（cn-#76）：中国站不放入口，个人信息权利见页脚的隐私政策 */}
            {!chinaSite && <li><Link href="/privacy-choices" className={LINK}>{t("yourPrivacyChoices")}</Link></li>}
            <li><Link href="/account/close" className={LINK}>{t("closeYourAccount")}</Link></li>
          </ul>
        </section>
      </div>
      <section aria-labelledby="dev-h" className={`${CARD} space-y-3`}>
        <h2 id="dev-h" className={CARD_TITLE}>{t("signedInDevices")}</h2>
        <ul className="divide-y divide-line vs-box">
          {sessions.map((s) => (
            <li key={s.sessionId} className="flex items-center justify-between gap-3 p-4">
              <div>
                <p className="font-medium">
                  {s.deviceLabel} {s.current && <span className="ml-2 text-xs text-ink-muted">{t("thisDevice")}</span>}
                </p>
                <p className="text-sm text-ink-muted">{t("signedIn")}{formatDateTime(s.createdAt, locale)}</p>
              </div>
              {!s.current && (
                <Button variant="secondary" onClick={() => accountApi.revokeSession(s.sessionId!).then(load)}>{t("signOut")}</Button>
              )}
            </li>
          ))}
        </ul>
        <div className="flex flex-wrap gap-3">
          {/* 手机页头没有账户菜单，登出本设备的入口放在这里 */}
          <Button variant="secondary" onClick={() => accountApi.logout().finally(leave)}>{t("signOutThisDevice")}</Button>
          <Button variant="danger" onClick={() => accountApi.logoutAll().then(leave)}>{t("signOutOfAllDevices")}</Button>
        </div>
      </section>
    </div>
  );
}
