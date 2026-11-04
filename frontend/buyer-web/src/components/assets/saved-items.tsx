"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useCallback, useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import {
  buyerAssetApi,
  mergeLocalViews,
  type FavoritePage,
  type RecentViewList,
  type StockAlertPage,
} from "@/lib/buyer-assets";
import { GENERIC_ERROR } from "@/lib/copy";
import { AssetCardView } from "./asset-card";

const PAGE_SIZE = 24;
const ALERT_STATUS: Record<string, string> = {
  WAITING: "We'll email you when it's back",
  NOTIFIED: "We emailed you when it came back",
  CANCELLED: "Alert canceled: you unsubscribed from back-in-stock emails",
};

const GRID = "grid grid-cols-2 gap-4 md:grid-cols-4";

/** 收藏与最近浏览（买家端 #18）：收藏（失效商品标灰）、到货提醒开关、最近浏览与清空。 */
export function SavedItems() {
  const [favorites, setFavorites] = useState<FavoritePage | null>(null);
  const [alerts, setAlerts] = useState<StockAlertPage | null>(null);
  const [views, setViews] = useState<RecentViewList | null>(null);
  const [page, setPage] = useState(1);
  const [error, setError] = useState<unknown>();
  const [notice, setNotice] = useState<string | null>(null);

  const load = useCallback(
    () =>
      mergeLocalViews()
        .catch(() => undefined)
        .then(() =>
          Promise.all([
            buyerAssetApi.favorites(page, PAGE_SIZE),
            buyerAssetApi.stockAlerts(1, 50),
            buyerAssetApi.recentViews(24),
          ]),
        )
        .then(([f, a, v]) => {
          // 删掉最后一页的最后一件：退回前一页
          if ((f.items ?? []).length === 0 && page > 1) {
            setPage(page - 1);
            return;
          }
          setError(undefined);
          setFavorites(f);
          setAlerts(a);
          setViews(v);
        })
        .catch(setError),
    [page],
  );

  useEffect(() => {
    load();
  }, [load]);

  const act = async (action: () => Promise<unknown>) => {
    setNotice(null);
    try {
      await action();
      await load();
    } catch (e) {
      setNotice(errorMessage(e, GENERIC_ERROR));
    }
  };

  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!favorites || !alerts || !views) return <PageSkeleton />;
  const totalPages = Math.max(1, Math.ceil((favorites.total ?? 0) / PAGE_SIZE));
  const favoriteItems = favorites.items ?? [];
  const alertItems = alerts.items ?? [];
  const viewItems = views.items ?? [];

  return (
    <div className="space-y-10">
      <h1 className="text-2xl font-semibold">Favorites &amp; recently viewed</h1>
      {notice && (
        <p role="alert" className="text-sm text-danger-600">
          {notice}
        </p>
      )}

      <section aria-labelledby="fav-h" className="space-y-3">
        <h2 id="fav-h" className="text-lg font-semibold">
          Favorites
        </h2>
        {favoriteItems.length === 0 ? (
          <EmptyState title="No favorites yet" description="Save items you like and find them here." />
        ) : (
          <>
            <ul className={GRID}>
              {favoriteItems.map((f) => (
                <li key={f.product?.productId} className="space-y-2">
                  {f.product && <AssetCardView card={f.product} />}
                  <Button
                    variant="ghost"
                    aria-label={`Remove ${f.product?.title ?? "item"} from favorites`}
                    onClick={() => act(() => buyerAssetApi.removeFavorite(f.product!.productId!))}
                  >
                    Remove
                  </Button>
                </li>
              ))}
            </ul>
            {totalPages > 1 && (
              <nav aria-label="Favorites pages" className="flex items-center gap-3 text-sm">
                <Button variant="secondary" disabled={page <= 1} onClick={() => setPage(page - 1)}>
                  Previous
                </Button>
                <span>
                  Page {page} of {totalPages}
                </span>
                <Button variant="secondary" disabled={page >= totalPages} onClick={() => setPage(page + 1)}>
                  Next
                </Button>
              </nav>
            )}
          </>
        )}
      </section>

      <section aria-labelledby="alert-h" className="space-y-3">
        <h2 id="alert-h" className="text-lg font-semibold">
          Back-in-stock alerts
        </h2>
        {alertItems.length === 0 ? (
          <p className="text-sm text-ink-muted">
            On an out-of-stock item, choose &quot;Email me when it&apos;s back&quot; to get one email when it returns.
          </p>
        ) : (
          <ul className={GRID}>
            {alertItems.map((a) => (
              <li key={a.offerId} className="space-y-2">
                {a.product && <AssetCardView card={a.product} />}
                <p className="text-sm text-ink-muted">{ALERT_STATUS[a.status ?? ""] ?? ""}</p>
                {a.status === "WAITING" && (
                  <Button
                    variant="ghost"
                    aria-label={`Cancel alert for ${a.product?.title ?? "item"}`}
                    onClick={() => act(() => buyerAssetApi.cancelStockAlert(a.offerId!))}
                  >
                    Cancel alert
                  </Button>
                )}
              </li>
            ))}
          </ul>
        )}
      </section>

      <section aria-labelledby="recent-h" className="space-y-3">
        <div className="flex items-center justify-between">
          <h2 id="recent-h" className="text-lg font-semibold">
            Recently viewed
          </h2>
          {viewItems.length > 0 && (
            <Button variant="ghost" onClick={() => act(() => buyerAssetApi.clearViews())}>
              Clear history
            </Button>
          )}
        </div>
        {viewItems.length === 0 ? (
          <p className="text-sm text-ink-muted">Items you view show up here for 90 days.</p>
        ) : (
          <ul className={GRID}>
            {viewItems.map((v) => (
              <li key={v.product?.productId}>{v.product && <AssetCardView card={v.product} />}</li>
            ))}
          </ul>
        )}
        <p className="text-xs text-ink-muted">
          We don&apos;t keep this history if you turn off analytics in Cookie settings.
        </p>
      </section>
    </div>
  );
}
