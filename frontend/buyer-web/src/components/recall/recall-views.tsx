"use client";

import { ApiError } from "@yuanyuan/api-client";
import Link from "next/link";
import { useCallback, useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { lineStatusText, recallApi, type RecallMyLine, type RecallNotice } from "@/lib/recall";
import { useSession } from "@/lib/session";
import { useTranslations, useLocale } from "next-intl";
import { codeText } from "@/i18n/types";
import { formatDate } from "@/lib/format";


function date(v: string | undefined, locale: string) {
  return formatDate(v, locale, { year: "numeric", month: "long", day: "numeric" });
}

/** 召回公告列表（公开）：进行中在前。 */
export function RecallList() {
  const locale = useLocale();
  const t = useTranslations("recall.recallViews");
  const [items, setItems] = useState<RecallNotice[] | null>(null);
  const [error, setError] = useState<unknown>();
  const fetchList = useCallback(() => recallApi.list().then(setItems).catch(setError), []);
  const load = () => {
    setError(undefined);
    fetchList();
  };
  useEffect(() => {
    fetchList();
  }, [fetchList]);
  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!items) return <PageSkeleton />;
  return (
    <div className="space-y-6">
      <h1 className="text-2xl font-semibold">{t("productSafetyRecalls")}</h1>
      <p className="text-ink-muted">{t.rich("ifYouBoughtARecalled", { link: (chunks) => <Link href="/account/recalls" className="underline">{chunks}</Link> })}
      </p>
      {items.length === 0 ? (
        <p data-testid="recalls-empty">{t("thereAreNoProductRecalls")}</p>
      ) : (
        <ul className="divide-y divide-line rounded-lg border border-line" aria-label={t("recalls")}>
          {items.map((r) => (
            <li key={r.recallNo} className="space-y-1 p-4">
              <Link href={`/recalls/${r.recallNo}`} className="font-semibold underline">
                {r.title}
              </Link>
              <p className="text-sm text-ink-muted">
                {r.status === "CLOSED" ? t("closed") : ""}{t("announcedRemedy", { openedAt: date(r.openedAt, locale), value: codeText(t, "remedyLabel", r.remedy) })}
              </p>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/** 召回公告详情（公开）+ 登录买家受影响的商品与领取入口。 */
export function RecallNoticeView({ recallNo }: { recallNo: string }) {
  const locale = useLocale();
  const trc = useTranslations("lib.recall");
  const t = useTranslations("recall.recallViews");
  const [notice, setNotice] = useState<RecallNotice | null>(null);
  const [error, setError] = useState<unknown>();
  const fetchNotice = useCallback(() => recallApi.notice(recallNo).then(setNotice).catch(setError), [recallNo]);
  const load = () => {
    setError(undefined);
    fetchNotice();
  };
  useEffect(() => {
    fetchNotice();
  }, [fetchNotice]);
  if (error) {
    if (error instanceof ApiError && error.status === 404) {
      return <p role="alert">{t("weCouldntFindThisRecall")}</p>;
    }
    return <ErrorState error={error} onRetry={load} />;
  }
  if (!notice) return <PageSkeleton />;
  return (
    <article className="space-y-6">
      <header className="space-y-2">
        <p className="text-sm font-semibold uppercase tracking-wide text-danger-600">
          {notice.status === "CLOSED" ? t("recallClosed") : t("productSafetyRecall")}
        </p>
        <h1 className="text-2xl font-semibold">{notice.title}</h1>
        <p className="text-sm text-ink-muted">{t("announced", { openedAt: date(notice.openedAt, locale) })}
          {notice.cpscRef ? t("cpscRef", { ref: notice.cpscRef }) : ""}
        </p>
      </header>
      <section className="rounded-lg border border-danger-600 p-4" aria-labelledby="hazard-h">
        <h2 id="hazard-h" className="font-semibold">{t("hazard")}</h2>
        <p>{notice.hazard}</p>
      </section>
      <section aria-labelledby="remedy-h" className="space-y-2">
        <h2 id="remedy-h" className="text-lg font-semibold">{t("remedy", { value: codeText(t, "remedyLabel", notice.remedy) })}
        </h2>
        <p>{codeText(trc, "remedy", notice.remedy ? `${notice.remedy}.description` : null, "")}</p>
        <p className="whitespace-pre-wrap">{notice.noticeText}</p>
        {notice.noticeUrl && (
          <p>
            <a href={notice.noticeUrl} className="underline" target="_blank" rel="noopener noreferrer">{t("readTheOfficialRecallNotice")}</a>
          </p>
        )}
      </section>
      {(notice.products ?? []).length > 0 && (
        <section aria-labelledby="products-h" className="space-y-2">
          <h2 id="products-h" className="text-lg font-semibold">{t("recalledProducts")}</h2>
          <ul className="list-disc pl-6">
            {(notice.products ?? []).map((p) => (
              <li key={p.productId}>{p.title}</li>
            ))}
          </ul>
        </section>
      )}
      <MyRecallItems recallNo={recallNo} />
    </article>
  );
}

/** 我受召回影响的商品与领取补救（只按后端 claimable 显示按钮）。recallNo 为空时列出全部召回。 */
export function MyRecallItems({ recallNo }: { recallNo?: string }) {
  const trc = useTranslations("lib.recall");
  const t = useTranslations("recall.recallViews");
  const session = useSession();
  const [lines, setLines] = useState<RecallMyLine[] | null>(null);
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState<string>();
  const [claimError, setClaimError] = useState<string>();
  const fetchMine = useCallback(() => recallApi.mine(recallNo).then(setLines).catch(setError), [recallNo]);
  const load = () => {
    setError(undefined);
    fetchMine();
  };
  useEffect(() => {
    if (session.status === "authenticated") fetchMine();
  }, [session.status, fetchMine]);

  if (session.status === "loading") return null;
  if (session.status !== "authenticated") {
    return (
      <section aria-labelledby="mine-h" className="space-y-2">
        <h2 id="mine-h" className="text-lg font-semibold">{t("yourItems")}</h2>
        <p>
          {t.rich("signInToSeeWhether", { link: (chunks) => <Link
            href={`/login?next=${encodeURIComponent(recallNo ? `/recalls/${recallNo}` : "/account/recalls")}`}
            className="underline"
          >{chunks}</Link> })}</p>
      </section>
    );
  }
  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!lines) return <PageSkeleton />;

  const claim = (line: RecallMyLine) => {
    const key = `${line.recallNo}:${line.itemId}`;
    setBusy(key);
    setClaimError(undefined);
    recallApi
      .claim(line.recallNo ?? "", line.itemId ?? "", line.remedy ?? "")
      .then(() => load())
      .catch((e: unknown) => setClaimError(e instanceof ApiError ? e.message : t("claimFailed")))
      .finally(() => setBusy(undefined));
  };

  return (
    <section aria-labelledby="mine-h" className="space-y-3">
      <h2 id="mine-h" className="text-lg font-semibold">{t("yourItems")}</h2>
      {claimError && (
        <p role="alert" className="text-danger-600">
          {claimError}
        </p>
      )}
      {lines.length === 0 ? (
        <p data-testid="recall-mine-empty">{t("noneOfYourOrdersInclude")}{recallNo ? t("thisRecalledItem") : t("aRecalledItem")}.</p>
      ) : (
        <ul className="divide-y divide-line rounded-lg border border-line" aria-label={t("yourRecalledItems")}>
          {lines.map((l) => {
            const key = `${l.recallNo}:${l.itemId}`;
            return (
              <li key={key} className="space-y-2 p-4">
                <p className="font-medium">{l.itemTitle}</p>
                <p className="text-sm text-ink-muted">{t.rich("order", { link: () => <Link href={`/orders/${l.orderNo}`} className="underline">
                    {l.orderNo}
                  </Link> })}
                  {!recallNo && (
                    <>
                      {" · "}
                      <Link href={`/recalls/${l.recallNo}`} className="underline">
                        {l.recallTitle}
                      </Link>
                    </>
                  )}
                </p>
                <p className="text-sm">{lineStatusText(l, trc)}</p>
                {l.claimable && (
                  <Button loading={busy === key} onClick={() => claim(l)}>
                    {codeText(trc, "remedy", l.remedy ? `${l.remedy}.action` : null, t("requestRemedy"))}
                  </Button>
                )}
                {l.aftersaleNo && !l.claimable && (
                  <Link href={`/returns/${l.aftersaleNo}`} className="text-sm underline">{t("trackYourRequest")}</Link>
                )}
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}
