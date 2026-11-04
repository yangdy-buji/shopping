"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { MoneyText } from "@/components/trade/parts";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { AFS_TYPE, RETURN_METHOD, aftersaleApi, estimateRefund, type AfsEligibility } from "@/lib/aftersale";

/**
 * 申请售后（买家端 #13）：选类型、件数与原因（原因决定责任方与是否需要凭证）→ 提交前显示可退金额与面单费 → 政策内即时批准，
 * 政策外转人工；须退赠品时选择随包裹退回或保留并扣款。可选类型、原因与上限全部来自后端 checkEligibility。
 */
export function ReturnRequestView({ orderNo, itemId }: { orderNo: string; itemId: string }) {
  const [el, setEl] = useState<AfsEligibility | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [type, setType] = useState("");
  const [qty, setQty] = useState(1);
  const [reason, setReason] = useState("");
  const [method, setMethod] = useState("");
  const [description, setDescription] = useState("");
  const [files, setFiles] = useState<string[]>([]);
  const [gifts, setGifts] = useState<Record<string, string>>({});
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const router = useRouter();

  useEffect(() => {
    aftersaleApi.eligibility(orderNo, itemId).then((v) => {
      setEl(v);
      setType(v.allowedTypes?.[0] ?? "");
      setMethod(v.returnMethods?.[0] ?? "");
    }, setError);
  }, [orderNo, itemId]);

  if (error) return <ErrorState error={error} />;
  if (!el) return <PageSkeleton />;
  if (el.notAllowedReason) {
    return (
      <div className="max-w-xl space-y-3">
        <h1 className="text-2xl font-semibold">Return or refund</h1>
        <p role="alert">{el.notAllowedReason}</p>
        <a className="text-brand-600 underline" href={`/orders/${encodeURIComponent(orderNo)}`}>
          Back to order
        </a>
      </div>
    );
  }

  if (el.virtual) {
    return <VirtualRefundRequest orderNo={orderNo} itemId={itemId} el={el} />;
  }

  const maxQty = Math.max(1, Math.floor(Number(el.maxQuantity ?? "1")));
  const reasons = (el.reasons ?? []).filter((r) => r.code);
  const chosen = reasons.find((r) => r.code === reason);
  const needsReturn = type === "RETURN_REFUND";
  const estimate = type === "RESHIP" ? "0.00" : estimateRefund(el.maxRefundable?.amount, el.maxQuantity, qty);
  const labelFee =
    needsReturn && chosen?.responsibility === "BUYER" && (method === "PREPAID_LABEL" || method === "QR_CODE")
      ? el.estimatedLabelFee?.amount
      : undefined;

  const onFiles = async (list: FileList | null) => {
    if (!list) return;
    setNotice(null);
    try {
      const keys: string[] = [];
      for (const f of Array.from(list)) keys.push(await aftersaleApi.upload(f));
      setFiles((prev) => [...prev, ...keys]);
    } catch (e) {
      setNotice(e instanceof Error ? e.message : "Upload failed.");
    }
  };

  const submit = async () => {
    if (!reason) {
      setNotice("Please choose a reason.");
      return;
    }
    if (chosen?.requireEvidence && files.length === 0) {
      setNotice("Please add photos for this reason.");
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      const r = await aftersaleApi.apply({
        orderNo,
        type,
        items: [{ itemId, quantity: String(qty) }],
        giftChoices: Object.entries(gifts).map(([giftItemId, handling]) => ({ giftItemId, handling })),
        reasonCode: reason,
        description: description || undefined,
        evidenceFileKeys: files,
        returnMethod: needsReturn ? method : undefined,
      });
      router.push(`/returns/${encodeURIComponent(r.aftersaleNo ?? "")}`);
    } catch (e) {
      setNotice(errorMessage(e, "We couldn't submit your request."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="max-w-xl space-y-5">
      <h1 className="text-2xl font-semibold">Return or refund</h1>
      {el.deadline && (
        <p className="text-sm text-ink-muted">
          Eligible until <time dateTime={el.deadline}>{new Date(el.deadline).toLocaleDateString("en-US")}</time>
        </p>
      )}
      <fieldset className="space-y-2">
        <legend className="font-medium">What do you need?</legend>
        {(el.allowedTypes ?? []).map((t) => (
          <label key={t} className="flex items-center gap-2 text-sm">
            <input type="radio" name="type" value={t} checked={type === t} onChange={() => setType(t)} />
            {AFS_TYPE[t] ?? t}
          </label>
        ))}
      </fieldset>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">Quantity</span>
        <select aria-label="Quantity" value={qty} onChange={(e) => setQty(Number(e.target.value))} className="rounded border border-line p-2">
          {Array.from({ length: maxQty }, (_, i) => i + 1).map((n) => (
            <option key={n} value={n}>
              {n}
            </option>
          ))}
        </select>
      </label>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">Reason</span>
        <select aria-label="Reason" value={reason} onChange={(e) => setReason(e.target.value)} className="rounded border border-line p-2">
          <option value="">Choose a reason</option>
          {reasons.map((r) => (
            <option key={r.code} value={r.code}>
              {r.name}
            </option>
          ))}
        </select>
      </label>
      {needsReturn && (el.returnMethods ?? []).length > 0 && (
        <fieldset className="space-y-2">
          <legend className="font-medium">How will you return it?</legend>
          {(el.returnMethods ?? []).map((m) => (
            <label key={m} className="flex items-center gap-2 text-sm">
              <input type="radio" name="method" value={m} checked={method === m} onChange={() => setMethod(m)} />
              {RETURN_METHOD[m] ?? m}
            </label>
          ))}
        </fieldset>
      )}
      {(el.giftsToReturn ?? []).map((g) => (
        <fieldset key={g.giftItemId} className="space-y-1 text-sm">
          <legend className="font-medium">
            Free gift: {g.title} — return it with your package, or keep it and we&apos;ll deduct{" "}
            <MoneyText value={g.deductIfNotReturned} />
          </legend>
          {[
            ["RETURN", "Return the gift"],
            ["KEEP_DEDUCT", "Keep the gift"],
          ].map(([v, label]) => (
            <label key={v} className="mr-4 inline-flex items-center gap-1">
              <input
                type="radio"
                name={`gift-${g.giftItemId}`}
                checked={gifts[g.giftItemId ?? ""] === v}
                onChange={() => setGifts((prev) => ({ ...prev, [g.giftItemId ?? ""]: v }))}
              />
              {label}
            </label>
          ))}
        </fieldset>
      ))}
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">Tell us more (optional)</span>
        <textarea value={description} onChange={(e) => setDescription(e.target.value)} className="rounded border border-line p-2" maxLength={1000} />
      </label>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">Photos or video{chosen?.requireEvidence ? " (required)" : ""}</span>
        <input type="file" accept="image/jpeg,image/png,image/webp,video/mp4" multiple onChange={(e) => onFiles(e.target.files)} />
        {files.length > 0 && <span className="text-ink-muted">{files.length} file(s) added</span>}
      </label>
      <dl className="space-y-1 rounded border border-line p-3 text-sm" aria-label="Refund estimate">
        <div className="flex justify-between">
          <dt>Estimated refund</dt>
          <dd>
            <MoneyText value={{ amount: estimate, currency: "USD" }} />
          </dd>
        </div>
        {labelFee && (
          <div className="flex justify-between">
            <dt>Return label fee</dt>
            <dd>
              <MoneyText value={{ amount: labelFee, currency: "USD" }} negative />
            </dd>
          </div>
        )}
        {el.policyIn && <p className="text-ink-muted">Requests within our return policy are approved right away.</p>}
      </dl>
      {notice && (
        <p role="alert" className="text-sm text-danger-600">
          {notice}
        </p>
      )}
      <Button loading={busy} onClick={submit}>
        Submit request
      </Button>
    </div>
  );
}

/**
 * 没收到包裹（买家端 #12 / “没收到包裹”流程）：签收不足 48 小时先提示等待与排查；之后提交，系统核对签收证明与账号情况后退款或补发，
 * 需要人工判断的由客服联系。是否“太早”由后端判定（AFTERSALE_NOT_RECEIVED_TOO_EARLY）。
 */
export function NotReceivedView({ orderNo }: { orderNo: string }) {
  const [reship, setReship] = useState(false);
  const [description, setDescription] = useState("");
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const router = useRouter();

  const submit = async () => {
    setBusy(true);
    setNotice(null);
    try {
      const r = await aftersaleApi.notReceived({ orderNo, items: [], preferReship: reship, description: description || undefined });
      router.push(`/returns/${encodeURIComponent(r.aftersaleNo ?? "")}`);
    } catch (e) {
      setNotice(errorMessage(e, "We couldn't submit your request."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="max-w-xl space-y-4">
      <h1 className="text-2xl font-semibold">Didn&apos;t get your package?</h1>
      <ul className="list-disc pl-5 text-sm">
        <li>Check around your door, mailbox, or parcel locker.</li>
        <li>Ask neighbors or people in your household.</li>
        <li>Packages marked delivered sometimes arrive within 48 hours.</li>
      </ul>
      <fieldset className="space-y-2 text-sm">
        <legend className="font-medium">What would you like?</legend>
        <label className="flex items-center gap-2">
          <input type="radio" name="resolution" checked={!reship} onChange={() => setReship(false)} />
          Refund
        </label>
        <label className="flex items-center gap-2">
          <input type="radio" name="resolution" checked={reship} onChange={() => setReship(true)} />
          Send a replacement
        </label>
      </fieldset>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">Anything else we should know? (optional)</span>
        <textarea value={description} onChange={(e) => setDescription(e.target.value)} className="rounded border border-line p-2" maxLength={1000} />
      </label>
      {notice && (
        <p role="alert" className="text-sm text-danger-600">
          {notice}
        </p>
      )}
      <Button loading={busy} onClick={submit}>
        Report not received
      </Button>
    </div>
  );
}

/**
 * 服务券 / 数字凭证仅退款（迭代 5 切片 5A）：服务券选退几次（默认全部剩余），凭证选退几份（只有未查看的可直接退）；
 * 金额由后端按履约报价计算（服务券按次折算），已查看的凭证只能以“凭证无效”申请、由客服核实。
 */
function VirtualRefundRequest({ orderNo, itemId, el }: { orderNo: string; itemId: string; el: AfsEligibility }) {
  const v = el.virtual!;
  const voucher = v.type === "VOUCHER";
  const max = voucher ? Math.max(1, v.maxUses ?? 1) : Math.max(1, Math.floor(Number(v.maxQuantity ?? "1")));
  const [count, setCount] = useState(max);
  const [reason, setReason] = useState("");
  const [description, setDescription] = useState("");
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const router = useRouter();
  const reasons = (el.reasons ?? []).filter((r) => r.code);
  const review = v.block === "CREDENTIAL_VIEWED" || v.block === "NON_REFUNDABLE";

  const submit = async () => {
    if (!reason) {
      setNotice("Please choose a reason.");
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      const r = await aftersaleApi.apply({
        orderNo,
        type: "REFUND_ONLY_SHIPPED",
        items: [voucher ? { itemId, uses: count } : { itemId, quantity: String(count) }],
        reasonCode: reason,
        description: description || undefined,
        evidenceFileKeys: [],
      });
      router.push(`/returns/${encodeURIComponent(r.aftersaleNo ?? "")}`);
    } catch (e) {
      setNotice(errorMessage(e, "We couldn't submit your request."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="max-w-xl space-y-5">
      <h1 className="text-2xl font-semibold">Request a refund</h1>
      {review && (
        <p role="note" className="text-sm">
          {v.block === "CREDENTIAL_VIEWED"
            ? "This code has already been viewed. If it doesn't work, tell us and we'll check it before refunding."
            : "This voucher is non-refundable. Our team will review your request."}
        </p>
      )}
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">{voucher ? "Uses to refund" : "Codes to refund"}</span>
        <select
          aria-label={voucher ? "Uses to refund" : "Codes to refund"}
          value={count}
          onChange={(e) => setCount(Number(e.target.value))}
          className="rounded border border-line p-2"
        >
          {Array.from({ length: max }, (_, i) => i + 1).map((n) => (
            <option key={n} value={n}>
              {n}
            </option>
          ))}
        </select>
      </label>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">Reason</span>
        <select aria-label="Reason" value={reason} onChange={(e) => setReason(e.target.value)} className="rounded border border-line p-2">
          <option value="">Choose a reason</option>
          {reasons.map((r) => (
            <option key={r.code} value={r.code}>
              {r.name}
            </option>
          ))}
        </select>
      </label>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">Details (optional)</span>
        <textarea
          aria-label="Details"
          value={description}
          onChange={(e) => setDescription(e.target.value)}
          className="rounded border border-line p-2"
          maxLength={1000}
        />
      </label>
      <p className="text-sm">
        {count === max ? "Refund" : "Refund for all remaining"}: <MoneyText value={v.amount} />
        {voucher && count !== max ? " (a partial refund is prorated by uses)" : ""}
      </p>
      {notice && <p role="alert" className="text-sm text-danger">{notice}</p>}
      <Button loading={busy} onClick={submit}>
        Submit request
      </Button>
    </div>
  );
}
