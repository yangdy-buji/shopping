"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useCallback, useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { aftersaleApi } from "@/lib/aftersale";
import { GENERIC_ERROR } from "@/lib/copy";
import {
  completedRefundText,
  serviceApi,
  serviceStatusText,
  slotText,
  type OfferServiceOption,
  type ServiceOrderDetail,
  type ServiceSlot,
} from "@/lib/services";
import { data, type Action, type MoneyData, type PageComponent } from "@/lib/trade";
import { MoneyText } from "@/components/trade/parts";

/**
 * 商品详情“服务选项”卡片（专题“增值服务”交互；迭代 6 切片 6A）：可选服务、价格、含与不含的内容；输入邮编校验覆盖，不在服务区的置灰。
 * 互斥组内单选，旧机回收须搭配上门服务（最终以后端校验为准）。没有搭配服务时不渲染。
 */
export function ServiceOptionsCard({
  offerId,
  selected,
  onChange,
}: {
  offerId: string;
  selected: string[];
  onChange: (ids: string[]) => void;
}) {
  const [options, setOptions] = useState<OfferServiceOption[]>([]);
  const [zip, setZip] = useState("");

  // 服务卡片加载失败不影响购买商品本身
  const load = useCallback(
    (z?: string) =>
      serviceApi
        .offerServices(offerId, z)
        .then(setOptions)
        .catch(() => setOptions([])),
    [offerId],
  );

  useEffect(() => {
    serviceApi
      .offerServices(offerId)
      .then(setOptions)
      .catch(() => setOptions([]));
  }, [offerId]);

  if (options.length === 0) return null;

  const toggle = (o: OfferServiceOption) => {
    const id = o.serviceOfferId ?? "";
    if (selected.includes(id)) {
      onChange(selected.filter((x) => x !== id));
      return;
    }
    const peers = options
      .filter((x) => o.exclusiveGroup && x.exclusiveGroup === o.exclusiveGroup)
      .map((x) => x.serviceOfferId ?? "");
    onChange([...selected.filter((x) => !peers.includes(x)), id]);
  };

  return (
    <section aria-label="Service options" className="space-y-2 rounded border border-line p-3 text-sm">
      <h3 className="font-semibold">Add a service</h3>
      {options.map((o) => {
        const included = o.mode === "INCLUDED";
        const unavailable = o.covered === false;
        return (
          <div key={o.serviceOfferId} className={unavailable ? "opacity-60" : undefined}>
            <label className="flex items-start gap-2">
              <input
                type="checkbox"
                aria-label={o.title}
                checked={included || selected.includes(o.serviceOfferId ?? "")}
                disabled={included || unavailable}
                onChange={() => toggle(o)}
              />
              <span>
                <span className="font-medium">{o.title}</span>
                {included ? " · Included" : o.unitPrice ? <> · <MoneyText value={o.unitPrice as MoneyData} /></> : null}
                {unavailable && <span className="block text-danger-600">Not available at this ZIP code</span>}
                {o.includes && o.includes.length > 0 && (
                  <span className="block text-ink-muted">Includes: {o.includes.join(", ")}</span>
                )}
                {o.excludes && o.excludes.length > 0 && (
                  <span className="block text-ink-muted">Doesn&apos;t include: {o.excludes.join(", ")}</span>
                )}
                <span className="block text-xs text-ink-muted">{completedRefundText(o.completedServiceRefund)}</span>
              </span>
            </label>
          </div>
        );
      })}
      <div className="flex items-center gap-2">
        <input
          aria-label="ZIP code for service"
          className="w-28 rounded border border-line px-2 py-1"
          inputMode="numeric"
          maxLength={5}
          placeholder="ZIP code"
          value={zip}
          onChange={(e) => setZip(e.target.value)}
        />
        <Button variant="ghost" onClick={() => void load(/^\d{5}$/.test(zip) ? zip : undefined)}>
          Check
        </Button>
      </div>
    </section>
  );
}

interface CheckoutOption {
  lineKey: string;
  serviceOfferId: string;
  title?: string;
  mode?: string;
  unitPrice?: MoneyData;
  selected?: boolean;
  covered?: boolean;
  requiresSlot?: boolean;
  completedServiceRefund?: string;
}

interface Picker {
  serviceLineKey: string;
  serviceName?: string;
  selectedSlotId?: string | null;
  slots?: { slotId: string; date: string; start: string; end: string; available: boolean }[];
}

