"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import clsx from "clsx";
import QRCode from "qrcode";
import { useCallback, useEffect, useRef, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { useRetry } from "@/lib/use-retry";
import { TextField } from "@/components/ui/text-field";
import {
  credentialStatusText,
  refundPolicyText,
  validToText,
  voucherApi,
  voucherStatusText,
  type Credential,
  type CredentialSecret,
  type RedeemToken,
  type Voucher,
  type VoucherDetail,
  type VoucherPage,
  type VoucherTab,
} from "@/lib/vouchers";
import { useLocale, useTranslations } from "next-intl";
import { formatDateTime } from "@/lib/format";

const TABS: readonly VoucherTab[] = ["ACTIVE", "USED", "CLOSED"];

function VoucherCard({ v }: { v: Voucher }) {
  const tr = useTranslations("vouchers.vouchers");
  const tv = useTranslations("lib.vouchers");
  const locale = useLocale();
  return (
    <li className={clsx("vs-card p-4", !v.redeemable && "opacity-70")}>
      <div className="flex items-start justify-between gap-4">
        <div className="space-y-1">
          <p className="font-semibold">{v.title}</p>
          <p className="text-sm">{voucherStatusText(v, tv)}</p>
          <p className="text-xs text-ink-muted">
            {tr("usedLeftOf", { usedUses: String(v.usedUses ?? ""), remainingUses: String(v.remainingUses ?? ""), totalUses: String(v.totalUses ?? ""), validTo: validToText(v.validTo, tv, locale) })}
          </p>
        </div>
        <a className="text-sm text-brand-600 underline" href={`/account/vouchers/${encodeURIComponent(v.voucherNo ?? "")}`}>
          {v.redeemable ? tr("useVoucher") : tr("details")}
        </a>
      </div>
    </li>
  );
}

/** 我的服务券（买家端“我的服务券”）：待使用 / 已用完 / 已过期或已退款三个页签。 */
export function MyVouchers() {
  const tr = useTranslations("vouchers.vouchers");
  const [tab, setTab] = useState<VoucherTab>("ACTIVE");
  const [data, setData] = useState<VoucherPage | null>(null);
  const [error, setError] = useState<unknown>(null);

  const [attempt, retry] = useRetry(() => setError(null));

  useEffect(() => {
    voucherApi.list(tab).then(setData, setError);
  }, [tab, attempt]);

  const choose = (t: VoucherTab) => {
    if (t === tab) return;
    setData(null);
    setError(null);
    setTab(t);
  };

  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">{tr("yourVouchers")}</h1>
      <div role="tablist" aria-label={tr("voucherStatus")} className="flex gap-2">
        {TABS.map((t) => (
          <button
            key={t}
            role="tab"
            aria-selected={tab === t}
            className={clsx(
              "rounded-full border px-3 py-1 text-sm",
              tab === t ? "border-brand-600 bg-brand-600 text-white" : "border-line",
            )}
            onClick={() => choose(t)}
          >
            {tr(`tabs.${t}`)}
          </button>
        ))}
      </div>
      {error ? (
        <ErrorState error={error} onRetry={retry} />
      ) : !data ? (
        <PageSkeleton />
      ) : (data.items ?? []).length === 0 ? (
        <EmptyState title={tr("noVouchersHere")} description={tr("vouchersYouBuyWillShow")} />
      ) : (
        <ul className="space-y-2">
          {(data.items ?? []).map((v) => (
            <VoucherCard key={v.voucherNo} v={v} />
          ))}
        </ul>
      )}
      <p className="text-sm">
        <a className="underline" href="/account/codes">{tr("yourDigitalCodes")}</a>
      </p>
    </div>
  );
}

