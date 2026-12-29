"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useCallback, useEffect, useState, type FormEvent } from "react";
import { useLocale, useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { TextField } from "@/components/ui/text-field";
import { formatDate } from "@/lib/format";
import {
  canChangeTitle,
  invoiceApi,
  issuedBlue,
  moneyOf,
  validTaxNo,
  type InvoiceTitleInput,
  type InvoiceView,
} from "@/lib/invoice";
import { MoneyText } from "./parts";

/**
 * 买家电子发票（中国站 C4-2c1，cn-#45；接口 C3-4c cn-#39）：订单详情按子单申请开票或改抬头，确认收货（子单完成）后开具，
 * 开具后可下载 PDF / OFD；账户页“我的发票”列出全部申请。是否可申请以服务端为准（已付款、未关闭）。
 */

const STATUSES = [
  "PENDING",
  "ISSUING",
  "ISSUED",
  "RED_MANUAL",
  "FAILED",
  "CANCELED",
] as const;

function statusKey(s: string | undefined): (typeof STATUSES)[number] {
  return STATUSES.find((x) => x === s) ?? "PENDING";
}

/** 订单详情里的发票区：没有申请时给“申请开票”，有申请时显示状态、抬头与下载。 */
export function InvoicePanel({
  orderNo,
  orderStatus,
  cancelRequested,
}: {
  orderNo: string;
  orderStatus?: string;
  /** 订单正在取消（付款后申请取消、退款未完成）：取消大概率成功，不给“申请开票”（cn-trial #6） */
  cancelRequested?: boolean;
}) {
  const t = useTranslations("trade.invoices");
  const [view, setView] = useState<InvoiceView | null | undefined>(undefined);
  const [editing, setEditing] = useState(false);
  const [error, setError] = useState<string>();

  useEffect(() => {
    let alive = true;
    invoiceApi.get(orderNo).then(
      (v) => alive && setView(v),
      (e) => {
        if (!alive) return;
        // 没有申请：INVOICE_NOT_FOUND；本站不开发票（INVOICE_DISABLED，美国站 404）时整块不显示
        if (e instanceof ApiError && e.code === "INVOICE_NOT_FOUND") {
          setView(null);
        } else if (!(
          e instanceof ApiError &&
          (e.code === "INVOICE_DISABLED" || e.status === 404)
        )) {
          setError(errorMessage(e, t("loadFailed")));
        }
      },
    );
    return () => {
      alive = false;
    };
  }, [orderNo, t]);

  // 待付款、已关闭、正在取消且没有申请：不能申请，不显示
  if (view === null && (orderStatus === "WAIT_PAY" || orderStatus === "CLOSED" || cancelRequested))
    return null;
  if (view === undefined) {
    return error ? (
      <p role="alert" className="text-sm text-danger-600">
        {error}
      </p>
    ) : null;
  }

  return (
    <section
      aria-labelledby="invoice-h"
      className="space-y-3 vs-card p-4"
      data-testid="invoice-panel"
    >
      <h2 id="invoice-h" className="font-semibold">
        {t("title")}
      </h2>
      {view && <InvoiceSummary view={view} />}
      {view?.sellerId && <p className="text-sm text-ink-muted">{t("issuedBySeller")}</p>}
      {editing ? (
        <InvoiceTitleForm
          initial={view}
          onCancel={() => setEditing(false)}
          onSave={async (title) => {
            setView(await invoiceApi.apply(orderNo, title));
            setEditing(false);
          }}
        />
      ) : !view ? (
        <div className="space-y-2">
          <p className="text-sm text-ink-muted">{t("notRequested")}</p>
          <Button variant="secondary" onClick={() => setEditing(true)}>
            {t("request")}
          </Button>
        </div>
      ) : (
        canChangeTitle(view) && (
          <Button variant="ghost" onClick={() => setEditing(true)}>
            {t("changeTitle")}
          </Button>
        )
      )}
    </section>
  );
}

/** 状态、抬头与已开具的发票（下载链接）。 */
function InvoiceSummary({ view }: { view: InvoiceView }) {
  const t = useTranslations("trade.invoices");
  const locale = useLocale();
  const blue = issuedBlue(view);
  return (
    <div className="space-y-2 text-sm">
      <p>
        <span className="font-medium">
          {t(`status.${statusKey(view.status)}`)}
        </span>
        {" · "}
        {t(
          view.company
            ? view.special
              ? "kindSpecial"
              : "kindCompany"
            : "kindPersonal",
        )}
      </p>
      <p className="text-ink-muted">
        {view.titleName}
        {view.company && view.taxNo ? ` · ${view.taxNo}` : ""}
      </p>
      {blue.length > 0 && (
        <ul className="space-y-1">
          {blue.map((r) => (
            <li
              key={r.recordNo}
              className="flex flex-wrap items-center gap-x-3"
            >
              <span>{t("invoiceNo", { no: r.invoiceNo ?? "" })}</span>
              {moneyOf(r.amount) && <MoneyText value={moneyOf(r.amount)} />}
              {r.issuedAt && (
                <span className="text-ink-muted">
                  {formatDate(r.issuedAt, locale)}
                </span>
              )}
              {r.pdfUrl && (
                <a
                  className="text-brand-600 underline"
                  href={r.pdfUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                >
                  {t("downloadPdf")}
                </a>
              )}
              {r.ofdUrl && (
                <a
                  className="text-brand-600 underline"
                  href={r.ofdUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                >
                  {t("downloadOfd")}
                </a>
              )}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/** 抬头表单：个人 / 单位；单位须税号，可选开专票（再填地址电话、开户行与账号）；邮箱选填（接收发票）。 */
export function InvoiceTitleForm({
  initial,
  onSave,
  onCancel,
}: {
  initial?: InvoiceView | null;
  onSave: (title: InvoiceTitleInput) => Promise<unknown>;
  onCancel: () => void;
}) {
  const t = useTranslations("trade.invoices");
  const tg = useTranslations("common");
  const [company, setCompany] = useState(initial?.company ?? false);
  const [special, setSpecial] = useState(initial?.special ?? false);
  const [name, setName] = useState(initial?.titleName ?? "");
  const [taxNo, setTaxNo] = useState(initial?.taxNo ?? "");
  const [email, setEmail] = useState("");
  const [address, setAddress] = useState("");
  const [phone, setPhone] = useState("");
  const [bankName, setBankName] = useState("");
  const [bankAccount, setBankAccount] = useState("");
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [error, setError] = useState<string>();
  const [busy, setBusy] = useState(false);

  const validate = useCallback(() => {
    const e: Record<string, string> = {};
    if (!name.trim())
      e.name = t(company ? "companyNameRequired" : "personalNameRequired");
    if (company && !validTaxNo(taxNo.trim().toUpperCase()))
      e.taxNo = t("taxNoInvalid");
    if (email.trim() && !/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email.trim()))
      e.email = t("emailInvalid");
    return e;
  }, [company, email, name, t, taxNo]);

  async function submit(ev: FormEvent) {
    ev.preventDefault();
    const e = validate();
    setErrors(e);
    setError(undefined);
    if (Object.keys(e).length > 0) return;
    setBusy(true);
    try {
      await onSave({
        company,
        special: company && special,
        name: name.trim(),
        taxNo: company ? taxNo.trim().toUpperCase() : undefined,
        email: email.trim() || undefined,
        ...(company && special
          ? {
              address: address.trim(),
              phone: phone.trim(),
              bankName: bankName.trim(),
              bankAccount: bankAccount.trim(),
            }
          : {}),
      });
    } catch (err) {
      setError(err instanceof ApiError ? err.message : tg("genericError"));
    } finally {
      setBusy(false);
    }
  }

  return (
    <form
      onSubmit={submit}
      noValidate
      className="space-y-3"
      aria-label={t("titleForm")}
    >
      {error && (
        <p role="alert" className="text-sm text-danger-600">
          {error}
        </p>
      )}
      <fieldset className="flex gap-4 text-sm">
        <legend className="sr-only">{t("titleType")}</legend>
        <label className="flex items-center gap-1">
          <input
            type="radio"
            name="invoice-kind"
            checked={!company}
            onChange={() => setCompany(false)}
          />
          {t("kindPersonal")}
        </label>
        <label className="flex items-center gap-1">
          <input
            type="radio"
            name="invoice-kind"
            checked={company}
            onChange={() => setCompany(true)}
          />
          {t("kindCompany")}
        </label>
      </fieldset>
      <TextField
        label={t(company ? "companyName" : "personalName")}
        required
        value={name}
        error={errors.name}
        onChange={(e) => setName(e.target.value)}
      />
      {company && (
        <>
          <TextField
            label={t("taxNo")}
            required
            value={taxNo}
            error={errors.taxNo}
            hint={t("taxNoHint")}
            onChange={(e) => setTaxNo(e.target.value)}
          />
          <label className="flex items-center gap-2 text-sm">
            <input
              type="checkbox"
              checked={special}
              onChange={(e) => setSpecial(e.target.checked)}
            />
            {t("special")}
          </label>
          {special && (
            <>
              <TextField
                label={t("companyAddress")}
                value={address}
                onChange={(e) => setAddress(e.target.value)}
              />
              <TextField
                label={t("companyPhone")}
                value={phone}
                onChange={(e) => setPhone(e.target.value)}
              />
              <TextField
                label={t("bankName")}
                value={bankName}
                onChange={(e) => setBankName(e.target.value)}
              />
              <TextField
                label={t("bankAccount")}
                value={bankAccount}
                onChange={(e) => setBankAccount(e.target.value)}
              />
            </>
          )}
        </>
      )}
      <TextField
        label={t("emailOptional")}
        type="email"
        value={email}
        error={errors.email}
        onChange={(e) => setEmail(e.target.value)}
      />
      <p className="text-xs text-ink-muted">{t("issueAfterReceipt")}</p>
      <div className="flex gap-2">
        <Button type="submit" loading={busy}>
          {t("submit")}
        </Button>
        <Button type="button" variant="ghost" onClick={onCancel}>
          {t("cancel")}
        </Button>
      </div>
    </form>
  );
}

/** 账户页“我的发票”：全部开票申请，新的在前，点订单号去订单详情。 */
export function MyInvoices() {
  const t = useTranslations("trade.invoices");
  const [items, setItems] = useState<InvoiceView[] | null>(null);
  const [error, setError] = useState<unknown>();
  const load = useCallback(() => {
    invoiceApi.list().then(setItems, setError);
  }, []);
  useEffect(load, [load]);

  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!items) return <PageSkeleton />;
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">{t("myInvoices")}</h1>
      {items.length === 0 ? (
        <p className="text-sm text-ink-muted">{t("noInvoices")}</p>
      ) : (
        <ul className="space-y-3">
          {items.map((v) => (
            <li
              key={v.orderNo}
              className="space-y-1 vs-card p-4"
            >
              <Link
                className="text-sm font-medium underline"
                href={`/orders/${encodeURIComponent(v.orderNo ?? "")}`}
              >
                {t("order", { orderNo: v.orderNo ?? "" })}
              </Link>
              <InvoiceSummary view={v} />
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
