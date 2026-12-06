"use client";

import { lineAttrText } from "@/lib/trade";
import { ApiError } from "@yuanyuan/api-client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { amount, track } from "@/lib/analytics";
import { useSession } from "@/lib/session";
import { children, data, findAction, messagesFor, qualifyingItemsHref, toAction, tradeApi, type Action, type MoneyData, type PageComponent, type PromoHintData } from "@/lib/trade";
import { usePage } from "@/lib/use-page";
import { LineAttrEditor, type AttrChoice } from "./line-attr-editor";
import { Messages, MoneyText, QuantityStepper } from "./parts";
import { useTranslations } from "next-intl";
import { useSiteParams } from "@/components/site/site-params";
import { codeText, type Translator } from "@/i18n/types";

interface LineData {
  services?: { serviceOfferId: string; name?: string; mode?: string; unitPrice?: MoneyData; selected?: boolean }[];
  lineKey: string;
  cartItemId: string;
  offerId: string;
  title?: string;
  image?: string;
  saleAttrs?: string[];
  extAttrs?: Record<string, string>;
  attrOptions?: AttrChoice[];
  unresolvedAttrs?: string[];
  quantity: string;
  currentPrice?: MoneyData;
  addPrice?: MoneyData;
  priceDropped?: boolean;
  selected?: boolean;
  invalidReason?: string;
  maxPurchasable?: string;
}

/**
 * 购物车页（买家端 #5）：按店铺分组、勾选（单行 / 整店 / 全选）、改数量（防抖）、换规格、删除、清理失效、礼物留言与配送备注；
 * 每个操作一次请求，返回完整组件树，丢弃过期响应。未登录也可加购（游客购物车），去结算需要登录。
 */
