"use client";

import { SelfOperatedTag } from "@/components/product/self-operated-tag";
import { lineAttrText } from "@/lib/trade";
import { ApiError } from "@yuanyuan/api-client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { amount, track } from "@/lib/analytics";
import { useSession } from "@/lib/session";
import { SITE_CURRENCY, children, data, findAction, messagesFor, notifyCartChanged, qualifyingItemsHref, toAction, tradeApi, type Action, type MoneyData, type PageComponent, type PageView, type PromoHintData } from "@/lib/trade";
import { productHref } from "@/lib/catalog";
import { usePage } from "@/lib/use-page";
import { LineAttrEditor, type AttrChoice } from "./line-attr-editor";
import { AcceptedPayments, ShippingEstimateBox } from "./shipping-estimate";
import { Messages, MoneyText, QuantityStepper } from "./parts";
import { useTranslations } from "next-intl";
import { useSiteParams } from "@/components/site/site-params";
import { codeText, type Translator } from "@/i18n/types";
import { freeShippingAmount, type StoreFreeShipping } from "@/lib/site";
import { SizedImage } from "@/components/ui/sized-image";

/** 刚删除的行（撤销时重新加购用）。 */
interface RemovedLine {
  title: string;
  offerId: string;
  quantity: string;
  serviceOfferIds: string[];
  extAttrs: Record<string, string>;
}
type RemoveLine = (line: LineData, action: Action) => void;

interface LineData {
  services?: { serviceOfferId: string; name?: string; mode?: string; unitPrice?: MoneyData; selected?: boolean }[];
  lineKey: string;
  cartItemId: string;
  offerId: string;
  /** 商品 id 与商品族 id（后端下发；商品已下线取不到商品族时 familyId 为空，这时行不带商品页链接）。 */
  productId?: string;
  familyId?: string | null;
  title?: string;
  image?: string;
  saleAttrs?: string[];
  extAttrs?: Record<string, string>;
  attrOptions?: AttrChoice[];
  unresolvedAttrs?: string[];
  quantity: string;
  currentPrice?: MoneyData;
  /** 行小计（现价 × 数量），后端给出（变更 iteration-5 #810）。 */
  lineAmount?: MoneyData;
  addPrice?: MoneyData;
  priceDropped?: boolean;
  selected?: boolean;
  invalidReason?: string;
  maxPurchasable?: string;
}

/** 游客点“Check out”登录后回到这里，自动继续结算。 */
const CHECKOUT_AFTER_LOGIN = "/cart?checkout=1";

/** 按购物车已勾选的行创建结算会话，返回结算页地址（购物车按钮与登录后自动继续共用）。 */
async function startCheckout(page: PageView): Promise<string> {
  const lines = children(page, "page")
    .filter((c) => c.type === "shopGroup")
    .flatMap((g) => children(page, g.id ?? ""))
    .map((l) => data<LineData>(l))
    .filter((l) => l.selected);
  if (lines.length === 0) return "/cart";
  const created = await tradeApi.createFromCart(lines.map((l) => l.cartItemId));
  const s = data<{ estimatedSubtotal?: MoneyData }>(page.components?.["summary"]);
  // 漏斗：结算页属于支付路由、不加载分析脚本，所以 begin_checkout 在购物车点“去结算”成功时记录（设计变更 iteration-4 #82）
  track("begin_checkout", {
    currency: s.estimatedSubtotal?.currency ?? SITE_CURRENCY,
    value: amount(s.estimatedSubtotal?.amount),
    items: lines.map((l) => ({ item_id: l.offerId, price: amount(l.currentPrice?.amount), quantity: amount(l.quantity) })),
  });
  return `/checkout?sid=${encodeURIComponent(created.sid ?? "")}`;
}

/**
 * 购物车页（买家端 #5）：按店铺分组、勾选（单行 / 整店 / 全选）、改数量（防抖）、换规格、删除、清理失效、礼物留言与配送备注；
 * 每个操作一次请求，返回完整组件树，丢弃过期响应。未登录也可加购（游客购物车），去结算需要登录。
 */
