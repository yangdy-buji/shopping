"use client";

import { ApiError } from "@yuanyuan/api-client";
import { useState } from "react";
import { itemParams, track } from "@/lib/analytics";
import { notifyCartChanged, tradeApi } from "@/lib/trade";
import { useTranslations } from "next-intl";

/** 加购被拒、需要回详情页补选的错误码：必选属性没选 / 取值失效（后端 LineAttrs.requireValid）。 */
const NEEDS_DETAIL = new Set(["TRADE_EXT_ATTR_REQUIRED", "TRADE_EXT_ATTR_INVALID"]);

/**
 * 列表卡一键加购（变更 iteration-5 #688；交易路径越短越容易成交）：数量 1，游客也可加（游客购物车）。
 * 只对单规格、有货的纯实物商品显示（判定在 {@link quickAddMode}）；多规格显示“Choose options”去详情页。
 * 加购后按钮短暂显示“Added”并给出“View cart”，页头件数角标经 {@link notifyCartChanged} 立即刷新。
 * 商品有必选的买家属性（如礼品装箱单）时后端拒绝加购，这时直接去详情页补选。
 */
export function CardQuickAdd({
  offerId,
  href,
  title,
  price,
}: {
  offerId: string;
  href: string;
  title: string;
  /** 埋点 add_to_cart 的单价。 */
  price?: { amount?: string; currency?: string } | null;
}) {
  const t = useTranslations("catalog.cardQuickAdd");
  const [state, setState] = useState<"idle" | "busy" | "added" | "failed">("idle");

  const add = async () => {
    setState("busy");
    try {
      await tradeApi.addToCart(offerId, "1");
      track("add_to_cart", itemParams(offerId, price ?? undefined, 1));
      notifyCartChanged();
      setState("added");
    } catch (e) {
      if (e instanceof ApiError && NEEDS_DETAIL.has(e.code)) {
        // 整页跳转：卡片也在没有 App Router 上下文的地方渲染（同收藏按钮）
        window.location.href = href;
        return;
      }
      setState("failed");
    }
  };

  return (
    <div className="flex flex-wrap items-center gap-x-3 gap-y-1 pt-1">
      <button
        type="button"
        onClick={add}
        disabled={state === "busy"}
        aria-label={t("addLabel", { title })}
        data-testid="card-quick-add"
        className="inline-flex h-10 items-center rounded-full border border-brand-600 px-4 text-sm font-semibold text-brand-700 transition-colors duration-150 hover:bg-brand-600 hover:text-white disabled:opacity-60"
      >
        {state === "added" ? t("added") : t("add")}
      </button>
      <span role="status" className="text-sm">
        {state === "added" && (
          <a className="text-brand-600 underline" href="/cart">
            {t("viewCart")}
          </a>
        )}
        {state === "failed" && <span className="text-danger-600">{t("addFailed")}</span>}
      </span>
    </div>
  );
}

/** 卡片该显示什么：一键加购 / 选规格 / 都不显示（无货、多卖家、含非实物、缺 offer）。 */
export function quickAddMode(item: {
  lowestOfferId?: string;
  inStock?: boolean;
  variantCount?: number;
  offerCount?: number;
  fulfillmentTypes?: string[];
}): "add" | "options" | null {
  if (!item.inStock || !item.lowestOfferId) return null;
  // 服务券、数字凭证的购买前条款（不可退、查看后不退）须在详情页看到，不在列表直接加购
  const physicalOnly = (item.fulfillmentTypes ?? []).length > 0 && item.fulfillmentTypes!.every((f) => f === "PHYSICAL");
  if (!physicalOnly) return null;
  if ((item.variantCount ?? 1) > 1) return "options";
  if ((item.offerCount ?? 1) > 1) return null;
  return "add";
}