/** 动态二维码：每 60 秒换新令牌；离开页面或不可核销时停止。备用码给无法扫码的门店手输。 */
function RedeemCode({ voucherNo, onExpired }: { voucherNo: string; onExpired?: () => void }) {
  const tg = useTranslations("common");
  const tr = useTranslations("vouchers.vouchers");
  const [token, setToken] = useState<RedeemToken | null>(null);
  const [svg, setSvg] = useState<string>("");
  const [error, setError] = useState<string | null>(null);
  const [showBackup, setShowBackup] = useState(false);
  const stopped = useRef(false);

  useEffect(() => {
    let cancelled = false;
    stopped.current = false;
    const tick = () =>
      voucherApi.token(voucherNo).then(
        async (t) => {
          const qr = await QRCode.toString(t.token ?? "", { type: "svg", margin: 1, errorCorrectionLevel: "M" });
          if (cancelled) return;
          setToken(t);
          setSvg(qr);
          setError(null);
        },
        (e) => {
          if (cancelled) return;
          stopped.current = true;
          setError(errorMessage(e, tg("genericError")));
          onExpired?.();
        },
      );
    void tick();
    const id = window.setInterval(() => {
      if (!stopped.current && document.visibilityState === "visible") void tick();
    }, 60_000);
    return () => {
      cancelled = true;
      window.clearInterval(id);
    };
  }, [voucherNo, onExpired, tg]);

  if (error) return <p role="alert" className="text-sm text-danger">{error}</p>;
  if (!token) return <PageSkeleton />;
  return (
    <section aria-label={tr("voucherCode")} className="space-y-2">
      <div
        role="img"
        aria-label={tr("qRCodeToShowAt")}
        className="mx-auto w-56 vs-box p-2"
        // 二维码 SVG 由 qrcode 库从服务端令牌生成，不含用户输入
        dangerouslySetInnerHTML={{ __html: svg }}
      />
      <p className="text-center text-xs text-ink-muted">{tr("showThisCodeAtThe")}</p>
      <div className="text-center">
        {showBackup ? (
          <p className="text-sm">{tr.rich("backupCodeTheStoreMay", { span: () => <span className="font-mono text-lg tracking-widest">{token.backupCode}</span>, br: () => <br />, span2: (chunks) => <span className="text-xs text-ink-muted">{chunks}</span> })}
          </p>
        ) : (
          <Button variant="ghost" onClick={() => setShowBackup(true)}>{tr("cantScanShowBackupCode")}</Button>
        )}
      </div>
    </section>
  );
}

/** 券详情：动态核销码、剩余次数、适用门店、核销记录与退款入口。 */
export function VoucherDetailView({ voucherNo }: { voucherNo: string }) {
  const tr = useTranslations("vouchers.vouchers");
  const tv = useTranslations("lib.vouchers");
  const locale = useLocale();
  const [detail, setDetail] = useState<VoucherDetail | null>(null);
  const [error, setError] = useState<unknown>(null);
  const load = useCallback(() => voucherApi.detail(voucherNo).then(setDetail, setError), [voucherNo]);

  useEffect(() => {
    void load();
  }, [load]);

  // 重试：清掉错误回到骨架屏，再取一次详情
  const retry = () => {
    setError(null);
    void load();
  };
  if (error) return <ErrorState error={error} onRetry={retry} />;
  if (!detail || !detail.voucher) return <PageSkeleton />;
  const v = detail.voucher;
  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold">{v.title}</h1>
        <p className="text-sm">{voucherStatusText(v, tv)}</p>
        <p className="text-xs text-ink-muted">
          {tr("ofUsesLeftOrder", { remainingUses: String(v.remainingUses ?? ""), totalUses: String(v.totalUses ?? ""), validTo: validToText(v.validTo, tv, locale), orderNo: v.orderNo ?? "" })}
        </p>
        <p className="text-xs text-ink-muted">{refundPolicyText(v.refundPolicy, tv)}</p>
      </div>
      {v.redeemable && <RedeemCode voucherNo={voucherNo} onExpired={() => void load()} />}
      <section aria-labelledby="stores-h" className="space-y-1 text-sm">
        <h2 id="stores-h" className="font-semibold">
          {v.allStores ? tr("validAtAllOurStores") : tr("validAt")}
        </h2>
        <ul>
          {(detail.stores ?? []).map((s) => (
            <li key={s.id}>
              {s.name} — {s.address}
            </li>
          ))}
        </ul>
      </section>
      <section aria-labelledby="history-h" className="space-y-1 text-sm">
        <h2 id="history-h" className="font-semibold">{tr("history")}</h2>
        {(detail.redemptions ?? []).length === 0 ? (
          <p className="text-ink-muted">{tr("notUsedYet")}</p>
        ) : (
          <ul>
            {(detail.redemptions ?? []).map((r) => (
              <li key={r.redemptionNo}>
                <time dateTime={r.redeemedAt}>{formatDateTime(r.redeemedAt, locale)}</time>{tr("usedAt", { uses: r.uses ?? 0, store: r.storeName ?? tr("storeFallback") })}
                {r.reversedAt ? tr("reversed") : ""}
              </li>
            ))}
          </ul>
        )}
      </section>
      {v.remainingUses !== undefined && v.remainingUses > 0 && v.refundPolicy !== "NON_REFUNDABLE" && (
        <a
          className="text-sm text-brand-600 underline"
          href={`/orders/${encodeURIComponent(v.orderNo ?? "")}/return?item=${encodeURIComponent(v.itemId ?? "")}`}
        >{tr("refundUnusedUses")}</a>
      )}
    </div>
  );
}