export function CartView({ freeShipping = null }: { freeShipping?: StoreFreeShipping | null } = {}) {
  const t = useTranslations("trade.cartView");
  const { taxInclusive, country } = useSiteParams();
  const china = country === "CN";
  const { page, setPage, run } = usePage();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  // 刚删除的那一行：给一次“撤销”（买家视角 review 2026-12-19：误删只能回商品页重新加购，cn-#86）
  const [removed, setRemoved] = useState<RemovedLine | null>(null);
  const session = useSession();
  const router = useRouter();

  useEffect(() => {
    tradeApi.cart().then(setPage, setError);
  }, [setPage]);

  // 从“Check out”去登录回来（/cart?checkout=1）：购物车与会话都就绪后自动继续结算一次；失败留在购物车显示原因
  const resumed = useRef(false);
  useEffect(() => {
    if (resumed.current || !page || session.status !== "authenticated") return;
    if (new URLSearchParams(window.location.search).get("checkout") !== "1") return;
    resumed.current = true;
    router.replace("/cart");
    startCheckout(page).then((href) => router.push(href), setError);
  }, [page, session.status, router]);

  if (error && !page) return <ErrorState error={error} onRetry={() => tradeApi.cart().then(setPage, setError)} />;
  if (!page) return <PageSkeleton />;

  // 改数量、删除、勾选后页头件数角标同步刷新（验收 2026-12-17：删到空车后角标仍显示 1）
  const apply = (actions: Action[]) =>
    run((seq, version) => tradeApi.cartActions(version, seq, actions)).then(
      (r) => {
        // 操作成功：清掉上一次失败留下的错误条（review 2026-12-19：原来只写不清）
        setError(null);
        notifyCartChanged();
        return r;
      },
      setError,
    );

  // 删除一行：成功后记下它的商品、数量、已选服务与定制属性，撤销时按这些重新加购
  const removeLine: RemoveLine = (d, action) => {
    const snapshot: RemovedLine = {
      title: d.title ?? "",
      offerId: d.offerId,
      quantity: d.quantity,
      serviceOfferIds: (d.services ?? []).filter((x) => x.selected).map((x) => x.serviceOfferId),
      extAttrs: d.extAttrs ?? {},
    };
    apply([action]).then((r) => {
      if (r) setRemoved(snapshot);
    });
  };
  const undoRemove = () => {
    if (!removed) return;
    const line = removed;
    setRemoved(null);
    tradeApi.addToCart(line.offerId, line.quantity, undefined, line.serviceOfferIds, line.extAttrs).then((next) => {
      setError(null);
      setPage(next);
      notifyCartChanged();
    }, setError);
  };
  const undoBar = removed && (
    <div role="status" data-testid="cart-undo" className="flex flex-wrap items-center justify-between gap-3 rounded-[var(--radius-card)] border border-line bg-surface px-4 py-3 text-[15px] md:px-6">
      <span>{t("removedLine", { title: removed.title })}</span>
      <Button variant="ghost" onClick={undoRemove}>{t("undo")}</Button>
    </div>
  );

  const shops = children(page, "page").filter((c) => c.type === "shopGroup");
  const invalid = page.components?.["invalid"];
  const summary = page.components?.["summary"];
  const s = data<{ selectedCount: number; itemAmount: MoneyData; estimatedSubtotal: MoneyData; saved: MoneyData; checkoutEnabled: boolean }>(summary);
  const empty = shops.length === 0 && !invalid;
  // 汇总件数按已勾选行的数量合计（1 件商品买 2 个 = 2 件），与行小计口径一致
  const selectedLines = shops
    .flatMap((g) => children(page, g.id ?? ""))
    .map((l) => data<LineData>(l))
    .filter((l) => l.selected);
  const selectedUnits = selectedLines.reduce((n, l) => n + (Number(l.quantity) || 0), 0);

  const checkout = async () => {
    // 会话还在查询（loading）时按钮禁用；查询失败（error）时不当作未登录，由后端 401 决定
    if (session.status === "anonymous") {
      // 登录后直接继续结算（买家自测 2026-12-18：登录后回到购物车，还要再点一次“Check out”）
      router.push(`/login?next=${encodeURIComponent(CHECKOUT_AFTER_LOGIN)}`);
      return;
    }
    setBusy(true);
    setError(null);
    try {
      router.push(await startCheckout(page));
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };

  if (empty) {
    if (undoBar) {
      return (
        <div className="space-y-4">
          {undoBar}
          <EmptyState title={t("yourCartIsEmpty")} description={t("itemsYouAddWillAppear")} action={{ label: t("continueShopping"), href: "/" }} />
        </div>
      );
    }
    return <EmptyState title={t("yourCartIsEmpty")} description={t("itemsYouAddWillAppear")} action={{ label: t("continueShopping"), href: "/" }} />;
  }

  return (
    <div className="grid grid-cols-1 gap-6 lg:grid-cols-[minmax(0,1fr)_360px] lg:gap-8">
      <section aria-label={t("cartItems")} className="space-y-4">
        {undoBar}
        {/* 全选放在商品列表上方（走查 2026-12-06：原来在右侧汇总里，离它控制的商品太远） */}
        {findAction(summary, "SELECT_ALL") && (
          <label className="flex min-h-11 w-fit cursor-pointer items-center gap-3 px-4 text-[15px] font-medium md:px-6">
            <input
              type="checkbox"
              checked={findAction(summary, "SELECT_ALL")?.fixedParams?.selected === false}
              onChange={() => apply([toAction(findAction(summary, "SELECT_ALL")!)])}
            />{t("selectAll")}</label>
        )}
        <Messages messages={messagesFor(page, null)} />
        {error instanceof ApiError && <p role="alert" className="text-sm text-danger-600">{error.message}</p>}
        {shops.map((shop) => (
          <ShopGroup key={shop.id} page={page} shop={shop} apply={apply} removeLine={removeLine} />
        ))}
        {invalid && (
          <div className="space-y-3 vs-card p-4 md:p-6">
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
        <div className="px-4 md:px-6">
          <GiftMessage component={page.components?.["field:giftMessage"]} apply={apply} />
        </div>
      </section>
      <aside aria-label={t("orderSummary")} className="h-fit space-y-4 vs-card p-5 md:p-6 lg:sticky lg:top-4">
        <h2 className="text-xl font-bold">{t("summary")}</h2>
        <dl className="space-y-2 text-[15px]">
          <div className="flex justify-between">
            <dt>{t("items", { count: selectedUnits })}</dt>
            <dd><MoneyText value={s.itemAmount} /></dd>
          </div>
          <div className="flex items-baseline justify-between border-t border-line pt-3 font-bold">
            <dt>{t("estimatedSubtotal")}</dt>
            <dd data-testid="cart-subtotal" className="text-xl"><MoneyText value={s.estimatedSubtotal} /></dd>
          </div>
          {s.saved && s.saved.amount !== "0.00" && (
            <div className="flex justify-between text-success-700">
              <dt>{t("youSave")}</dt>
              <dd><MoneyText value={s.saved} /></dd>
            </div>
          )}
        </dl>
        <FreeShippingProgress freeShipping={freeShipping} subtotal={s.estimatedSubtotal} />
        {china && (
          <ShippingEstimateBox
            items={selectedLines.map((l) => ({ offerId: l.offerId, quantity: l.quantity }))}
            subtotal={s.estimatedSubtotal}
            freeShipping={freeShipping}
          />
        )}
        <p className="text-xs text-ink-muted">{taxInclusive ? t("shippingIsCalculated") : t("shippingAndTaxAreCalculated")}</p>
        <Button className="h-13 w-full text-base" disabled={!s.checkoutEnabled || session.status === "loading"} loading={busy} onClick={checkout}>{session.status === "anonymous" ? t("signInAndCheckOut") : t("checkOut")}</Button>
        {session.status === "anonymous" && <p className="text-center text-xs text-ink-muted" data-testid="sign-in-to-checkout">{t("signInToCheckOut")}</p>}
        {china && <AcceptedPayments />}
        <p className="text-center text-sm">
          <Link href="/" className="font-semibold text-brand-600 hover:underline">{t("continueShopping")}</Link>
        </p>
      </aside>
    </div>
  );
}

function ShopGroup({ page, shop, apply, removeLine }: { page: NonNullable<ReturnType<typeof usePage>["page"]>; shop: PageComponent; apply: (a: Action[]) => void; removeLine: RemoveLine }) {
  const t = useTranslations("trade.cartView");
  const d = data<{ shopName?: string; selfOperated?: boolean; deliveryNote?: string; promotionHints?: PromoHintData[] }>(shop);
  // 凑单提示（营销满减差额，文案已按页面语言解析，iteration-4 #331）
  const hints = (d.promotionHints ?? []).filter((h) => h.text);
  const select = findAction(shop, "SELECT_SHOP");
  const note = findAction(shop, "SET_FIELD");
  return (
    <div className="space-y-4 vs-card p-4 md:p-6">
      <div className="flex items-center gap-3">
        {select && (
          <input
            type="checkbox"
            aria-label={t("selectAllFrom", { shop: d.shopName ?? t("thisShop") })}
            checked={select.fixedParams?.selected === false}
            onChange={() => apply([toAction(select)])}
          />
        )}
        <h2 className="text-lg font-bold">{d.shopName ?? t("storeName")}</h2>
        <SelfOperatedTag show={d.selfOperated} />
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
        <CartLine key={l.id} page={page} line={l} apply={apply} removeLine={removeLine} />
      ))}
      {note && <NoteField collapsible label={t("deliveryNote")} initial={d.deliveryNote ?? ""} onSave={(value) => apply([toAction(note, { value })])} />}
    </div>
  );
}

