"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { MoneyText } from "@/components/trade/parts";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { useRetry } from "@/lib/use-retry";
import { UploadError, aftersaleApi, giftDeduction, giftHandling, refundEstimate, type AfsEligibility } from "@/lib/aftersale";
import { SITE_BUSINESS_ZONE } from "@/lib/site";
import { useTranslations, useLocale } from "next-intl";
import { formatDate, formatDateTime } from "@/lib/format";
import { codeText } from "@/i18n/types";
import { tradeApi, type OrderDetail } from "@/lib/trade";
import { SizedImage } from "@/components/ui/sized-image";
import { accountApi, type AddressResponse } from "@/lib/account";
import { formatAddressWithName } from "@/lib/address";

/**
 * 申请售后（买家端 #13）：选类型、件数与原因（原因决定责任方与是否需要凭证）→ 提交前显示可退金额与面单费 → 政策内即时批准，
 * 政策外转人工；须退赠品时选择随包裹退回或保留并扣款。可选类型、原因与上限全部来自后端 checkEligibility。
 */
export function ReturnRequestView({ orderNo, itemId }: { orderNo: string; itemId: string }) {
  const locale = useLocale();
  const tg = useTranslations("common");
  const ta = useTranslations("lib.aftersale");
  const tr = useTranslations("aftersale.requestViews");
  const [el, setEl] = useState<AfsEligibility | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [type, setType] = useState("");
  const [qty, setQty] = useState(1);
  const [reason, setReason] = useState("");
  const [method, setMethod] = useState("");
  const [description, setDescription] = useState("");
  const [files, setFiles] = useState<string[]>([]);
  // 正在上传第几个 / 共几个（review 2026-12-19）：上传期间显示进度，并禁用文件选择与提交
  const [uploading, setUploading] = useState<{ current: number; total: number } | null>(null);
  const [gifts, setGifts] = useState<Record<string, string>>({});
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const router = useRouter();
  // 申请页标明退的是哪件商品（买家自测 2026-12-18：页面只有表单，看不出是哪件）；取不到订单时不显示，不挡申请
  const [line, setLine] = useState<NonNullable<OrderDetail["lines"]>[number] | null>(null);
  const [attempt, retry] = useRetry(() => setError(null));
  // 自提订单的收货地址是门店，叫快递上门取退货要另选地址（cn-#144）
  const [addresses, setAddresses] = useState<AddressResponse[] | null>(null);
  const [addressId, setAddressId] = useState("");

  useEffect(() => {
    tradeApi.order(orderNo).then((o) => setLine((o.lines ?? []).find((l) => String(l.itemId) === itemId) ?? null), () => {});
    aftersaleApi.eligibility(orderNo, itemId).then((v) => {
      setEl(v);
      setType(v.allowedTypes?.[0] ?? "");
      setMethod(v.returnMethods?.[0] ?? "");
      if (!v.pickupAddressRequired) return;
      accountApi.addresses().then(
        (list) => {
          setAddresses(list);
          setAddressId((list.find((a) => a.isDefault) ?? list[0])?.id ?? "");
        },
        setError,
      );
    }, setError);
  }, [orderNo, itemId, attempt]);

  if (error) return <ErrorState error={error} onRetry={retry} />;
  if (!el) return <PageSkeleton />;
  if (el.notAllowedReason) {
    return (
      <div className="max-w-xl space-y-3">
        <h1 className="text-2xl font-semibold">{tr("returnOrRefund")}</h1>
        <p role="alert">{el.notAllowedReason}</p>
        <a className="text-brand-600 underline" href={`/orders/${encodeURIComponent(orderNo)}`}>{tr("backToOrder")}</a>
      </div>
    );
  }

  if (el.virtual) {
    return <VirtualRefundRequest orderNo={orderNo} itemId={itemId} el={el} />;
  }

  // 件数上限：剩余件数；后端按件预估最多列 99 件，下拉同此上限（变更 iteration-5 #744）
  const estimates = el.refundByQuantity ?? [];
  const remaining = Math.max(1, Math.floor(Number(el.maxQuantity ?? "1")));
  const maxQty = estimates.length > 0 ? Math.min(remaining, estimates.length) : remaining;
  const reasons = (el.reasons ?? []).filter((r) => r.code);
  const chosen = reasons.find((r) => r.code === reason);
  const needsReturn = type === "RETURN_REFUND";
  // 赠品（cn-#64）：按本行剩余件数全部申请时才须处理；退货退款缺省随包裹退回，其他类型与免退货保留并扣款（后端同一规则）
  const giftLines = qty === remaining ? (el.giftsToReturn ?? []) : [];
  const giftChoiceOpen = needsReturn && method !== "RETURNLESS";
  const giftPlan = giftLines.map((g) => ({
    giftItemId: g.giftItemId ?? "",
    amount: g.deductIfNotReturned?.amount,
    handling: giftHandling(type, method, gifts[g.giftItemId ?? ""]),
  }));
  const deduction = type === "RESHIP" ? "0.00" : giftDeduction(giftPlan);
  const estimate = refundEstimate(el, type, qty, deduction);
  // 币种跟后端的预估金额走（换货补发的 0.00 没有对应金额时取任一档的币种）；都没有时 MoneyText 用本站币种
  const estimateCurrency = el.refundByQuantity?.[qty - 1]?.currency ?? el.refundByQuantity?.[0]?.currency ?? el.estimatedLabelFee?.currency;
  const labelFee =
    needsReturn && chosen?.responsibility === "BUYER" && (method === "PREPAID_LABEL" || method === "QR_CODE")
      ? el.estimatedLabelFee?.amount
      : undefined;

  const collect = needsReturn && method === "PREPAID_LABEL" && el.pickupAddressRequired === true;

  const onFiles = async (input: HTMLInputElement) => {
    // 先取出文件再清空输入框：清空后同一个文件（比如上传失败的那个）可以再选一次
    const list = Array.from(input.files ?? []);
    input.value = "";
    if (list.length === 0 || uploading) return;
    setNotice(null);
    try {
      for (const [i, f] of list.entries()) {
        setUploading({ current: i + 1, total: list.length });
        const key = await aftersaleApi.upload(f);
        // 传完一个记一个：后面的失败不丢掉前面已传成功的
        setFiles((prev) => [...prev, key]);
      }
    } catch (e) {
      setNotice(e instanceof UploadError ? tg("uploadFailed") : e instanceof Error ? e.message : tr("uploadFailedShort"));
    } finally {
      setUploading(null);
    }
  };

  const submit = async () => {
    if (!reason) {
      setNotice(tr("chooseAReasonNotice"));
      return;
    }
    if (chosen?.requireEvidence && files.length === 0) {
      setNotice(tr("addPhotosNotice"));
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      const r = await aftersaleApi.apply({
        orderNo,
        type,
        items: [{ itemId, quantity: String(qty) }],
        giftChoices: giftPlan.map(({ giftItemId, handling }) => ({ giftItemId, handling })),
        reasonCode: reason,
        description: description || undefined,
        evidenceFileKeys: files,
        returnMethod: needsReturn ? method : undefined,
        pickupAddressId: collect ? addressId : undefined,
      });
      router.push(`/returns/${encodeURIComponent(r.aftersaleNo ?? "")}`);
    } catch (e) {
      setNotice(errorMessage(e, tr("submitFailed")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="max-w-xl space-y-5">
      <h1 className="text-2xl font-semibold">{tr("returnOrRefund")}</h1>
      {line && (
        <div className="flex items-center gap-3 vs-card p-3" data-testid="return-item">
          {line.image && <SizedImage use="thumb" src={line.image} alt="" className="h-16 w-16 shrink-0 rounded-[var(--radius-control)] object-cover" />}
          <span className="min-w-0 text-sm font-medium">{line.title}</span>
        </div>
      )}
      {el.deadline && (
        // 截止按站点业务日显示（中国站北京时间当天 23:59 截止）；无理由期已过时说明只能按质量问题申请（cn-#64）
        <p className="text-sm text-ink-muted">
          {/* 生鲜按小时截止，写到时分（cn-#145） */}
          {tr.rich(el.qualityHours ? "freshEligibleUntil" : el.deadlineKind === "QUALITY" ? "qualityEligibleUntilDate" : "eligibleUntilDate", {
            date: formatDate(el.deadline, locale, { timeZone: SITE_BUSINESS_ZONE, month: "short", day: "numeric", year: "numeric", ...(el.qualityHours ? { hour: "2-digit", minute: "2-digit" } : {}) }),
            time: (chunks) => <time dateTime={el.deadline}>{chunks}</time>,
          })}
        </p>
      )}
      <fieldset className="space-y-2">
        <legend className="font-medium">{tr("whatDoYouNeed")}</legend>
        {(el.allowedTypes ?? []).map((t) => (
          <label key={t} className="flex items-center gap-2 text-sm">
            <input type="radio" name="type" value={t} aria-label={codeText(ta, "type", t)} checked={type === t} onChange={() => setType(t)} />
            {codeText(ta, "type", t)}
          </label>
        ))}
      </fieldset>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">{tr("quantity")}</span>
        <select aria-label={tr("quantity")} value={qty} onChange={(e) => setQty(Number(e.target.value))} className="vs-box p-2">
          {Array.from({ length: maxQty }, (_, i) => i + 1).map((n) => (
            <option key={n} value={n}>
              {n}
            </option>
          ))}
        </select>
      </label>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">{tr("reason")}</span>
        <select aria-label={tr("reason")} value={reason} onChange={(e) => setReason(e.target.value)} className="vs-box p-2">
          <option value="">{tr("chooseAReason")}</option>
          {reasons.map((r) => (
            <option key={r.code} value={r.code}>
              {codeText(ta, "reason", r.code, r.name)}
            </option>
          ))}
        </select>
      </label>
      {needsReturn && (el.returnMethods ?? []).length > 0 && (
        <fieldset className="space-y-2">
          <legend className="font-medium">{tr("howWillYouReturnIt")}</legend>
          {(el.returnMethods ?? []).map((m) => (
            <label key={m} className="flex items-center gap-2 text-sm">
              <input type="radio" name="method" value={m} aria-label={codeText(ta, "returnMethod", m)} checked={method === m} onChange={() => setMethod(m)} />
              {codeText(ta, "returnMethod", m)}
            </label>
          ))}
        </fieldset>
      )}
      {collect && addresses && (addresses.length > 0 ? (
        <label className="flex flex-col gap-1 text-sm">
          <span className="font-medium">{tr("collectFrom")}</span>
          <select aria-label={tr("collectFrom")} value={addressId} onChange={(e) => setAddressId(e.target.value)} className="vs-box p-2">
            {addresses.map((a) => (
              <option key={a.id} value={a.id}>{formatAddressWithName(a.address)}</option>
            ))}
          </select>
          <span className="text-ink-muted">{tr("collectFromHint")}</span>
        </label>
      ) : (
        <p className="text-sm">{tr.rich("addCollectAddress", { link: (chunks) => <a className="text-brand-600 underline" href="/account/addresses">{chunks}</a> })}</p>
      ))}
      {!giftChoiceOpen &&
        giftLines.map((g) => (
          <p key={g.giftItemId} className="text-sm" data-testid="gift-kept">
            {tr.rich("giftKeptDeducted", { title: g.title ?? "", moneyText: () => <MoneyText value={g.deductIfNotReturned} /> })}
          </p>
        ))}
      {giftChoiceOpen && giftLines.map((g) => (
        <fieldset key={g.giftItemId} className="space-y-1 text-sm">
          <legend className="font-medium">{tr.rich("freeGiftReturnItWith", { title: g.title ?? "", moneyText: () => <MoneyText value={g.deductIfNotReturned} /> })}
          </legend>
          {(
            [
              ["RETURN", tr("returnTheGift")],
              ["KEEP_DEDUCT", tr("keepTheGift")],
            ] as const
          ).map(([v, label]) => (
            <label key={v} className="mr-4 inline-flex items-center gap-1">
              <input
                type="radio"
                name={`gift-${g.giftItemId}`}
                checked={giftHandling(type, method, gifts[g.giftItemId ?? ""]) === v}
                onChange={() => setGifts((prev) => ({ ...prev, [g.giftItemId ?? ""]: v }))}
              />
              {label}
            </label>
          ))}
        </fieldset>
      ))}
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">{tr("tellUsMoreOptional")}</span>
        <textarea value={description} onChange={(e) => setDescription(e.target.value)} className="vs-box p-2" maxLength={1000} />
      </label>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">{tr("photosOrVideo")}{chosen?.requireEvidence ? tr("required") : ""}</span>
        <input
          type="file"
          accept="image/jpeg,image/png,image/webp,video/mp4"
          multiple
          disabled={uploading !== null}
          onChange={(e) => void onFiles(e.currentTarget)}
        />
        {uploading && (
          <span role="status" className="text-ink-muted" data-testid="upload-progress">
            {tr("uploadingProgress", { current: String(uploading.current), total: String(uploading.total) })}
          </span>
        )}
        {files.length > 0 && <span className="text-ink-muted">{tr("fileSAdded", { length: String(files.length) })}</span>}
      </label>
      {/* 说明文字放在 <dl> 外面：<dl> 的直接子元素只能是 dt / dd 或包住它们的 div（review 2026-12-19） */}
      <div className="space-y-1 vs-box p-3 text-sm">
      <dl className="space-y-1" aria-label={tr("refundEstimate")}>
        <div className="flex justify-between">
          <dt>{tr("estimatedRefund")}</dt>
          <dd data-testid="refund-estimate">
            {estimate !== undefined ? <MoneyText value={{ amount: estimate, currency: estimateCurrency }} /> : null}
          </dd>
        </div>
        {deduction !== "0.00" && (
          <div className="flex justify-between">
            <dt>{tr("giftKeptDeduction")}</dt>
            <dd data-testid="gift-deduction">
              <MoneyText value={{ amount: deduction, currency: estimateCurrency }} negative />
            </dd>
          </div>
        )}
        {labelFee && (
          <div className="flex justify-between">
            <dt>{tr("returnLabelFee")}</dt>
            <dd>
              <MoneyText value={{ amount: labelFee, currency: el.estimatedLabelFee?.currency }} negative />
            </dd>
          </div>
        )}
      </dl>
        {el.policyIn && <p className="text-ink-muted">{tr("requestsWithinOurReturnPolicy")}</p>}
      </div>
      {notice && (
        <p role="alert" className="text-sm text-danger-600">
          {notice}
        </p>
      )}
      <Button loading={busy} disabled={uploading !== null || (collect && !addressId)} onClick={submit}>{tr("submitRequest")}</Button>
    </div>
  );
}

/**
 * 没收到包裹（买家端 #12 / “没收到包裹”流程）：签收不足 48 小时先提示等待与排查；之后提交，系统核对签收证明与账号情况后退款或补发，
 * 需要人工判断的由客服联系。是否“太早”由后端判定（AFTERSALE_NOT_RECEIVED_TOO_EARLY）。
 */
export function NotReceivedView({ orderNo }: { orderNo: string }) {
  const tr = useTranslations("aftersale.requestViews");
  const [reship, setReship] = useState(false);
  // 自提订单没有投递，也不提供补发（cn-#144）
  const [pickup, setPickup] = useState(false);
  useEffect(() => {
    tradeApi.order(orderNo).then((o) => setPickup(!!o.pickup), () => {});
  }, [orderNo]);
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
      setNotice(errorMessage(e, tr("submitFailed")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="max-w-xl space-y-4">
      <h1 className="text-2xl font-semibold">{tr("didntGetYourPackage")}</h1>
      {!pickup && (
        <>
      <ul className="list-disc pl-5 text-sm">
        <li>{tr("checkAroundYourDoorMailbox")}</li>
        <li>{tr("askNeighborsOrPeopleIn")}</li>
        <li>{tr("packagesMarkedDeliveredSometimesArrive")}</li>
      </ul>
      <fieldset className="space-y-2 text-sm">
        <legend className="font-medium">{tr("whatWouldYouLike")}</legend>
        <label className="flex items-center gap-2">
          <input type="radio" name="resolution" checked={!reship} onChange={() => setReship(false)} />{tr("refund")}</label>
        <label className="flex items-center gap-2">
          <input type="radio" name="resolution" checked={reship} onChange={() => setReship(true)} />{tr("sendAReplacement")}</label>
      </fieldset>
        </>
      )}
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">{tr("anythingElseWeShouldKnow")}</span>
        <textarea value={description} onChange={(e) => setDescription(e.target.value)} className="vs-box p-2" maxLength={1000} />
      </label>
      {notice && (
        <p role="alert" className="text-sm text-danger-600">
          {notice}
        </p>
      )}
      <Button loading={busy} onClick={submit}>{tr("reportNotReceived")}</Button>
    </div>
  );
}

/**
 * 服务券 / 数字凭证仅退款（迭代 5 切片 5A）：服务券选退几次（默认全部剩余），凭证选退几份（只有未查看的可直接退）；
 * 金额由后端按履约报价计算（服务券按次折算），已查看的凭证只能以“凭证无效”申请、由客服核实。
 */
function VirtualRefundRequest({ orderNo, itemId, el }: { orderNo: string; itemId: string; el: AfsEligibility }) {
  const tr = useTranslations("aftersale.requestViews");
  const ta = useTranslations("lib.aftersale");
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
      setNotice(tr("chooseAReasonNotice"));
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
      setNotice(errorMessage(e, tr("submitFailed")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="max-w-xl space-y-5">
      <h1 className="text-2xl font-semibold">{tr("requestARefund")}</h1>
      {review && (
        <p role="note" className="text-sm">
          {v.block === "CREDENTIAL_VIEWED"
            ? tr("thisCodeHasAlreadyBeen")
            : tr("thisVoucherIsNonRefundable")}
        </p>
      )}
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">{voucher ? tr("usesToRefund") : tr("codesToRefund")}</span>
        <select
          aria-label={voucher ? tr("usesToRefund") : tr("codesToRefund")}
          value={count}
          onChange={(e) => setCount(Number(e.target.value))}
          className="vs-box p-2"
        >
          {Array.from({ length: max }, (_, i) => i + 1).map((n) => (
            <option key={n} value={n}>
              {n}
            </option>
          ))}
        </select>
      </label>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">{tr("reason")}</span>
        <select aria-label={tr("reason")} value={reason} onChange={(e) => setReason(e.target.value)} className="vs-box p-2">
          <option value="">{tr("chooseAReason")}</option>
          {reasons.map((r) => (
            <option key={r.code} value={r.code}>
              {codeText(ta, "reason", r.code, r.name)}
            </option>
          ))}
        </select>
      </label>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">{tr("detailsOptional")}</span>
        <textarea
          aria-label={tr("details")}
          value={description}
          onChange={(e) => setDescription(e.target.value)}
          className="vs-box p-2"
          maxLength={1000}
        />
      </label>
      <p className="text-sm">
        {count === max ? tr("refund") : tr("refundForAllRemaining")}: <MoneyText value={v.amount} />
        {voucher && count !== max ? tr("aPartialRefundIsProrated") : ""}
      </p>
      {notice && <p role="alert" className="text-sm text-danger">{notice}</p>}
      <Button loading={busy} onClick={submit}>{tr("submitRequest")}</Button>
    </div>
  );
}
