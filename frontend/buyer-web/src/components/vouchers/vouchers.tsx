"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import clsx from "clsx";
import QRCode from "qrcode";
import { useCallback, useEffect, useRef, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { TextField } from "@/components/ui/text-field";
import { GENERIC_ERROR } from "@/lib/copy";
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

const TABS: { key: VoucherTab; label: string }[] = [
  { key: "ACTIVE", label: "Ready to use" },
  { key: "USED", label: "Used" },
  { key: "CLOSED", label: "Expired or refunded" },
];

function VoucherCard({ v }: { v: Voucher }) {
  return (
    <li className={clsx("rounded-lg border border-line p-4", !v.redeemable && "opacity-70")}>
      <div className="flex items-start justify-between gap-4">
        <div className="space-y-1">
          <p className="font-semibold">{v.title}</p>
          <p className="text-sm">{voucherStatusText(v)}</p>
          <p className="text-xs text-ink-muted">
            {v.usedUses} used · {v.remainingUses} left of {v.totalUses} · {validToText(v.validTo)}
          </p>
        </div>
        <a className="text-sm text-brand-600 underline" href={`/account/vouchers/${encodeURIComponent(v.voucherNo ?? "")}`}>
          {v.redeemable ? "Use voucher" : "Details"}
        </a>
      </div>
    </li>
  );
}

/** 我的服务券（买家端“我的服务券”）：待使用 / 已用完 / 已过期或已退款三个页签。 */
export function MyVouchers() {
  const [tab, setTab] = useState<VoucherTab>("ACTIVE");
  const [data, setData] = useState<VoucherPage | null>(null);
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
    voucherApi.list(tab).then(setData, setError);
  }, [tab]);

  const choose = (t: VoucherTab) => {
    if (t === tab) return;
    setData(null);
    setError(null);
    setTab(t);
  };

  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">Your vouchers</h1>
      <div role="tablist" aria-label="Voucher status" className="flex gap-2">
        {TABS.map((t) => (
          <button
            key={t.key}
            role="tab"
            aria-selected={tab === t.key}
            className={clsx(
              "rounded-full border px-3 py-1 text-sm",
              tab === t.key ? "border-brand-600 bg-brand-600 text-white" : "border-line",
            )}
            onClick={() => choose(t.key)}
          >
            {t.label}
          </button>
        ))}
      </div>
      {error ? (
        <ErrorState error={error} />
      ) : !data ? (
        <PageSkeleton />
      ) : (data.items ?? []).length === 0 ? (
        <EmptyState title="No vouchers here" description="Vouchers you buy will show up here." />
      ) : (
        <ul className="space-y-2">
          {(data.items ?? []).map((v) => (
            <VoucherCard key={v.voucherNo} v={v} />
          ))}
        </ul>
      )}
      <p className="text-sm">
        <a className="underline" href="/account/codes">
          Your digital codes
        </a>
      </p>
    </div>
  );
}

/** 动态二维码：每 60 秒换新令牌；离开页面或不可核销时停止。备用码给无法扫码的门店手输。 */
function RedeemCode({ voucherNo, onExpired }: { voucherNo: string; onExpired?: () => void }) {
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
          setError(errorMessage(e, GENERIC_ERROR));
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
  }, [voucherNo, onExpired]);

  if (error) return <p role="alert" className="text-sm text-danger">{error}</p>;
  if (!token) return <PageSkeleton />;
  return (
    <section aria-label="Voucher code" className="space-y-2">
      <div
        role="img"
        aria-label="QR code to show at the store"
        className="mx-auto w-56 rounded border border-line bg-white p-2"
        // 二维码 SVG 由 qrcode 库从服务端令牌生成，不含用户输入
        dangerouslySetInnerHTML={{ __html: svg }}
      />
      <p className="text-center text-xs text-ink-muted">
        Show this code at the store. It refreshes every minute — screenshots won&apos;t work.
      </p>
      <div className="text-center">
        {showBackup ? (
          <p className="text-sm">
            Backup code: <span className="font-mono text-lg tracking-widest">{token.backupCode}</span>
            <br />
            <span className="text-xs text-ink-muted">
              The store may ask for the last 4 digits of the phone number on your order.
            </span>
          </p>
        ) : (
          <Button variant="ghost" onClick={() => setShowBackup(true)}>
            Can&apos;t scan? Show backup code
          </Button>
        )}
      </div>
    </section>
  );
}

/** 券详情：动态核销码、剩余次数、适用门店、核销记录与退款入口。 */
export function VoucherDetailView({ voucherNo }: { voucherNo: string }) {
  const [detail, setDetail] = useState<VoucherDetail | null>(null);
  const [error, setError] = useState<unknown>(null);
  const load = useCallback(() => voucherApi.detail(voucherNo).then(setDetail, setError), [voucherNo]);

  useEffect(() => {
    void load();
  }, [load]);

  if (error) return <ErrorState error={error} />;
  if (!detail || !detail.voucher) return <PageSkeleton />;
  const v = detail.voucher;
  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold">{v.title}</h1>
        <p className="text-sm">{voucherStatusText(v)}</p>
        <p className="text-xs text-ink-muted">
          {v.remainingUses} of {v.totalUses} uses left · {validToText(v.validTo)} · Order {v.orderNo}
        </p>
        <p className="text-xs text-ink-muted">{refundPolicyText(v.refundPolicy)}</p>
      </div>
      {v.redeemable && <RedeemCode voucherNo={voucherNo} onExpired={() => void load()} />}
      <section aria-labelledby="stores-h" className="space-y-1 text-sm">
        <h2 id="stores-h" className="font-semibold">
          {v.allStores ? "Valid at all our stores" : "Valid at"}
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
        <h2 id="history-h" className="font-semibold">
          History
        </h2>
        {(detail.redemptions ?? []).length === 0 ? (
          <p className="text-ink-muted">Not used yet.</p>
        ) : (
          <ul>
            {(detail.redemptions ?? []).map((r) => (
              <li key={r.redemptionNo}>
                <time dateTime={r.redeemedAt}>{r.redeemedAt ? new Date(r.redeemedAt).toLocaleString("en-US") : ""}</time>{" "}
                · {r.uses} use{r.uses === 1 ? "" : "s"} at {r.storeName ?? "store"}
                {r.reversedAt ? " (reversed)" : ""}
              </li>
            ))}
          </ul>
        )}
      </section>
      {v.remainingUses !== undefined && v.remainingUses > 0 && v.refundPolicy !== "NON_REFUNDABLE" && (
        <a
          className="text-sm text-brand-600 underline"
          href={`/orders/${encodeURIComponent(v.orderNo ?? "")}/return?item=${encodeURIComponent(v.itemId ?? "")}`}
        >
          Refund unused uses
        </a>
      )}
    </div>
  );
}