function CartLine({
  page,
  line,
  apply,
  removeLine,
}: {
  page: NonNullable<ReturnType<typeof usePage>["page"]>;
  line: PageComponent;
  apply: (a: Action[]) => void;
  /** 在售行传入：删除后可撤销；失效行不传（重新加购也加不回来）。 */
  removeLine?: RemoveLine;
}) {
  const t = useTranslations("trade.cartView");
  const d = data<LineData>(line);
  const toggle = findAction(line, d.selected ? "UNSELECT" : "SELECT");
  const qty = findAction(line, "CHANGE_QTY");
  const remove = findAction(line, "REMOVE");
  const attrs = findAction(line, "CHANGE_LINE_ATTRS");
  const max = d.maxPurchasable ? Number.parseInt(d.maxPurchasable, 10) : undefined;
  // 点图片或标题回商品页（review 2026-12-19）：购物车行没有 slug，用占位 slug，由商品路由 301 到规范地址；没有商品族 id 时不加链接
  const href = d.familyId && d.productId ? productHref({ familyId: d.familyId, productId: d.productId }) : null;
  const image = d.image ? (
    <SizedImage use="thumb" src={d.image} alt="" width={96} height={96} className="h-20 w-20 shrink-0 rounded-[var(--radius-control)] bg-line object-cover md:h-24 md:w-24" />
  ) : null;
  return (
    <div className="flex items-start gap-3 border-t border-line pt-4 md:gap-4" data-testid={`line-${d.lineKey}`}>
      {toggle && (
        <input type="checkbox" className="mt-[31px] md:mt-[39px]" aria-label={t("selectLine", { title: d.title ?? "" })} checked={!!d.selected} onChange={() => apply([toAction(toggle, { lineKeys: [d.lineKey] })])} />
      )}
      {d.image &&
        (href ? (
          // 图片链接与标题链接指向同一处：图片不进 Tab 顺序、不重复朗读
          <Link href={href} tabIndex={-1} aria-hidden="true" className="shrink-0">
            {image}
          </Link>
        ) : (
          image
        ))}
      <div className="min-w-0 flex-1 space-y-1.5">
        <p className="text-base font-semibold leading-snug">
          {href ? <Link href={href} className="text-ink hover:text-brand-700 hover:underline">{d.title}</Link> : d.title}
        </p>
        {d.saleAttrs && d.saleAttrs.length > 0 && <p className="text-sm text-ink-muted">{d.saleAttrs.join(" · ")}</p>}
        {lineAttrText(d.extAttrs) && <p className="text-sm text-ink-muted">{lineAttrText(d.extAttrs)}</p>}
        {d.invalidReason ? (
          <p className="text-sm text-danger-600">{reasonText(d.invalidReason, t)}</p>
        ) : (
          <p className="text-lg font-bold">
            <MoneyText value={d.currentPrice} />
            {d.priceDropped && <span className="ml-2 text-sm font-semibold text-success-700">{t("priceDropped")}</span>}
          </p>
        )}
        {!d.invalidReason && d.lineAmount && (amount(d.quantity) ?? 0) > 1 && (
          <p className="text-sm text-ink-muted" data-testid="line-subtotal">
            {t("lineSubtotal", { count: amount(d.quantity) ?? 0 })} <MoneyText value={d.lineAmount} />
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
        <div className="flex flex-wrap items-center gap-x-2 gap-y-1 pt-1">
          {qty && (
            <QuantityStepper
              label={t("quantityFor", { title: d.title ?? "" })}
              value={Number.parseInt(d.quantity, 10)}
              max={max}
              onChange={(n) => apply([toAction(qty, { quantity: String(n) })])}
            />
          )}
          {remove && (
            <Button
              variant="ghost"
              onClick={() => {
                const action = toAction(remove, { lineKeys: [d.lineKey] });
                if (removeLine) removeLine(d, action);
                else apply([action]);
              }}
            >
              {t("remove")}
            </Button>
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
  return <NoteField collapsible label={t("giftMessage")} initial={d.value ?? ""} onSave={(value) => apply([toAction(action, { value })])} />;
}

/**
 * 备注输入（配送备注、礼物留言）。collapsible：默认收起成一行“+ 标题”，点开才出现输入框，已有内容时直接展开
 * （走查 2026-12-06：购物车里常驻两个空输入框，抢了商品与结算按钮的注意力）。
 */
export function NoteField({ label, initial, onSave, collapsible = false }: { label: string; initial: string; onSave: (value: string) => void; collapsible?: boolean }) {
  const [value, setValue] = useState(initial);
  const [synced, setSynced] = useState(initial);
  const [open, setOpen] = useState(initial !== "");
  if (synced !== initial) {
    setSynced(initial);
    setValue(initial);
  }
  const input = (
    <input
      className="vs-field mt-1.5 w-full"
      maxLength={240}
      value={value}
      aria-label={collapsible ? label : undefined}
      onChange={(e) => setValue(e.target.value)}
      onBlur={() => value !== initial && onSave(value)}
    />
  );
  if (collapsible) {
    return (
      <details className="text-sm" open={open} onToggle={(e) => setOpen(e.currentTarget.open)}>
        <summary className="inline-flex min-h-9 cursor-pointer list-none items-center gap-1.5 font-semibold text-brand-600 hover:text-brand-700 [&::-webkit-details-marker]:hidden">
          <span aria-hidden="true">{open ? "−" : "+"}</span>
          {label}
        </summary>
        {input}
      </details>
    );
  }
  return (
    <label className="block text-sm">
      <span className="font-medium text-ink-muted">{label}</span>
      {input}
    </label>
  );
}

/** 购物车失效短标签（后端 invalidReason 码 → trade.cartView.invalidReason.{码}；#299 展示标签由前端映射）。 */
export function reasonText(code: string, t: Translator<"trade.cartView">): string {
  return codeText(t, "invalidReason", code, t("invalidReason.DEFAULT"));
}

/**
 * 包邮差额提示（验收 2026-12-17）：有生效的全店满额包邮时，按已勾选商品的预估小计提示“还差多少包邮”或“已满足包邮”。
 * 只是预估：是否真的包邮、适用哪些地区以结算计价为准（文案写明）。没有活动或没勾选商品时不显示。
 */
function FreeShippingProgress({ freeShipping, subtotal }: { freeShipping: StoreFreeShipping | null; subtotal?: MoneyData }) {
  const t = useTranslations("trade.cartView");
  if (!freeShipping || !subtotal?.amount) return null;
  const threshold = Math.round(Number(freeShipping.threshold.amount) * 100);
  const current = Math.round(Number(subtotal.amount) * 100);
  if (!Number.isFinite(threshold) || !Number.isFinite(current) || threshold <= 0 || current <= 0) return null;
  if (subtotal.currency && subtotal.currency !== freeShipping.threshold.currency) return null;
  const standard = freeShipping.standardOnly;
  if (current >= threshold) {
    return <p className="text-sm font-medium text-success-700" data-testid="free-shipping-progress">{standard ? t("qualifiesFreeStandardShipping") : t("qualifiesFreeShipping")}</p>;
  }
  const gap = freeShippingAmount({ ...freeShipping, threshold: { ...freeShipping.threshold, amount: ((threshold - current) / 100).toFixed(2) } });
  return (
    <p className="text-sm" data-testid="free-shipping-progress">
      {standard ? t("addMoreForFreeStandardShipping", { amount: gap }) : t("addMoreForFreeShipping", { amount: gap })}
    </p>
  );
}