export function CartView() {
  const t = useTranslations("trade.cartView");
  const { taxInclusive } = useSiteParams();
  const { page, setPage, run } = usePage();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const session = useSession();
  const router = useRouter();

  useEffect(() => {
    tradeApi.cart().then(setPage, setError);
  }, [setPage]);

  if (error && !page) return <ErrorState error={error} onRetry={() => tradeApi.cart().then(setPage, setError)} />;
  if (!page) return <PageSkeleton />;

  const apply = (actions: Action[]) =>
    run((seq) => tradeApi.cartActions(page.version ?? 0, seq, actions)).catch(setError);

  const shops = children(page, "page").filter((c) => c.type === "shopGroup");
  const invalid = page.components?.["invalid"];
  const summary = page.components?.["summary"];
  const s = data<{ selectedCount: number; itemAmount: MoneyData; estimatedSubtotal: MoneyData; saved: MoneyData; checkoutEnabled: boolean }>(summary);
  const empty = shops.length === 0 && !invalid;

  const checkout = async () => {
    // 会话还在查询（loading）时按钮禁用；查询失败（error）时不当作未登录，由后端 401 决定
    if (session.status === "anonymous") {
      router.push(`/login?next=${encodeURIComponent("/cart")}`);
      return;
    }
    const lines = shops
      .flatMap((g) => children(page, g.id ?? ""))
      .map((l) => data<LineData>(l))
      .filter((l) => l.selected);
    const ids = lines.map((l) => l.cartItemId);
    setBusy(true);
    try {
      const created = await tradeApi.createFromCart(ids);
      // 漏斗：结算页属于支付路由、不加载分析脚本，所以 begin_checkout 在购物车点“去结算”成功时记录（设计变更 iteration-4 #82）
      track("begin_checkout", {
        currency: s.estimatedSubtotal?.currency ?? "USD",
        value: amount(s.estimatedSubtotal?.amount),
        items: lines.map((l) => ({ item_id: l.offerId, price: amount(l.currentPrice?.amount), quantity: amount(l.quantity) })),
      });
      router.push(`/checkout?sid=${encodeURIComponent(created.sid ?? "")}`);
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };

  if (empty) {
    return <EmptyState title={t("yourCartIsEmpty")} description={t("itemsYouAddWillAppear")} action={{ label: t("continueShopping"), href: "/" }} />;
  }

  return (
    <div className="grid grid-cols-1 gap-6 lg:grid-cols-[minmax(0,1fr)_320px]">
      <section aria-label={t("cartItems")} className="space-y-6">
        <Messages messages={messagesFor(page, null)} />
        {error instanceof ApiError && <p role="alert" className="text-sm text-danger-600">{error.message}</p>}
        {shops.map((shop) => (
          <ShopGroup key={shop.id} page={page} shop={shop} apply={apply} />
        ))}
        {invalid && (
          <div className="space-y-3 rounded-lg border border-line p-4">
            <div className="flex items-center justify-between">
              <h2 className="font-semibold">{t("unavailableItems")}</h2>
              {findAction(invalid, "CLEAR_INVALID") && (
                <Button variant="ghost" onClick={() => apply([toAction(findAction(invalid, "CLEAR_INVALID")!)])}>{t("removeAll")}</Button>
              )}
            </div>
            {children(page, "invalid").map((l) => (
              <CartLine key={l.id} page={page} line={l} apply={apply} />
            ))}
          </div>
        )}
        <GiftMessage component={page.components?.["field:giftMessage"]} apply={apply} />
      </section>
      <aside aria-label={t("orderSummary")} className="h-fit space-y-3 rounded-lg border border-line p-4">
        <h2 className="text-lg font-semibold">{t("summary")}</h2>
        {findAction(summary, "SELECT_ALL") && (
          <label className="flex items-center gap-2 text-sm">
            <input
              type="checkbox"
              checked={findAction(summary, "SELECT_ALL")?.fixedParams?.selected === false}
              onChange={() => apply([toAction(findAction(summary, "SELECT_ALL")!)])}
            />{t("selectAll")}</label>
        )}
        <dl className="space-y-1 text-sm">
          <div className="flex justify-between">
            <dt>{t("items", { value: String(s.selectedCount ?? 0) })}</dt>
            <dd><MoneyText value={s.itemAmount} /></dd>
          </div>
          <div className="flex justify-between font-semibold">
            <dt>{t("estimatedSubtotal")}</dt>
            <dd data-testid="cart-subtotal"><MoneyText value={s.estimatedSubtotal} /></dd>
          </div>
          {s.saved && s.saved.amount !== "0.00" && (
            <div className="flex justify-between text-success-700">
              <dt>{t("youSave")}</dt>
              <dd><MoneyText value={s.saved} /></dd>
            </div>
          )}
        </dl>
        <p className="text-xs text-ink-muted">{taxInclusive ? t("shippingIsCalculated") : t("shippingAndTaxAreCalculated")}</p>
        <Button className="w-full" disabled={!s.checkoutEnabled || session.status === "loading"} loading={busy} onClick={checkout}>{t("checkOut")}</Button>
      </aside>
    </div>
  );
}

function ShopGroup({ page, shop, apply }: { page: NonNullable<ReturnType<typeof usePage>["page"]>; shop: PageComponent; apply: (a: Action[]) => void }) {
  const t = useTranslations("trade.cartView");
  const d = data<{ shopName?: string; deliveryNote?: string; promotionHints?: PromoHintData[] }>(shop);
  // 凑单提示（营销满减差额，文案已按页面语言解析，iteration-4 #331）
  const hints = (d.promotionHints ?? []).filter((h) => h.text);
  const select = findAction(shop, "SELECT_SHOP");
  const note = findAction(shop, "SET_FIELD");
  return (
    <div className="space-y-3 rounded-lg border border-line p-4">
      <div className="flex items-center gap-2">
        {select && (
          <input
            type="checkbox"
            aria-label={t("selectAllFrom", { shop: d.shopName ?? t("thisShop") })}
            checked={select.fixedParams?.selected === false}
            onChange={() => apply([toAction(select)])}
          />
        )}
        <h2 className="font-semibold">{d.shopName ?? t("storeName")}</h2>
      </div>
      {hints.length > 0 && (
        <ul className="space-y-1 text-sm text-success-700" aria-label={t("promotions")}>
          {hints.map((h) => {
            // 有活动 id 时链接到活动商品（搜索按活动筛选，变更 iteration-5 #760）；旧报价没有 id 不带链接
            const href = qualifyingItemsHref(h);
            return (
              <li key={h.text} data-testid="promo-hint">
                {h.text}
                {href && (
                  <>
                    {" "}
                    <Link className="font-medium text-brand-600 underline" href={href}>
                      {t("shopQualifyingItems")}
                    </Link>
                  </>
                )}
              </li>
            );
          })}
        </ul>
      )}
      {children(page, shop.id ?? "").map((l) => (
        <CartLine key={l.id} page={page} line={l} apply={apply} />
      ))}
      {note && <NoteField label={t("deliveryNote")} initial={d.deliveryNote ?? ""} onSave={(value) => apply([toAction(note, { value })])} />}
    </div>
  );
}

function CartLine({ page, line, apply }: { page: NonNullable<ReturnType<typeof usePage>["page"]>; line: PageComponent; apply: (a: Action[]) => void }) {
  const t = useTranslations("trade.cartView");
  const d = data<LineData>(line);
  const toggle = findAction(line, d.selected ? "UNSELECT" : "SELECT");
  const qty = findAction(line, "CHANGE_QTY");
  const remove = findAction(line, "REMOVE");
  const attrs = findAction(line, "CHANGE_LINE_ATTRS");
  const max = d.maxPurchasable ? Number.parseInt(d.maxPurchasable, 10) : undefined;
  return (
    <div className="flex gap-3 border-t border-line pt-3" data-testid={`line-${d.lineKey}`}>
      {toggle && (
        <input type="checkbox" aria-label={t("selectLine", { title: d.title ?? "" })} checked={!!d.selected} onChange={() => apply([toAction(toggle, { lineKeys: [d.lineKey] })])} />
      )}
      {/* 商品图来自对象存储，尺寸固定，不经 next/image */}
      {/* eslint-disable-next-line @next/next/no-img-element */}
      {d.image && <img src={d.image} alt="" width={72} height={72} className="h-18 w-18 shrink-0 rounded object-cover" />}
      <div className="min-w-0 flex-1 space-y-1">
        <p className="font-medium">{d.title}</p>
        {d.saleAttrs && d.saleAttrs.length > 0 && <p className="text-sm text-ink-muted">{d.saleAttrs.join(" · ")}</p>}
        {lineAttrText(d.extAttrs) && <p className="text-sm text-ink-muted">{lineAttrText(d.extAttrs)}</p>}
        {d.invalidReason ? (
          <p className="text-sm text-danger-600">{reasonText(d.invalidReason, t)}</p>
        ) : (
          <p className="text-sm">
            <MoneyText value={d.currentPrice} />
            {d.priceDropped && <span className="ml-2 text-success-700">{t("priceDropped")}</span>}
          </p>
        )}
        {attrs && (
          <LineAttrEditor
            key={JSON.stringify(d.extAttrs ?? {})}
            title={d.title}
            options={d.attrOptions}
            values={d.extAttrs}
            unresolved={d.unresolvedAttrs}
            onSave={(extAttrs) => apply([toAction(attrs, { extAttrs })])}
          />
        )}
        <Messages messages={messagesFor(page, line.id ?? "")} />
        <CartLineServices lineKey={d.lineKey} services={d.services} apply={apply} />
        <div className="flex items-center gap-3">
          {qty && (
            <QuantityStepper
              label={t("quantityFor", { title: d.title ?? "" })}
              value={Number.parseInt(d.quantity, 10)}
              max={max}
              onChange={(n) => apply([toAction(qty, { quantity: String(n) })])}
            />
          )}
          {remove && (
            <Button variant="ghost" onClick={() => apply([toAction(remove, { lineKeys: [d.lineKey] })])}>{t("remove")}</Button>
          )}
        </div>
      </div>
    </div>
  );
}

/** 服务作为主商品下的缩进行：可去掉或更换，数量跟随主商品（CHANGE_SERVICES，迭代 6 切片 6A）。 */
function CartLineServices({
  lineKey,
  services,
  apply,
}: {
  lineKey: string;
  services?: LineData["services"];
  apply: (a: Action[]) => unknown;
}) {
  const t = useTranslations("trade.cartView");
  if (!services || services.length === 0) return null;
  const optional = services.filter((s) => s.mode !== "INCLUDED" && s.selected).map((s) => s.serviceOfferId);
  return (
    <ul aria-label={t("services")} className="ml-4 space-y-1 text-sm">
      {services.map((s) => (
        <li key={s.serviceOfferId}>
          <label className="flex items-center gap-2">
            <input
              type="checkbox"
              aria-label={s.name}
              checked={s.selected}
              disabled={s.mode === "INCLUDED"}
              onChange={() =>
                apply([
                  {
                    type: "CHANGE_SERVICES",
                    lineKey,
                    serviceOfferIds: s.selected
                      ? optional.filter((x) => x !== s.serviceOfferId)
                      : [...optional, s.serviceOfferId],
                  },
                ])
              }
            />
            <span>
              {s.name}
              {s.mode === "INCLUDED" ? t("included") : s.unitPrice ? <> · <MoneyText value={s.unitPrice} /></> : null}
            </span>
          </label>
        </li>
      ))}
    </ul>
  );
}

function GiftMessage({ component, apply }: { component: PageComponent | undefined; apply: (a: Action[]) => void }) {
  const t = useTranslations("trade.cartView");
  const action = findAction(component, "SET_FIELD");
  if (!component || !action) return null;
  const d = data<{ value?: string }>(component);
  return <NoteField label={t("giftMessage")} initial={d.value ?? ""} onSave={(value) => apply([toAction(action, { value })])} />;
}

export function NoteField({ label, initial, onSave }: { label: string; initial: string; onSave: (value: string) => void }) {
  const [value, setValue] = useState(initial);
  const [synced, setSynced] = useState(initial);
  if (synced !== initial) {
    setSynced(initial);
    setValue(initial);
  }
  return (
    <label className="block text-sm">
      <span className="text-ink-muted">{label}</span>
      <input
        className="mt-1 w-full rounded border border-line px-2 py-1"
        maxLength={240}
        value={value}
        onChange={(e) => setValue(e.target.value)}
        onBlur={() => value !== initial && onSave(value)}
      />
    </label>
  );
}

/** 购物车失效短标签（后端 invalidReason 码 → trade.cartView.invalidReason.{码}；#299 展示标签由前端映射）。 */
export function reasonText(code: string, t: Translator<"trade.cartView">): string {
  return codeText(t, "invalidReason", code, t("invalidReason.DEFAULT"));
}