/**
 * 结算页服务（专题 09 service / slotPicker 组件）：勾选可选服务（TOGGLE_SERVICE），送装一体选上门时段（HOLD_SLOT，占用 15 分钟，提交时续期到付款时限）。
 */
export function CheckoutServices({
  component,
  apply,
}: {
  component: PageComponent | undefined;
  apply: (a: Action[]) => Promise<unknown>;
}) {
  if (!component) return null;
  const d = data<{ options?: CheckoutOption[]; slotPickers?: Picker[] }>(component);
  return (
    <section aria-labelledby="services-heading" className="space-y-3 rounded-lg border border-line p-4">
      <h2 id="services-heading" className="font-semibold">
        Delivery &amp; installation services
      </h2>
      {(d.options ?? []).map((o) => (
        <div key={`${o.lineKey}:${o.serviceOfferId}`} className="text-sm">
          <label className="flex items-start gap-2">
            <input
              type="checkbox"
              aria-label={o.title}
              checked={!!o.selected}
              disabled={o.mode === "INCLUDED" || (o.covered === false && !o.selected)}
              onChange={() =>
                apply([{ type: "TOGGLE_SERVICE", lineKey: o.lineKey, serviceOfferId: o.serviceOfferId, selected: !o.selected }])
              }
            />
            <span>
              <span className="font-medium">{o.title}</span>
              {o.mode === "INCLUDED" ? " · Included" : o.unitPrice ? <> · <MoneyText value={o.unitPrice} /></> : null}
              {o.covered === false && <span className="block text-danger-600">Not available at this address</span>}
              {o.requiresSlot && o.selected ? null : o.selected ? (
                <span className="block text-ink-muted">Book a time on your order page after your item arrives.</span>
              ) : null}
              <span className="block text-xs text-ink-muted">{completedRefundText(o.completedServiceRefund)}</span>
            </span>
          </label>
        </div>
      ))}
      {(d.slotPickers ?? []).map((p) => (
        <fieldset key={p.serviceLineKey} className="space-y-1 text-sm">
          <legend className="font-medium">Pick a time for {p.serviceName}</legend>
          {(p.slots ?? []).length === 0 && <p className="text-danger-600">No times are available right now.</p>}
          <div className="grid gap-1 sm:grid-cols-2">
            {(p.slots ?? []).map((s) => (
              <label key={s.slotId} className={s.available ? "flex items-center gap-2" : "flex items-center gap-2 opacity-50"}>
                <input
                  type="radio"
                  name={`slot-${p.serviceLineKey}`}
                  checked={p.selectedSlotId === s.slotId}
                  disabled={!s.available}
                  onChange={() => apply([{ type: "HOLD_SLOT", serviceLineKey: p.serviceLineKey, slotId: s.slotId }])}
                />
                <span>{slotText(s)}</span>
              </label>
            ))}
          </div>
          {p.selectedSlotId && <p className="text-xs text-ink-muted">We&apos;ll hold this time while you check out.</p>}
        </fieldset>
      ))}
    </section>
  );
}

/**
 * 预约服务（买家端 #22）：查看工单、技师与到场时段；签收后预约、改约（上门前 24 小时以上）、未开工取消、完工后报质量问题。
 * 能否预约 / 改约只看后端给的 bookable / reschedulable（与执行同一判定）。
 */
