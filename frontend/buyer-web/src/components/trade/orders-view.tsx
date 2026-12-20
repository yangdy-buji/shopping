"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { useRetry } from "@/lib/use-retry";
import {
  appendOrderPage,
  groupByParent,
  hasMoreOrders,
  statusText,
  tradeApi,
  type OrderPage,
} from "@/lib/trade";
import { MoneyText } from "./parts";
import { useLocale, useTranslations } from "next-intl";
import { formatDate } from "@/lib/format";

export { OrderDetailView } from "./order-detail-view";
export { RepayView } from "./repay-view";

/** 订单列表页签（交易 BuyerOrderTab）。 */
const TABS = ["ALL", "WAIT_PAY", "WAIT_SHIP", "SHIPPED", "COMPLETED", "AFTERSALE"] as const;
type OrderTab = (typeof TABS)[number];
/* 页签文案在 trade.ordersView.tabs.{码}；付款后取消的提示（冷静期外为“申请取消”，结果以是否已发货为准）与取消失败兜底文案
 * 在 cancelRequested / cancelFailed，详情页两处取消共用。 */

/**
 * 订单列表（买家端 #10）：一次付款（父单）展示为一张订单卡片，卡片内按子单列出商品与各自状态；卡片状态取进度最靠前的子单；
 * 可执行操作原样来自后端（OrderActionPolicy）。
 */
export function OrdersView() {
  const tt = useTranslations("lib.trade");
  const tr = useTranslations("trade.ordersView");
  const locale = useLocale();
  const [tab, setTab] = useState<OrderTab>("ALL");
  const [page, setPage] = useState<OrderPage | null>(null);
  const [error, setError] = useState<unknown>(null);
  // 加载更多（全局 review H11）：page 里累积已加载的各页；切换页签回到第一页
  const [loadingMore, setLoadingMore] = useState(false);
  const [moreError, setMoreError] = useState<unknown>(null);
  const [exhausted, setExhausted] = useState(false);
  const currentTab = useRef(tab);
  const [attempt, retry] = useRetry(() => setError(null));

  useEffect(() => {
    currentTab.current = tab;
    // 快速切换页签时丢弃旧页签晚到的响应，避免覆盖当前页签
    let stale = false;
    tradeApi.orders(tab).then(
      (p) => !stale && setPage(p),
      (e) => !stale && setError(e),
    );
    return () => {
      stale = true;
    };
  }, [tab, attempt]);

  const loadMore = async () => {
    if (!page || loadingMore) return;
    const forTab = tab;
    setLoadingMore(true);
    setMoreError(null);
    try {
      const next = await tradeApi.orders(forTab, (page.page ?? 1) + 1);
      if (currentTab.current !== forTab) return; // 加载期间切了页签：丢弃
      setExhausted((next.items ?? []).length === 0);
      setPage((loaded) => (loaded ? appendOrderPage(loaded, next) : next));
    } catch (e) {
      // 已加载的订单保留，只在按钮旁提示，可再点一次重试
      if (currentTab.current === forTab) setMoreError(e);
    } finally {
      setLoadingMore(false);
    }
  };

  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">{tr("yourOrders")}</h1>
      <div role="tablist" className="flex flex-wrap gap-2">
        {TABS.map((code) => (
          <button
            key={code}
            role="tab"
            id={`orders-tab-${code}`}
            aria-controls="orders-panel"
            aria-selected={tab === code}
            className={tab === code ? "rounded border-b-2 border-brand-600 px-3 py-1 font-medium" : "px-3 py-1"}
            onClick={() => {
              setPage(null);
              setError(null); // 上一个页签加载失败后切换页签要能重新加载
              setMoreError(null);
              setExhausted(false);
              setTab(code);
            }}
          >
            {tr(`tabs.${code}`)}
          </button>
        ))}
      </div>
      <div role="tabpanel" id="orders-panel" aria-labelledby={`orders-tab-${tab}`}>
        {error ? (
          <ErrorState error={error} onRetry={retry} />
        ) : !page ? (
          <PageSkeleton />
        ) : (page.items ?? []).length === 0 ? (
          <EmptyState title={tr("noOrdersYet")} action={{ label: tr("startShopping"), href: "/" }} />
        ) : (
          <>
          <ul className="space-y-4">
            {groupByParent(page.items ?? []).map((g) => (
              <li key={g.parentOrderNo} className="vs-card p-4" data-testid={`order-${g.parentOrderNo}`}>
                <div className="flex flex-wrap items-baseline justify-between gap-2">
                  <p className="font-semibold">{statusText(g.status, tt)}</p>
                  <p className="text-sm text-ink-muted">
                    {g.cards[0]?.createdAt && (
                      <>{tr("placedOn", { date: formatDate(g.cards[0].createdAt, locale, { year: "numeric", month: "short", day: "numeric" }) })} · </>
                    )}
                    {tr("order", { parentOrderNo: g.parentOrderNo })}
                  </p>
                </div>
                {g.cards.map((c) => (
                  <div key={c.orderNo} className="mt-3 border-t border-line pt-3">
                    {g.cards.length > 1 && <p className="text-sm text-ink-muted">{c.statusText}</p>}
                    <ul className="text-sm">
                      {(c.lines ?? []).map((l) => (
                        <li key={l.itemId}>
                          {l.title} × {l.quantity}
                        </li>
                      ))}
                    </ul>
                    <div className="mt-2 flex items-center justify-between">
                      <MoneyText value={c.payAmount} />
                      <a className="text-sm text-brand-600 underline" href={`/orders/${encodeURIComponent(c.orderNo ?? "")}`}>{tr("viewDetails")}</a>
                    </div>
                  </div>
                ))}
                {g.status === "WAIT_PAY" && (
                  <Button asChild className="mt-3">
                    <a href={`/pay?parent=${encodeURIComponent(g.parentOrderNo)}`}>{tr("payNow")}</a>
                  </Button>
                )}
              </li>
            ))}
          </ul>
          {hasMoreOrders(page, exhausted) && (
            <div className="mt-4 space-y-2">
              {moreError ? <p role="alert" className="text-sm text-danger-600">{errorMessage(moreError, tr("showMoreFailed"))}</p> : null}
              <Button variant="secondary" loading={loadingMore} onClick={loadMore}>{tr("showMoreOrders")}</Button>
            </div>
          )}
          </>
        )}
      </div>
    </div>
  );
}
