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
 * 只对单规格、有货的纯实物商品显示（判定在 `lib/catalog.ts quickAddMode`）；多规格显示“Choose options”去详情页。
 * 加购后按钮短暂显示“Added”并给出“View cart”，页头件数角标经 {@link notifyCartChanged} 立即刷新。
 * 商品有必选的买家属性（如礼品装箱单）时后端拒绝加购，这时直接去详情页补选。
 * 读屏名称以可见文字开头再带商品名（“Add to cart: {title}”、加购后“Added: {title}”），满足 WCAG 2.5.3 Label in Name
 *（axe label-content-name-mismatch；iteration-5 #767）。
 */
export function CardQuickAdd({
  offerId,
  href,
  title,
  price,
  compact = false,
}: {
  offerId: string;
  href: string;
  title: string;
  /** 埋点 add_to_cart 的单价。 */
  price?: { amount?: string; currency?: string } | null;
  /** 中国站商品卡：圆形图标按钮，读屏名称不变（cn-#113）。 */
  compact?: boolean;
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

  if (compact) {
    return (
      <div className="flex flex-none flex-col items-end gap-1">
        <button
          type="button"
          onClick={add}
          disabled={state === "busy"}
          aria-label={state === "added" ? t("addedLabel", { title }) : t("addLabel", { title })}
          title={state === "added" ? t("added") : t("add")}
          data-testid="card-quick-add"
          className="flex h-10 w-10 items-center justify-center rounded-full border border-line-strong text-ink transition-colors duration-150 hover:border-brand-600 hover:bg-brand-600 hover:text-white disabled:opacity-60"
        >
          <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false">
            <path d={state === "added" ? "M5 12.5l4.5 4.5L19 7.5" : "M12 5v14M5 12h14"} />
          </svg>
        </button>
        <span role="status" className="text-xs">
          {state === "added" && (
            <a className="text-brand-700 underline underline-offset-4" href="/cart">
              {t("viewCart")}
            </a>
          )}
          {state === "failed" && <span className="text-danger-600">{t("addFailed")}</span>}
        </span>
      </div>
    );
  }

  return (
    <div className="mt-auto flex flex-wrap items-center gap-x-3 gap-y-1 pt-1">
      <button
        type="button"
        onClick={add}
        disabled={state === "busy"}
        aria-label={state === "added" ? t("addedLabel", { title }) : t("addLabel", { title })}
        data-testid="card-quick-add"
        className="inline-flex h-10 items-center rounded-full border-[1.5px] border-brand-600 bg-surface px-4 text-sm font-bold text-brand-700 transition-colors duration-150 hover:bg-brand-600 hover:text-white disabled:opacity-60"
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
