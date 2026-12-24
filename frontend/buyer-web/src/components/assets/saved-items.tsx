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
import { AssetCardView } from "./asset-card";
import { MAX_LOCAL_VIEWS } from "@/lib/recent-views";
import { useTranslations } from "next-intl";
import { codeText } from "@/i18n/types";

const PAGE_SIZE = 24;

const GRID = "grid grid-cols-2 gap-4 md:grid-cols-4";

/** 收藏与最近浏览（买家端 #18）：收藏（失效商品标灰）、到货提醒开关、最近浏览与清空（失效商品不展示，cn-#111）。 */
export function SavedItems() {
  const tg = useTranslations("common");
  const t = useTranslations("assets.savedItems");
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
            buyerAssetApi.recentViews(MAX_LOCAL_VIEWS),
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
      setNotice(errorMessage(e, tg("genericError")));
    }
  };

  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!favorites || !alerts || !views) return <PageSkeleton />;
  const totalPages = Math.max(1, Math.ceil((favorites.total ?? 0) / PAGE_SIZE));
  const favoriteItems = favorites.items ?? [];
  const alertItems = alerts.items ?? [];
  const viewItems = (views.items ?? []).filter((v) => v.product?.available).slice(0, PAGE_SIZE);

  return (
    <div className="space-y-10">
      <h1 className="text-2xl font-semibold">{t("favoritesRecentlyViewed")}</h1>
      {notice && (
        <p role="alert" className="text-sm text-danger-600">
          {notice}
        </p>
      )}

      <section aria-labelledby="fav-h" className="space-y-3">
        <h2 id="fav-h" className="text-lg font-semibold">{t("favorites")}</h2>
        {favoriteItems.length === 0 ? (
          <EmptyState title={t("noFavoritesYet")} description={t("saveItemsYouLikeAnd")} />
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
                  >{t("remove")}</Button>
                </li>
              ))}
            </ul>
            {totalPages > 1 && (
              <nav aria-label={t("favoritesPages")} className="flex items-center gap-3 text-sm">
                <Button variant="secondary" disabled={page <= 1} onClick={() => setPage(page - 1)}>{t("previous")}</Button>
                <span>{t("pageOf", { page: String(page), totalPages: String(totalPages) })}
                </span>
                <Button variant="secondary" disabled={page >= totalPages} onClick={() => setPage(page + 1)}>{t("next")}</Button>
              </nav>
            )}
          </>
        )}
      </section>

      <section aria-labelledby="alert-h" className="space-y-3">
        <h2 id="alert-h" className="text-lg font-semibold">{t("backInStockAlerts")}</h2>
        {alertItems.length === 0 ? (
          <p className="text-sm text-ink-muted">{t("onAnOutOfStock")}</p>
        ) : (
          <ul className={GRID}>
            {alertItems.map((a) => (
              <li key={a.offerId} className="space-y-2">
                {a.product && <AssetCardView card={a.product} />}
                <p className="text-sm text-ink-muted">{codeText(t, "alertStatus", a.status, "")}</p>
                {a.status === "WAITING" && (
                  <Button
                    variant="ghost"
                    aria-label={`Cancel alert for ${a.product?.title ?? "item"}`}
                    onClick={() => act(() => buyerAssetApi.cancelStockAlert(a.offerId!))}
                  >{t("cancelAlert")}</Button>
                )}
              </li>
            ))}
          </ul>
        )}
      </section>

      <section aria-labelledby="recent-h" className="space-y-3">
        <div className="flex items-center justify-between">
          <h2 id="recent-h" className="text-lg font-semibold">{t("recentlyViewed")}</h2>
          {(views.items ?? []).length > 0 && (
            <Button variant="ghost" onClick={() => act(() => buyerAssetApi.clearViews())}>{t("clearHistory")}</Button>
          )}
        </div>
        {viewItems.length === 0 ? (
          <p className="text-sm text-ink-muted">{t("itemsYouViewShowUp")}</p>
        ) : (
          <ul className={GRID}>
            {viewItems.map((v) => (
              <li key={v.product?.productId}>{v.product && <AssetCardView card={v.product} />}</li>
            ))}
          </ul>
        )}
        <p className="text-xs text-ink-muted">{t("weDontKeepThisHistory")}</p>
      </section>
    </div>
  );
}
