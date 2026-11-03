"use client";

import { useRouter } from "next/navigation";
import { InboxBadge } from "@/components/account/inbox-badge";
import { accountApi } from "@/lib/account";
import { useSession } from "@/lib/session";

/** 页头账号入口：未登录显示 Sign in，登录后显示消息（未读角标）、名字与登出。 */
export function AccountNav() {
  const state = useSession();
  const router = useRouter();
  if (state.status !== "authenticated") {
    return (
      <a href="/login" className="text-sm text-ink-muted hover:text-ink">
        Sign in
      </a>
    );
  }
  return (
    <div className="flex items-center gap-4 text-sm">
      <InboxBadge />
      <a href="/account" className="text-ink hover:underline">
        Hi, {state.session.displayName}
      </a>
      <button className="text-ink-muted hover:text-ink" onClick={() => accountApi.logout().finally(() => { router.push("/"); router.refresh(); })}>
        Sign out
      </button>
    </div>
  );
}
