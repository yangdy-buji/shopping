"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { TrackEvent } from "@/components/consent/track-event";
import { MoneyText } from "@/components/trade/parts";
import { RedeliveryChoice } from "@/components/aftersale/redelivery-choice";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { refundParams } from "@/lib/analytics";
import {
  AFS_STATUS,
  AFS_TYPE,
  PROGRESS,
  RETURN_METHOD,
  aftersaleApi,
  progressIndex,
  type AfsDetail,
  type AfsPage,
} from "@/lib/aftersale";
import { GENERIC_ERROR } from "@/lib/copy";

/** 我的退货与退款（买家端订单列表“Returns & refunds”页签的明细）。 */
export function ReturnsView() {
  const [page, setPage] = useState<AfsPage | null>(null);
  const [error, setError] = useState<unknown>(null);
  useEffect(() => {
    aftersaleApi.list().then(setPage, setError);
  }, []);
  if (error) return <ErrorState error={error} />;
  if (!page) return <PageSkeleton />;
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">Returns &amp; refunds</h1>
      {(page.items ?? []).length === 0 ? (
        <EmptyState title="No returns or refunds" action={{ label: "Your orders", href: "/orders" }} />
      ) : (
        <ul className="space-y-3">
          {(page.items ?? []).map((s) => (
            <li key={s.aftersaleNo} className="rounded-lg border border-line p-4 text-sm">
              <div className="flex flex-wrap justify-between gap-2">
                <span className="font-semibold">{AFS_STATUS[s.status ?? ""] ?? s.status}</span>
                <span className="text-ink-muted">
                  {AFS_TYPE[s.type ?? ""] ?? s.type} · {s.aftersaleNo}
                </span>
              </div>
              <p>{s.firstItemTitle}</p>
              <div className="mt-1 flex justify-between">
                <MoneyText value={s.refundTotal ?? s.applyAmount} />
                <a className="text-brand-600 underline" href={`/returns/${encodeURIComponent(s.aftersaleNo ?? "")}`}>
                  View details
                </a>
              </div>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/**
 * 售后详情（买家端 #14）：进度时间线、退货方式与标签（预付面单打印或二维码）、寄回期限、退款金额与扣减（面单费、赠品）、
 * 验收结果；可执行动作（撤销、填写自寄运单、联系客服、丢件后选择退款或补发）原样来自后端 AftersaleActionPolicy。
 */
export function ReturnDetailView({ aftersaleNo }: { aftersaleNo: string }) {
  const [d, setD] = useState<AfsDetail | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [carrier, setCarrier] = useState("USPS");
  const [tracking, setTracking] = useState("");
  const [busy, setBusy] = useState(false);

  const load = () => aftersaleApi.detail(aftersaleNo).then(setD, setError);
  useEffect(() => {
    aftersaleApi.detail(aftersaleNo).then(setD, setError);
  }, [aftersaleNo]);

  if (error) return <ErrorState error={error} />;
  if (!d) return <PageSkeleton />;

  const s = d.summary;
  const actions = new Set(d.actions ?? []);
  const ship = d.returnShipment;
  const isReturn = s?.type === "RETURN_REFUND" || ship;
  const step = progressIndex(s?.status, ship?.signedAt);

  const run = async (fn: () => Promise<unknown>, ok: string) => {
    setBusy(true);
    setNotice(null);
    try {
      await fn();
      setNotice(ok);
      await load();
    } catch (e) {
      setNotice(errorMessage(e, GENERIC_ERROR));
    } finally {
      setBusy(false);
    }
  };

  const openLabel = async () => {
    const label = await aftersaleApi.label(aftersaleNo);
    if (label?.labelUrl) window.open(label.labelUrl, "_blank", "noopener");
    else setNotice("Your label is being created. Please try again in a moment.");
  };

  return (
    <div className="max-w-2xl space-y-6">
      {s?.status === "REFUNDED" && s.aftersaleNo && (
        <TrackEvent event="refund" params={refundParams(d)} dedupeId={s.aftersaleNo} />
      )}
      <div>
        <h1 className="text-2xl font-semibold">{AFS_STATUS[s?.status ?? ""] ?? s?.status}</h1>
        <p className="text-sm text-ink-muted">
          {AFS_TYPE[s?.type ?? ""] ?? s?.type} · {s?.aftersaleNo} · Order {s?.orderNo}
        </p>
      </div>
      {notice && <p role="status" className="text-sm">{notice}</p>}
      {isReturn && s?.status !== "CLOSED" && (
        <ol className="flex flex-wrap gap-3 text-sm" aria-label="Return progress">
          {PROGRESS.map((p, i) => (
            <li key={p} className={i <= step ? "font-semibold text-brand-600" : "text-ink-muted"} aria-current={i === step ? "step" : undefined}>
              {p}
            </li>
          ))}
        </ol>
      )}
      <section aria-label="Items" className="space-y-1 text-sm">
        {(d.items ?? []).map((i) => (
          <div key={i.itemId} className="flex justify-between border-t border-line pt-2">
            <span>
              {i.title} × {i.quantity}
              {i.itemType === "GIFT" ? " · Free gift" : ""}
            </span>
            <MoneyText value={i.inspectedAmount ?? i.approvedAmount ?? i.applyAmount} />
          </div>
        ))}
      </section>
      <dl className="max-w-sm space-y-1 text-sm" aria-label="Refund details">
        {d.refundFreight && d.refundFreight.amount !== "0.00" && (
          <div className="flex justify-between"><dt>Shipping refund</dt><dd><MoneyText value={d.refundFreight} /></dd></div>
        )}
        {d.returnLabelFee && d.returnLabelFee.amount !== "0.00" && (
          <div className="flex justify-between"><dt>Return label fee</dt><dd><MoneyText value={d.returnLabelFee} negative /></dd></div>
        )}
        {d.giftDeduction && d.giftDeduction.amount !== "0.00" && (
          <div className="flex justify-between"><dt>Gift not returned</dt><dd><MoneyText value={d.giftDeduction} negative /></dd></div>
        )}
        <div className="flex justify-between font-semibold">
          <dt>Refund</dt>
          <dd><MoneyText value={s?.refundTotal ?? s?.applyAmount} /></dd>
        </div>
        {/* 原路退回的支付方式（迭代 5 切片 5E）：如 PayPal、Visa •••• 4242 */}
        {d.refundTo && (
          <div className="flex justify-between text-ink-muted" data-testid="refund-to">
            <dt>Refund to</dt>
            <dd>{d.refundTo}</dd>
          </div>
        )}
      </dl>
      {ship && (
        <section aria-label="Return shipment" className="space-y-1 text-sm">
          <h2 className="font-semibold">{RETURN_METHOD[ship.method ?? ""] ?? ship.method}</h2>
          {ship.shipBy && s?.status === "WAIT_BUYER_RETURN" && (
            <p>
              Ship by <time dateTime={ship.shipBy}>{new Date(ship.shipBy).toLocaleDateString("en-US")}</time>. Refunds for trusted
              customers and lower-value items are issued at the first carrier scan; others within 1–3 business days after it arrives.
            </p>
          )}
          {ship.trackingNo && (
            <p>
              {ship.carrierCode} {ship.trackingNo}
            </p>
          )}
          {ship.qrCodeUrl && s?.status === "WAIT_BUYER_RETURN" && (
            <a className="text-brand-600 underline" href={ship.qrCodeUrl} target="_blank" rel="noopener noreferrer">
              Show QR code at the carrier
            </a>
          )}
          {ship.inspectResult && (
            <p>
              Inspection: {ship.inspectResult}
              {ship.inspectRemark ? ` — ${ship.inspectRemark}` : ""}
            </p>
          )}
        </section>
      )}
      <section aria-label="Timeline" className="text-sm">
        <h2 className="font-semibold">History</h2>
        <ol className="space-y-1">
          {(d.timeline ?? []).map((l, i) => (
            <li key={`${l.at}-${i}`}>
              <time dateTime={l.at}>{l.at ? new Date(l.at).toLocaleString("en-US") : ""}</time> · {l.action}
              {l.content ? ` — ${l.content}` : ""}
              {/* 凭证：私有对象的短时签名链接（10 分钟内有效，迭代 4 #121），过期后刷新页面重新签发 */}
              {(l.evidenceUrls ?? []).map((u, k) => (
                <a key={u} href={u} target="_blank" rel="noopener noreferrer" className="ml-2 underline">
                  Photo {k + 1}
                </a>
              ))}
            </li>
          ))}
        </ol>
      </section>
      {actions.has("SUBMIT_RETURN") && ship?.method === "BUYER_SELF" && (
        <section aria-label="Ship it yourself" className="flex flex-wrap items-end gap-2 text-sm">
          <label className="flex flex-col gap-1">
            Carrier
            <select aria-label="Carrier" value={carrier} onChange={(e) => setCarrier(e.target.value)} className="rounded border border-line p-2">
              {["USPS", "UPS", "FedEx"].map((c) => (
                <option key={c}>{c}</option>
              ))}
            </select>
          </label>
          <label className="flex flex-col gap-1">
            Tracking number
            <input aria-label="Tracking number" value={tracking} onChange={(e) => setTracking(e.target.value)} className="rounded border border-line p-2" />
          </label>
          <Button loading={busy} onClick={() => run(() => aftersaleApi.submitTracking(aftersaleNo, carrier, tracking), "Thanks! We'll track your return.")}>
            Submit tracking
          </Button>
        </section>
      )}
      {actions.has("CHOOSE_REDELIVERY") && (
        <RedeliveryChoice
          aftersaleNo={aftersaleNo}
          deadline={s?.nodeDeadlineAt}
          onDone={(msg) => {
            setNotice(msg);
            void load();
          }}
        />
      )}
      {actions.has("CHOOSE_RESOLUTION") && (
        <div className="flex gap-3">
          <Button asChild>
            <a href={`/orders/${encodeURIComponent(s?.orderNo ?? "")}/not-received`}>Choose refund or replacement</a>
          </Button>
        </div>
      )}
      <div className="flex flex-wrap gap-3">
        {actions.has("DOWNLOAD_LABEL") && <Button onClick={openLabel}>Print return label</Button>}
        {actions.has("CANCEL") && (
          <Button variant="secondary" loading={busy} onClick={() => run(() => aftersaleApi.cancel(aftersaleNo), "Your request was canceled.")}>
            Cancel request
          </Button>
        )}
        {actions.has("ESCALATE") && (
          <Button
            variant="ghost"
            loading={busy}
            onClick={() => run(() => aftersaleApi.escalate(aftersaleNo, "Customer asked for help"), "Our support team will contact you.")}
          >
            Contact support
          </Button>
        )}
      </div>
    </div>
  );
}
