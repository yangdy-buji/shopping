"use client";

import { useEffect, useState } from "react";
import { AssetCardView } from "./asset-card";
import { buyerAssetApi, mergeLocalViews, viewsDeclined, type AssetCard } from "@/lib/buyer-assets";
import { clearLocalViews, MAX_LOCAL_VIEWS, readLocalViews, rememberLocalView } from "@/lib/recent-views";
import { useSession } from "@/lib/session";
import { useTranslations } from "next-intl";

/** 记录一次商品浏览（详情页是 ISR，只能在浏览器记录）：游客写本地，登录写账号；拒绝分析类同意时都不写。不渲染内容。 */
export function RecentViewTracker({ productId }: { productId: string }) {
  const session = useSession();
  const status = session.status;
  useEffect(() => {
    if (status === "loading" || status === "error") return;
    if (viewsDeclined(document.cookie)) {
      clearLocalViews();
      return;
    }
    if (status === "anonymous") {
      rememberLocalView(productId);
      return;
    }
    mergeLocalViews()
      .catch(() => undefined)
      .then(() => buyerAssetApi.recordView(productId))
      .catch(() => undefined);
  }, [status, productId]);
  return null;
}

const FLOOR_SIZE = 12;

/** 首页“最近浏览”楼层（买家端 #1）：游客取本地记录、登录取账号；没有记录时不显示。失效商品不展示：多取一些，过滤后再截到楼层件数（cn-#111）。 */
export function RecentlyViewedFloor({ title }: { title?: string }) {
  const t = useTranslations("assets.recentViews");
  const session = useSession();
  const status = session.status;
  const [cards, setCards] = useState<AssetCard[]>([]);

  useEffect(() => {
    if (status === "loading" || status === "error") return;
    let active = true;
    const load = async (): Promise<AssetCard[]> => {
      if (viewsDeclined(document.cookie)) {
        clearLocalViews();
        return [];
      }
      if (status === "anonymous") {
        const ids = readLocalViews()
          .slice(0, MAX_LOCAL_VIEWS)
          .map((v) => v.productId);
        return ids.length === 0 ? [] : ((await buyerAssetApi.productCards(ids)).items ?? []);
      }
      await mergeLocalViews().catch(() => undefined);
      const views = await buyerAssetApi.recentViews(MAX_LOCAL_VIEWS);
      return (views.items ?? []).flatMap((v) => (v.product ? [v.product] : []));
    };
    load()
      .then((c) => active && setCards(c.filter((card) => card.available).slice(0, FLOOR_SIZE)))
      .catch(() => undefined);
    return () => {
      active = false;
    };
  }, [status]);

  if (cards.length === 0) return null;
  return (
    <section aria-labelledby="recently-viewed-h" data-testid="recently-viewed">
      <h2 id="recently-viewed-h" className="mb-6 font-display text-[22px] font-extrabold tracking-tight md:text-[28px]">
        {title ?? t("recentlyViewed")}
      </h2>
      <ul className="grid grid-cols-2 gap-4 md:grid-cols-4 lg:grid-cols-6">
        {cards.map((c) => (
          <li key={c.productId}>
            <AssetCardView card={c} />
          </li>
        ))}
      </ul>
    </section>
  );
}