export function ServiceOrderView({ workOrderNo }: { workOrderNo: string }) {
  const [detail, setDetail] = useState<ServiceOrderDetail | null>(null);
  const [slots, setSlots] = useState<ServiceSlot[]>([]);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const fetchAll = useCallback(async () => {
    const d = await serviceApi.detail(workOrderNo);
    const s = d.workOrder?.bookable || d.workOrder?.reschedulable ? await serviceApi.slots(workOrderNo) : [];
    return { d, s };
  }, [workOrderNo]);

  const load = useCallback(() => {
    setError(null);
    return fetchAll()
      .then(({ d, s }) => {
        setDetail(d);
        setSlots(s);
      })
      .catch(setError);
  }, [fetchAll]);

  useEffect(() => {
    fetchAll()
      .then(({ d, s }) => {
        setDetail(d);
        setSlots(s);
      })
      .catch(setError);
  }, [fetchAll]);

  if (error && !detail) return <ErrorState error={error} onRetry={() => void load()} />;
  if (!detail?.workOrder) return <PageSkeleton />;
  const w = detail.workOrder;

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

  const cancellable = w.status === "PENDING_SCHEDULE" || w.status === "SCHEDULED" || w.status === "DISPATCHED";
  const applyAftersale = (type: string, reasonCode: string, done: string) =>
    run(
      () =>
        aftersaleApi.apply({
          orderNo: w.orderNo ?? "",
          type,
          items: [{ itemId: w.itemId ?? "" }],
          reasonCode,
          description: "",
          evidenceKeys: [],
          requestId: crypto.randomUUID(),
        } as Parameters<typeof aftersaleApi.apply>[0]),
      done,
    );

  return (
    <div className="space-y-4">
      <h1 className="text-xl font-semibold">{w.title ?? "Your service"}</h1>
      <p data-testid="service-status" className="font-medium">
        {serviceStatusText(w.status)}
      </p>
      {notice && (
        <p role="status" className="rounded border border-line p-3 text-sm">
          {notice}
        </p>
      )}
      <dl className="space-y-1 text-sm">
        {w.scheduledDate && (
          <div className="flex gap-2">
            <dt className="text-ink-muted">Appointment</dt>
            <dd>{slotText({ date: w.scheduledDate, start: w.windowStart, end: w.windowEnd })}</dd>
          </div>
        )}
        {detail.addressLine && (
          <div className="flex gap-2">
            <dt className="text-ink-muted">Address</dt>
            <dd>{detail.addressLine}</dd>
          </div>
        )}
        {w.technicianName && (
          <div className="flex gap-2">
            <dt className="text-ink-muted">Technician</dt>
            <dd>
              {w.technicianName}
              {detail.technicianMaskedPhone ? ` · ${detail.technicianMaskedPhone}` : ""}
            </dd>
          </div>
        )}
        {w.onHold && <p>This appointment is on hold while we process your request.</p>}
      </dl>
      {(w.bookable || w.reschedulable) && (
        <section aria-label="Pick a time" className="space-y-2">
          <h2 className="font-semibold">{w.bookable ? "Book a time" : "Change your time"}</h2>
          {slots.length === 0 && <p className="text-sm">No times are available right now. Please check back soon.</p>}
          <div className="grid gap-2 sm:grid-cols-2">
            {slots.map((s) => (
              <Button
                key={s.slotId}
                variant="secondary"
                disabled={!s.available || busy}
                onClick={() => run(() => serviceApi.schedule(workOrderNo, s.slotId ?? ""), "Your appointment is booked.")}
              >
                {slotText(s)}
              </Button>
            ))}
          </div>
        </section>
      )}
      {!w.bookable && !w.reschedulable && cancellable && (
        <p className="text-sm text-ink-muted">Changes within 24 hours of the visit need our support team.</p>
      )}
      <div className="flex flex-wrap gap-3">
        {cancellable && !w.onHold && (
          <Button
            variant="ghost"
            disabled={busy}
            onClick={() =>
              applyAftersale("REFUND_ONLY_UNSHIPPED", "SERVICE_NOT_NEEDED", "Your service was canceled. We're refunding the fee.")
            }
          >
            Cancel this service
          </Button>
        )}
        {w.status === "COMPLETED" && (
          <Button
            variant="ghost"
            disabled={busy}
            onClick={() =>
              applyAftersale("REFUND_ONLY_SHIPPED", "INSTALL_QUALITY", "Thanks. We'll review this and contact you about a free fix or a refund.")
            }
          >
            Report a problem with this service
          </Button>
        )}
      </div>
      {(detail.proofs ?? []).some((p) => p.proofType === "AFTER_PHOTO" && p.url) && (
        <section aria-label="Completion photos" className="text-sm">
          <h2 className="font-semibold">Completion photos</h2>
          <ul className="flex flex-wrap gap-2">
            {(detail.proofs ?? [])
              .filter((p) => p.proofType === "AFTER_PHOTO" && p.url)
              .map((p, i) => (
                <li key={i}>
                  {/* 私有对象的短时签名地址，不经 next/image 转存 */}
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img src={p.url} alt={`Completion photo ${i + 1}`} className="h-32 w-32 rounded object-cover" />
                </li>
              ))}
          </ul>
        </section>
      )}
      {(detail.timeline ?? []).length > 0 && (
        <section aria-label="History" className="text-sm">
          <h2 className="font-semibold">History</h2>
          <ul className="list-disc pl-5">
            {(detail.timeline ?? []).map((t, i) => (
              <li key={i}>
                {serviceStatusText(t.status)} · {t.at ? new Date(t.at).toLocaleString("en-US") : ""}
              </li>
            ))}
          </ul>
        </section>
      )}
      <a className="text-brand-600 underline" href={`/orders/${encodeURIComponent(w.orderNo ?? "")}`}>
        Back to your order
      </a>
    </div>
  );
}
