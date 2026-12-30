"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { TrackEvent } from "@/components/consent/track-event";
import { MoneyText } from "@/components/trade/parts";
import { RedeliveryChoice } from "@/components/aftersale/redelivery-choice";
import { Button } from "@/components/ui/button";
import { useSiteCountry } from "@/components/site/site-params";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { formatAddressWithName } from "@/lib/address";
import { useRetry } from "@/lib/use-retry";
import { refundParams } from "@/lib/analytics";
import {
  FALLBACK_CARRIERS,
  PROGRESS,
  aftersaleApi,
  collapseRepeats,
  progressDone,
  progressIndex,
  type AfsDetail,
  type AfsPage,
  type Carrier,
} from "@/lib/aftersale";
import { useTranslations, useLocale } from "next-intl";
import { formatDate, formatDateTime } from "@/lib/format";
import { codeText } from "@/i18n/types";
import { paymentBriefText } from "@/lib/payment-methods";

/** 我的退货与退款（买家端订单列表“Returns & refunds”页签的明细）。 */
/** 与订单页同样写月份缩写（Jan 17, 2027 / Dec 18, 2026, 10:31 AM），不写纯数字与秒（买家自测 2026-12-18）。 */
const SHORT_DATE: Intl.DateTimeFormatOptions = { month: "short", day: "numeric", year: "numeric" };
const SHORT_DATE_TIME: Intl.DateTimeFormatOptions = { ...SHORT_DATE, hour: "numeric", minute: "2-digit" };

