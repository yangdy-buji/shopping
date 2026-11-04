"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { accountApi, type SessionItem } from "@/lib/account";
import { SocialIdentities } from "./social-identities";

/** 账号概览：地址、券、客服、消息、改邮箱 / 隐私选择 / 注销入口、登录设备列表与远程登出、登出全部设备。 */
export function AccountOverview() {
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
      <h1 className="text-2xl font-semibold">Your account</h1>
      <section aria-labelledby="addr-h" className="space-y-2">
        <h2 id="addr-h" className="text-lg font-semibold">
          Addresses
        </h2>
        <a href="/account/addresses" className="underline">
          Manage your addresses
        </a>
      </section>
      <section aria-labelledby="pm-h" className="space-y-2">
        <h2 id="pm-h" className="text-lg font-semibold">
          Payment methods
        </h2>
        <a href="/account/payment-methods" className="underline">
          Manage saved cards
        </a>
      </section>
      <section aria-labelledby="saved-h" className="space-y-2">
        <h2 id="saved-h" className="text-lg font-semibold">
          Favorites &amp; recently viewed
        </h2>
        <Link href="/account/favorites" className="underline">
          Your favorites, back-in-stock alerts, and browsing history
        </Link>
      </section>
      <section aria-labelledby="voucher-h" className="space-y-2">
        <h2 id="voucher-h" className="text-lg font-semibold">
          Vouchers &amp; digital codes
        </h2>
        <Link href="/account/vouchers" className="underline">
          Your vouchers
        </Link>{" "}
        ·{" "}
        <Link href="/account/codes" className="underline">
          Your digital codes
        </Link>
      </section>
      <section aria-labelledby="coupon-h" className="space-y-2">
        <h2 id="coupon-h" className="text-lg font-semibold">
          Coupons
        </h2>
        <a href="/account/coupons" className="underline">
          View your coupons
        </a>{" "}
        ·{" "}
        <a href="/coupons" className="underline">
          Coupon center
        </a>
      </section>
      <section aria-labelledby="cs-h" className="space-y-2">
        <h2 id="cs-h" className="text-lg font-semibold">
          Customer service
        </h2>
        <Link href="/account/cases" className="underline">
          Your support requests
        </Link>{" "}
        ·{" "}
        <Link href="/account/cases/new" className="underline">
          Contact us
        </Link>
      </section>
      <section aria-labelledby="rev-h" className="space-y-2">
        <h2 id="rev-h" className="text-lg font-semibold">
          Reviews
        </h2>
        <Link href="/account/reviews" className="underline">
          Review your purchases
        </Link>
      </section>
      <section aria-labelledby="msg-h" className="space-y-2">
        <h2 id="msg-h" className="text-lg font-semibold">
          Messages
        </h2>
        <Link href="/account/messages" className="underline">
          Your messages
        </Link> ·{" "}
        <Link href="/account/recalls" className="underline">
          Recalled items
        </Link>
      </section>
      <section aria-labelledby="sec-h" className="space-y-2">
        <h2 id="sec-h" className="text-lg font-semibold">
          Sign-in and privacy
        </h2>
        <SocialIdentities />
        <Link href="/account/email" className="underline">
          Change your email
        </Link>{" "}
        ·{" "}
        <Link href="/account/notifications" className="underline">
          Email preferences
        </Link>{" "}
        ·{" "}
        <Link href="/privacy-choices" className="underline">
          Your privacy choices
        </Link>{" "}
        ·{" "}
        <Link href="/account/close" className="underline">
          Close your account
        </Link>
      </section>
      <section aria-labelledby="dev-h" className="space-y-3">
        <h2 id="dev-h" className="text-lg font-semibold">
          Signed-in devices
        </h2>
        <ul className="divide-y divide-line rounded-lg border border-line">
          {sessions.map((s) => (
            <li key={s.sessionId} className="flex items-center justify-between p-4">
              <div>
                <p className="font-medium">
                  {s.deviceLabel} {s.current && <span className="ml-2 text-xs text-ink-muted">(this device)</span>}
                </p>
                <p className="text-sm text-ink-muted">Signed in {s.createdAt ? new Date(s.createdAt).toLocaleString("en-US") : ""}</p>
              </div>
              {!s.current && (
                <Button variant="secondary" onClick={() => accountApi.revokeSession(s.sessionId!).then(load)}>
                  Sign out
                </Button>
              )}
            </li>
          ))}
        </ul>
        <Button variant="danger" onClick={() => accountApi.logoutAll().then(() => router.push("/login"))}>
          Sign out of all devices
        </Button>
      </section>
    </div>
  );
}