/** 查看凭证前的二次验证：发邮箱验证码 → 输入 → 得到 10 分钟有效的令牌。 */
function StepUp({ onVerified }: { onVerified: (token: string) => void }) {
  const tg = useTranslations("common");
  const tr = useTranslations("vouchers.vouchers");
  const [challenge, setChallenge] = useState<{ id: string; masked: string } | null>(null);
  const [code, setCode] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const start = async () => {
    setBusy(true);
    setError(null);
    try {
      const r = await voucherApi.startStepUp();
      setChallenge({ id: r.challengeId ?? "", masked: r.maskedEmail ?? "" });
    } catch (e) {
      setError(errorMessage(e, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };

  const verify = async (e: FormEvent) => {
    e.preventDefault();
    if (!challenge) return;
    setBusy(true);
    setError(null);
    try {
      const r = await voucherApi.verifyStepUp(challenge.id, code.trim());
      onVerified(r.verificationToken ?? "");
    } catch (err) {
      setError(errorMessage(err, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };

  if (!challenge) {
    return (
      <div className="space-y-2">
        <p className="text-sm">{tr("forYourSecurityWellEmail")}</p>
        <Button loading={busy} onClick={start}>{tr("sendVerificationCode")}</Button>
        {error && <p role="alert" className="text-sm text-danger">{error}</p>}
      </div>
    );
  }
  return (
    <form onSubmit={verify} className="max-w-sm space-y-2">
      <p className="text-sm">{tr("weSentA6Digit", { masked: challenge.masked })}</p>
      <TextField
        label={tr("verificationCode")}
        inputMode="numeric"
        autoComplete="one-time-code"
        value={code}
        onChange={(e) => setCode(e.target.value)}
      />
      <Button type="submit" loading={busy}>{tr("verify")}</Button>
      {error && <p role="alert" className="text-sm text-danger">{error}</p>}
    </form>
  );
}

/** 凭证列表与查看：查看后不再支持无理由退款（页面醒目提示）。 */
export function CodeList({ items, title }: { items: Credential[]; title?: string }) {
  const tg = useTranslations("common");
  const tr = useTranslations("vouchers.vouchers");
  const tv = useTranslations("lib.vouchers");
  const [token, setToken] = useState<string | null>(null);
  const [shown, setShown] = useState<Record<string, CredentialSecret>>({});
  const [error, setError] = useState<string | null>(null);
  const [confirming, setConfirming] = useState<string | null>(null);

  const view = async (deliveryNo: string) => {
    if (!token) return;
    setError(null);
    try {
      const s = await voucherApi.viewCredential(deliveryNo, token);
      setShown((m) => ({ ...m, [deliveryNo]: s }));
      setConfirming(null);
    } catch (e) {
      if (e instanceof ApiError && e.code === "FUL_CREDENTIAL_VERIFY_REQUIRED") setToken(null);
      setError(errorMessage(e, tg("genericError")));
    }
  };

  return (
    <section aria-label={title ?? tr("codesTitle")} className="space-y-3">
      <h2 className="text-lg font-semibold">{title ?? tr("codesTitle")}</h2>
      <p className="text-sm text-ink-muted">{tr("onceYouViewACode")}</p>
      {error && <p role="alert" className="text-sm text-danger">{error}</p>}
      {!token && items.some((c) => c.viewable) && <StepUp onVerified={setToken} />}
      <ul className="space-y-2">
        {items.map((c) => {
          const s = shown[c.deliveryNo ?? ""];
          return (
            <li key={c.deliveryNo} className="vs-card p-3 text-sm">
              <div className="flex items-center justify-between gap-3">
                <div>
                  <p className="font-medium">{c.title}</p>
                  <p className="text-xs text-ink-muted">{credentialStatusText(c, tv)}</p>
                </div>
                {token && c.viewable && !s && confirming !== c.deliveryNo && (
                  <Button
                    variant="secondary"
                    onClick={() => (c.status === "SENT" ? setConfirming(c.deliveryNo ?? "") : view(c.deliveryNo ?? ""))}
                  >{tr("viewCode")}</Button>
                )}
              </div>
              {confirming === c.deliveryNo && (
                <div className="mt-2 space-y-2">
                  <p>{tr("afterYouViewThisCode")}</p>
                  <div className="flex gap-2">
                    <Button onClick={() => view(c.deliveryNo ?? "")}>{tr("showCode")}</Button>
                    <Button variant="ghost" onClick={() => setConfirming(null)}>{tr("cancel")}</Button>
                  </div>
                </div>
              )}
              {s && (
                <p className="mt-2 break-all rounded bg-surface-muted p-2 font-mono" aria-label={tr("code")}>
                  {s.secret}
                </p>
              )}
            </li>
          );
        })}
      </ul>
    </section>
  );
}

/** 我的数字凭证（全部订单）；?order= 只看某个订单。 */
export function MyCodes({ orderNo }: { orderNo?: string }) {
  const tr = useTranslations("vouchers.vouchers");
  const [items, setItems] = useState<Credential[] | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [attempt, retry] = useRetry(() => setError(null));
  useEffect(() => {
    (orderNo ? voucherApi.credentialsOfOrder(orderNo) : voucherApi.credentials().then((p) => p.items ?? [])).then(
      setItems,
      setError,
    );
  }, [orderNo, attempt]);
  if (error) return <ErrorState error={error} onRetry={retry} />;
  if (!items) return <PageSkeleton />;
  if (items.length === 0) return <EmptyState title={tr("noDigitalCodesYet")} description={tr("codesYouBuyWillShow")} />;
  return <CodeList items={items} />;
}

/** 订单详情里的券 / 凭证区块（虚拟子单，VIEW_CODE 可用时展示）。 */
export function OrderVirtualSection({ orderNo }: { orderNo: string }) {
  const tr = useTranslations("vouchers.vouchers");
  const [vouchers, setVouchers] = useState<Voucher[]>([]);
  const [codes, setCodes] = useState<Credential[]>([]);
  useEffect(() => {
    voucherApi.ofOrder(orderNo).then(setVouchers, () => setVouchers([]));
    voucherApi.credentialsOfOrder(orderNo).then(setCodes, () => setCodes([]));
  }, [orderNo]);
  if (vouchers.length === 0 && codes.length === 0) return null;
  return (
    <div className="space-y-4">
      {vouchers.length > 0 && (
        <section aria-label={tr("vouchers")} className="space-y-2">
          <h2 className="text-lg font-semibold">{tr("vouchers")}</h2>
          <ul className="space-y-2">
            {vouchers.map((v) => (
              <VoucherCard key={v.voucherNo} v={v} />
            ))}
          </ul>
        </section>
      )}
      {codes.length > 0 && <CodeList items={codes} title={tr("digitalCodes")} />}
    </div>
  );
}