/** 查看凭证前的二次验证：发邮箱验证码 → 输入 → 得到 10 分钟有效的令牌。 */
function StepUp({ onVerified }: { onVerified: (token: string) => void }) {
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
      setError(errorMessage(e, GENERIC_ERROR));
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
      setError(errorMessage(err, GENERIC_ERROR));
    } finally {
      setBusy(false);
    }
  };

  if (!challenge) {
    return (
      <div className="space-y-2">
        <p className="text-sm">For your security, we&apos;ll email you a code before showing your digital codes.</p>
        <Button loading={busy} onClick={start}>
          Send verification code
        </Button>
        {error && <p role="alert" className="text-sm text-danger">{error}</p>}
      </div>
    );
  }
  return (
    <form onSubmit={verify} className="max-w-sm space-y-2">
      <p className="text-sm">We sent a 6-digit code to {challenge.masked}.</p>
      <TextField
        label="Verification code"
        inputMode="numeric"
        autoComplete="one-time-code"
        value={code}
        onChange={(e) => setCode(e.target.value)}
      />
      <Button type="submit" loading={busy}>
        Verify
      </Button>
      {error && <p role="alert" className="text-sm text-danger">{error}</p>}
    </form>
  );
}

/** 凭证列表与查看：查看后不再支持无理由退款（页面醒目提示）。 */
export function CodeList({ items, title = "Your digital codes" }: { items: Credential[]; title?: string }) {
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
      setError(errorMessage(e, GENERIC_ERROR));
    }
  };

  return (
    <section aria-label={title} className="space-y-3">
      <h2 className="text-lg font-semibold">{title}</h2>
      <p className="text-sm text-ink-muted">
        Once you view a code it can only be refunded if it doesn&apos;t work. Unviewed codes can be refunded.
      </p>
      {error && <p role="alert" className="text-sm text-danger">{error}</p>}
      {!token && items.some((c) => c.viewable) && <StepUp onVerified={setToken} />}
      <ul className="space-y-2">
        {items.map((c) => {
          const s = shown[c.deliveryNo ?? ""];
          return (
            <li key={c.deliveryNo} className="rounded-lg border border-line p-3 text-sm">
              <div className="flex items-center justify-between gap-3">
                <div>
                  <p className="font-medium">{c.title}</p>
                  <p className="text-xs text-ink-muted">{credentialStatusText(c)}</p>
                </div>
                {token && c.viewable && !s && confirming !== c.deliveryNo && (
                  <Button
                    variant="secondary"
                    onClick={() => (c.status === "SENT" ? setConfirming(c.deliveryNo ?? "") : view(c.deliveryNo ?? ""))}
                  >
                    View code
                  </Button>
                )}
              </div>
              {confirming === c.deliveryNo && (
                <div className="mt-2 space-y-2">
                  <p>After you view this code it can no longer be returned for a refund unless it doesn&apos;t work.</p>
                  <div className="flex gap-2">
                    <Button onClick={() => view(c.deliveryNo ?? "")}>Show code</Button>
                    <Button variant="ghost" onClick={() => setConfirming(null)}>
                      Cancel
                    </Button>
                  </div>
                </div>
              )}
              {s && (
                <p className="mt-2 break-all rounded bg-surface-muted p-2 font-mono" aria-label="Code">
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
  const [items, setItems] = useState<Credential[] | null>(null);
  const [error, setError] = useState<unknown>(null);
  useEffect(() => {
    (orderNo ? voucherApi.credentialsOfOrder(orderNo) : voucherApi.credentials().then((p) => p.items ?? [])).then(
      setItems,
      setError,
    );
  }, [orderNo]);
  if (error) return <ErrorState error={error} />;
  if (!items) return <PageSkeleton />;
  if (items.length === 0) return <EmptyState title="No digital codes yet" description="Codes you buy will show up here." />;
  return <CodeList items={items} />;
}

/** 订单详情里的券 / 凭证区块（虚拟子单，VIEW_CODE 可用时展示）。 */
export function OrderVirtualSection({ orderNo }: { orderNo: string }) {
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
        <section aria-label="Vouchers" className="space-y-2">
          <h2 className="text-lg font-semibold">Vouchers</h2>
          <ul className="space-y-2">
            {vouchers.map((v) => (
              <VoucherCard key={v.voucherNo} v={v} />
            ))}
          </ul>
        </section>
      )}
      {codes.length > 0 && <CodeList items={codes} title="Digital codes" />}
    </div>
  );
}
