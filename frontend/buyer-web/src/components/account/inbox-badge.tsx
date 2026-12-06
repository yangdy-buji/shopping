"use client";

import Link from "next/link";
import { useEffect, useState } from "react";
import { badgeText, inboxApi } from "@/lib/inbox";
import { useTranslations } from "next-intl";

/** 顶栏“消息”入口与未读角标（登录后显示；挂载时与每 60 秒刷新）。 */
export function InboxBadge() {
  const tr = useTranslations("account.inboxBadge");
  const [unread, setUnread] = useState(0);

  useEffect(() => {
    let alive = true;
    const load = () =>
      inboxApi
        .unreadCount()
        .then((r) => alive && setUnread(Number(r.unread ?? 0)))
        .catch(() => undefined);
    load();
    const t = setInterval(load, 60_000);
    return () => {
      alive = false;
      clearInterval(t);
    };
  }, []);

  const text = badgeText(unread);
  return (
    <Link
      href="/account/messages"
      className="relative flex min-h-11 flex-1 items-center text-ink hover:text-brand-700 hover:no-underline"
      aria-label={text ? tr("messagesUnread", { text }) : tr("messages")}
      data-testid="inbox-link"
    >{tr("messages")}{text && (
        <span
          className="ml-1 inline-flex min-w-5 items-center justify-center rounded-full bg-danger-600 px-1.5 text-xs font-semibold text-white"
          aria-hidden="true"
          data-testid="inbox-badge"
        >
          {text}
        </span>
      )}
    </Link>
  );
}
