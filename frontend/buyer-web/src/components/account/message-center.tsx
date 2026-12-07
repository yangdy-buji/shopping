"use client";

import Link from "next/link";
import { useCallback, useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { inboxApi, safeLink, type InboxPage } from "@/lib/inbox";
import { useLocale, useTranslations } from "next-intl";
import { formatDateTime } from "@/lib/format";

/**
 * 消息中心（买家端 #23；一期收尾 A3）：订单、物流、售后、券到期与客服回复的站内信，新到旧；可只看未读、单条已读（打开时）与全部已读。
 * 站内信保留 180 天。
 */
export function MessageCenter() {
  const t = useTranslations("account.messageCenter");
  const locale = useLocale();
  const [page, setPage] = useState(1);
  const [unreadOnly, setUnreadOnly] = useState(false);
  const [data, setData] = useState<InboxPage | null>(null);
  const [error, setError] = useState<unknown>();

  const fetchPage = useCallback(() => inboxApi.list(page, unreadOnly).then(setData).catch(setError), [page, unreadOnly]);
  const load = () => {
    setError(undefined);
    fetchPage();
  };

  useEffect(() => {
    fetchPage();
  }, [fetchPage]);

  const markOne = (id: string) => inboxApi.markRead([id]).then(load, () => undefined);
  const markAll = () => inboxApi.markAllRead().then(load, () => undefined);

  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!data) return <PageSkeleton />;
  const items = data.items ?? [];
  const total = Number(data.total ?? 0);
  const pages = Math.max(1, Math.ceil(total / 20));
  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-semibold">{t("messages")}</h1>
        <div className="flex items-center gap-4 text-sm">
          <label className="flex items-center gap-2">
            <input
              type="checkbox"
              className="h-5 w-5"
              checked={unreadOnly}
              onChange={(e) => {
                setPage(1);
                setUnreadOnly(e.target.checked);
              }}
            />{t("unreadOnly")}</label>
          <Button variant="secondary" onClick={markAll} disabled={items.every((i) => i.read)}>{t("markAllAsRead")}</Button>
        </div>
      </div>
      {items.length === 0 ? (
        <p className="text-ink-muted" data-testid="inbox-empty">
          {unreadOnly ? t("youHaveNoUnreadMessages") : t("youHaveNoMessagesYet")}
        </p>
      ) : (
        <ul className="divide-y divide-line vs-card" aria-label={t("messages")}>
          {items.map((m) => {
            const link = safeLink(m.link);
            return (
              <li key={m.id} className="space-y-1 p-4" data-read={m.read ? "true" : "false"}>
                <div className="flex flex-wrap items-baseline justify-between gap-2">
                  <p className={m.read ? "font-medium text-ink-muted" : "font-semibold"}>
                    {!m.read && <span className="sr-only">{t("unread")}</span>}
                    {m.title}
                  </p>
                  <time className="text-xs text-ink-muted" dateTime={m.createdAt}>
                    {formatDateTime(m.createdAt, locale)}
                  </time>
                </div>
                <p className="text-sm">{m.body}</p>
                <div className="flex gap-4 text-sm">
                  {link && (
                    <Link href={link} className="text-brand-600 underline" onClick={() => !m.read && markOne(m.id!)}>{t("viewDetails")}</Link>
                  )}
                  {!m.read && (
                    <button type="button" className="underline" onClick={() => markOne(m.id!)}>{t("markAsRead")}</button>
                  )}
                </div>
              </li>
            );
          })}
        </ul>
      )}
      {pages > 1 && (
        <nav aria-label={t("pagination")} className="flex items-center gap-3 text-sm">
          <Button variant="secondary" disabled={page <= 1} onClick={() => setPage((p) => p - 1)}>{t("previous")}</Button>
          <span>{t("pageOf", { page: String(page), pages: String(pages) })}
          </span>
          <Button variant="secondary" disabled={page >= pages} onClick={() => setPage((p) => p + 1)}>{t("next")}</Button>
        </nav>
      )}
    </div>
  );
}