export function ReturnsView() {
  const ta = useTranslations("lib.aftersale");
  const t = useTranslations("aftersale.returnsViews");
  const [page, setPage] = useState<AfsPage | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [attempt, retry] = useRetry(() => setError(null));
  useEffect(() => {
    aftersaleApi.list().then(setPage, setError);
  }, [attempt]);
  if (error) return <ErrorState error={error} onRetry={retry} />;
  if (!page) return <PageSkeleton />;
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">{t("returnsRefunds")}</h1>
      {(page.items ?? []).length === 0 ? (
        <EmptyState title={t("noReturnsOrRefunds")} action={{ label: t("yourOrders"), href: "/orders" }} />
      ) : (
        <ul className="space-y-3">
          {(page.items ?? []).map((s) => (
            <li key={s.aftersaleNo} className="vs-card p-4 text-sm">
              <div className="flex flex-wrap justify-between gap-2">
                <span className="font-semibold">{codeText(ta, "status", s.status)}</span>
                <span className="text-ink-muted">
                  {codeText(ta, "type", s.type)} · {s.aftersaleNo}
                </span>
              </div>
              <p>{s.firstItemTitle}</p>
              <div className="mt-1 flex justify-between">
                {noRefund(s) ? <span /> : <MoneyText value={s.refundTotal ?? s.applyAmount} />}
                <a className="text-brand-600 underline" href={`/returns/${encodeURIComponent(s.aftersaleNo ?? "")}`}>{t("viewDetails")}</a>
              </div>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/** 补发（换同款）且没有退款金额：不显示退款金额与退款去向（无货转退款后有金额，照常显示；BL-R09）。 */
function noRefund(s?: { type?: string; refundTotal?: { amount?: string }; applyAmount?: { amount?: string } }): boolean {
  if (s?.type !== "RESHIP") return false;
  const v = s.refundTotal ?? s.applyAmount;
  return !v?.amount || Number(v.amount) === 0;
}

/**
 * 售后详情（买家端 #14）：进度时间线、退货方式与标签（预付面单打印或二维码）、寄回期限、退款金额与扣减（面单费、赠品）、
 * 验收结果；可执行动作（撤销、填写自寄运单、联系客服、丢件后选择退款或补发）原样来自后端 AftersaleActionPolicy。
 */
export function ReturnDetailView({ aftersaleNo }: { aftersaleNo: string }) {
  const locale = useLocale();
  const ta = useTranslations("lib.aftersale");
  const tg = useTranslations("common");
  const t = useTranslations("aftersale.returnsViews");
  const tpm = useTranslations("lib.paymentMethods");
  const [d, setD] = useState<AfsDetail | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [carriers, setCarriers] = useState<Carrier[]>(FALLBACK_CARRIERS);
  const [carrier, setCarrier] = useState(FALLBACK_CARRIERS[0].code ?? "");
  const [tracking, setTracking] = useState("");
  const [busy, setBusy] = useState(false);
  const chinaSite = useSiteCountry() === "CN";

  const load = () => aftersaleApi.detail(aftersaleNo).then(setD, setError);
  useEffect(() => {
    aftersaleApi.detail(aftersaleNo).then(setD, setError);
  }, [aftersaleNo]);
  // 自寄表单出现时按站点取快递公司字典（cn-#35）；取不到沿用兜底列表
  const selfShip =
    !!d?.actions?.includes("SUBMIT_RETURN") &&
    (d?.returnShipment?.method === "BUYER_SELF" || !!d?.returnShipment?.labelIssue);
  useEffect(() => {
    if (!selfShip) return;
    aftersaleApi.carriers().then(
      (list) => {
        if (list?.length) {
          setCarriers(list);
          // 已选的仍在列表里就保留（美国站缺省 USPS 不变），否则取服务端第一家（中国站顺丰）
          setCarrier((cur) => (list.some((c) => c.code === cur) ? cur : (list[0].code ?? "")));
        }
      },
      () => undefined,
    );
  }, [selfShip]);

  // 重试：清掉错误回到骨架屏，再取一次详情
  const retry = () => {
    setError(null);
    void load();
  };
  if (error) return <ErrorState error={error} onRetry={retry} />;
  if (!d) return <PageSkeleton />;

  const s = d.summary;
  const actions = new Set(d.actions ?? []);
  const ship = d.returnShipment;
  const isReturn = s?.type === "RETURN_REFUND" || ship;
  const reshipOnly = noRefund(s);
  // 中国站预付退货单由快递员上门取件，买家不打印面单（C3-3b，文案 C4-2c，cn-#45）
  const pickup = chinaSite && ship?.method === "PREPAID_LABEL";
  const step = progressIndex(s?.status, ship);
  const done = progressDone(s?.status, ship);

  const run = async (fn: () => Promise<unknown>, ok: string) => {
    setBusy(true);
    setNotice(null);
    try {
      await fn();
      setNotice(ok);
      await load();
    } catch (e) {
      setNotice(errorMessage(e, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };

  const openLabel = async () => {
    const label = await aftersaleApi.label(aftersaleNo);
    if (label?.labelUrl) window.open(label.labelUrl, "_blank", "noopener");
    else setNotice(t("labelPending"));
  };

  return (
    <div className="max-w-2xl space-y-6">
      {s?.status === "REFUNDED" && s.aftersaleNo && (
        <TrackEvent event="refund" params={refundParams(d)} dedupeId={s.aftersaleNo} />
      )}
      <div>
        <h1 className="text-2xl font-semibold">{codeText(ta, "status", s?.status)}</h1>
        <p className="text-sm text-ink-muted">
          {t("order", { value: codeText(ta, "type", s?.type), aftersaleNo: s?.aftersaleNo ?? "", orderNo: s?.orderNo ?? "" })}
        </p>
      </div>
      {notice && <p role="status" className="text-sm">{notice}</p>}
      {isReturn && s?.status !== "CLOSED" && (
        <ol className="flex flex-wrap gap-3 text-sm" aria-label={t("returnProgress")}>
          {PROGRESS.map((p, i) => (
            <li key={p} className={done[i] ? "font-semibold text-brand-600" : "text-ink-muted"} aria-current={i === step ? "step" : undefined} data-done={done[i] ? "true" : undefined}>
              {ta(`progress.${p}`)}
            </li>
          ))}
        </ol>
      )}
      <section aria-label={t("items")} className="space-y-1 text-sm">
        {(d.items ?? []).map((i) => (
          <div key={i.itemId} className="flex justify-between border-t border-line pt-2">
            <span>
              {i.title} × {i.quantity}
              {i.itemType === "GIFT" ? t("freeGift") : ""}
            </span>
            {!reshipOnly && <MoneyText value={i.inspectedAmount ?? i.approvedAmount ?? i.applyAmount} />}
          </div>
        ))}
      </section>
      {/* 已关闭（取消 / 驳回）的申请不再列退款金额与去向，避免看起来像要退款（买家自测 2026-12-18） */}
      {s?.status !== "CLOSED" && (
      <dl className="max-w-sm space-y-1 text-sm" aria-label={t("refundDetails")}>
        {d.refundFreight && d.refundFreight.amount !== "0.00" && (
          <div className="flex justify-between"><dt>{t("shippingRefund")}</dt><dd><MoneyText value={d.refundFreight} /></dd></div>
        )}
        {d.returnLabelFee && d.returnLabelFee.amount !== "0.00" && (
          <div className="flex justify-between"><dt>{t("returnLabelFee")}</dt><dd><MoneyText value={d.returnLabelFee} negative /></dd></div>
        )}
        {d.giftDeduction && d.giftDeduction.amount !== "0.00" && (
          <div className="flex justify-between"><dt>{t("giftNotReturned")}</dt><dd><MoneyText value={d.giftDeduction} negative /></dd></div>
        )}
        {!reshipOnly && (
          <div className="flex justify-between font-semibold">
            <dt>{t("refund")}</dt>
            <dd><MoneyText value={s?.refundTotal ?? s?.applyAmount} /></dd>
          </div>
        )}
        {/* 原路退回的支付方式（迭代 5 切片 5E）：如 PayPal、Visa •••• 4242 */}
        {d.refundTo && !reshipOnly && (
          <div className="flex justify-between text-ink-muted" data-testid="refund-to">
            <dt>{t("refundTo")}</dt>
            <dd>{paymentBriefText(d.refundTo, tpm)}</dd>
          </div>
        )}
      </dl>
      )}
      {/* 已关闭且没寄出的申请：面单作废，不再显示退货方式与运单号 */}
      {ship && !(s?.status === "CLOSED" && !ship.shippedAt && !ship.signedAt) && (
        <section aria-label={t("returnShipment")} className="space-y-1 text-sm">
          <h2 className="font-semibold">{pickup ? t("pickupMethod") : codeText(ta, "returnMethod", ship.method)}</h2>
          {pickup && s?.status === "WAIT_BUYER_RETURN" && !ship.labelIssue && (
            <p data-testid="pickup-hint">{ship.trackingNo ? t("pickupBooked") : t("pickupPending")}</p>
          )}
          {ship.shipBy && s?.status === "WAIT_BUYER_RETURN" && (
            <p>{t.rich("shipByDate", { date: formatDate(ship.shipBy, locale, SHORT_DATE), time: (chunks) => <time dateTime={ship.shipBy}>{chunks}</time> })}</p>
          )}
          {/* 自己寄回时寄到哪里（iteration-5 #1074）：后端只在等待寄回和寄回途中给 */}
          {d.returnAddress && (
            <p data-testid="return-address">{t("returnTo", { address: [formatAddressWithName({ ...d.returnAddress, receiverName: d.returnAddress.name }), d.returnAddress.phone].filter(Boolean).join(" ") })}</p>
          )}
          {ship.trackingNo && (
            <p>
              {ship.carrierCode} {ship.trackingNo}
            </p>
          )}
          {ship.qrCodeUrl && s?.status === "WAIT_BUYER_RETURN" && (
            <a className="text-brand-600 underline" href={ship.qrCodeUrl} target="_blank" rel="noopener noreferrer">{t("showQRCodeAtThe")}</a>
          )}
          {/* 面单生成失败（变更 iteration-5 #711）：FAILED 已转客服、可改自寄；RETRYING 系统稍后自动重试 */}
          {ship.labelIssue && s?.status === "WAIT_BUYER_RETURN" && (
            <p role="alert" data-testid="label-issue">
              {ship.labelIssue === "FAILED" ? t("labelFailedShipYourself") : t("labelRetrying")}
            </p>
          )}
          {ship.inspectResult && (
            <p>{t("inspection", { inspectResult: codeText(ta, "inspectResult", ship.inspectResult, t("inspectedFallback")) })}
              {/* 验收说明用于解释扣减；完好可二次销售时是仓库内部记录，不展示（买家自测 2026-12-18：买家看到 “QA 验收：完好，可二次销售”） */}
              {ship.inspectRemark && ship.inspectResult !== "RESELLABLE" ? t("remarkSuffix", { remark: ship.inspectRemark }) : ""}
            </p>
          )}
        </section>
      )}
      <section aria-label={t("timeline")} className="text-sm">
        <h2 className="font-semibold">{t("history")}</h2>
        <ol className="space-y-1">
          {collapseRepeats(d.timeline).map((l, i) => (
            <li key={`${l.at}-${i}`}>
              {/* 动作按文案映射，不露内部码；正文只有后端给买家看的（拒绝理由、协商留言、本人说明，变更 iteration-5 #740） */}
              <time dateTime={l.at}>{formatDateTime(l.at, locale, SHORT_DATE_TIME)}</time> · {codeText(ta, "action", l.action, t("actionFallback"))}
              {l.content ? t("remarkSuffix", { remark: l.content }) : ""}
              {/* 凭证：私有对象的短时签名链接（10 分钟内有效，迭代 4 #121），过期后刷新页面重新签发 */}
              {(l.evidenceUrls ?? []).map((u, k) => (
                <a key={u} href={u} target="_blank" rel="noopener noreferrer" className="ml-2 underline">{t("photo", { value: String(k + 1) })}
                </a>
              ))}
            </li>
          ))}
        </ol>
      </section>
      {actions.has("SUBMIT_RETURN") && (ship?.method === "BUYER_SELF" || !!ship?.labelIssue) && (
        <section aria-label={t("shipItYourself")} className="flex flex-wrap items-end gap-2 text-sm">
          <label className="flex flex-col gap-1">{t("carrier")}<select aria-label={t("carrier")} value={carrier} onChange={(e) => setCarrier(e.target.value)} className="vs-box p-2">
              {carriers.map((c) => (
                <option key={c.code} value={c.code}>{c.name}</option>
              ))}
            </select>
          </label>
          <label className="flex flex-col gap-1">{t("trackingNumber")}<input aria-label={t("trackingNumber")} value={tracking} onChange={(e) => setTracking(e.target.value)} className="vs-box p-2" />
          </label>
          <Button loading={busy} onClick={() => run(() => aftersaleApi.submitTracking(aftersaleNo, carrier, tracking), t("trackingSubmitted"))}>{t("submitTracking")}</Button>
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
            <a href={`/orders/${encodeURIComponent(s?.orderNo ?? "")}/not-received`}>{t("chooseRefundOrReplacement")}</a>
          </Button>
        </div>
      )}
      <div className="flex flex-wrap gap-3">
        {actions.has("DOWNLOAD_LABEL") && !pickup && <Button onClick={openLabel}>{t("printReturnLabel")}</Button>}
        {actions.has("CANCEL") && (
          <Button variant="secondary" loading={busy} onClick={() => run(() => aftersaleApi.cancel(aftersaleNo), t("requestCanceled"))}>{t("cancelRequest")}</Button>
        )}
        {actions.has("ESCALATE") && (
          <Button
            variant="ghost"
            loading={busy}
            onClick={() => run(() => // 升级原因写给客服看（固定英文，不随界面语言变化）
              // eslint-disable-next-line i18next/no-literal-string
              aftersaleApi.escalate(aftersaleNo, "Customer asked for help"), t("supportWillContact"))}
          >{t("contactSupport")}</Button>
        )}
      </div>
    </div>
  );
}
