"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useState, type FormEvent } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { GENERIC_ERROR } from "@/lib/copy";
import { REPORT_KINDS, csApi } from "@/lib/cs";
import { newRequestId } from "@/lib/privacy";

/** 后端缺项字段 → 表单上的说明。 */
const FIELD_LABELS: Record<string, string> = {
  workDescription: "a description of the copyrighted work or trademark",
  infringingUrls: "the link(s) to the material",
  offerIds: "the item you are reporting",
  description: "a description of the problem",
  name: "your full name",
  email: "your email",
  phone: "your phone number",
  address: "your mailing address",
  goodFaithStatement: "the good-faith statement",
  accuracyStatement: "the accuracy statement",
  signature: "your electronic signature",
};

/**
 * 举报与侵权通知（公开表单，迭代 5 切片 5D；客服 §3.3）：违禁 / 仿冒 / 其他举报只需说明与联系邮箱；版权（DMCA）与商标通知须填齐
 * 17 U.S.C. §512(c)(3) 要素（作品说明、侵权链接、姓名、地址、电话、邮箱、两项声明与电子签名），后端同样校验。游客可提交；
 * 启用人机验证时先完成挑战；限频 429 时提示稍后再试。
 */
export function ReportForm({ offerId, defaultKind = "PROHIBITED_ITEM" }: { offerId?: string; defaultKind?: string }) {
  const challenge = useChallenge();
  const [requestId, setRequestId] = useState(newRequestId);
  const [kind, setKind] = useState(defaultKind);
  const [form, setForm] = useState({
    url: "",
    description: "",
    workDescription: "",
    name: "",
    email: "",
    phone: "",
    address: "",
    signature: "",
  });
  const [goodFaith, setGoodFaith] = useState(false);
  const [accuracy, setAccuracy] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const [caseNo, setCaseNo] = useState<string>();
  const ip = REPORT_KINDS.find((k) => k.value === kind)?.ip ?? false;
  const set = (k: keyof typeof form) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(undefined);
    try {
      const urls = form.url
        .split(/\s+/)
        .map((u) => u.trim())
        .filter(Boolean);
      const r = await csApi.report({
        requestId,
        kind,
        offerIds: offerId ? [offerId] : [],
        infringingUrls: urls,
        description: ip ? undefined : form.description || undefined,
        workDescription: ip ? form.workDescription || undefined : undefined,
        name: form.name || undefined,
        email: form.email || undefined,
        phone: ip ? form.phone || undefined : undefined,
        address: ip ? form.address || undefined : undefined,
        goodFaithStatement: ip ? goodFaith : undefined,
        accuracyStatement: ip ? accuracy : undefined,
        signature: ip ? form.signature || undefined : undefined,
        challengeToken: challenge.token,
      });
      setCaseNo(r.caseNo);
      setRequestId(newRequestId());
    } catch (err) {
      if (challenge.handle(err)) {
        setError("Please complete the security check below, then send again.");
      } else if (err instanceof ApiError && typeof err.details?.field === "string" && FIELD_LABELS[err.details.field]) {
        setError(`Please add ${FIELD_LABELS[err.details.field]}.`);
      } else {
        setError(errorMessage(err, GENERIC_ERROR));
        challenge.reset();
      }
    } finally {
      setBusy(false);
    }
  };

  if (caseNo) {
    return (
      <p role="status" className="rounded border border-success-700 p-3 text-success-700" data-testid="report-received">
        Thank you. We received your report (reference {caseNo}). We review reports within 2 business days and will email you
        if we take action or need more information.
      </p>
    );
  }
  return (
    <form onSubmit={submit} className="max-w-xl space-y-4" noValidate aria-label="Report form">
      {error && (
        <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">
          {error}
        </p>
      )}
      <div className="space-y-1">
        <label htmlFor="report-kind" className="block font-medium">
          What are you reporting?
        </label>
        <select
          id="report-kind"
          className="min-h-11 rounded-[var(--radius-control)] border border-line px-3"
          value={kind}
          onChange={(e) => setKind(e.target.value)}
        >
          {REPORT_KINDS.map((k) => (
            <option key={k.value} value={k.value}>
              {k.label}
            </option>
          ))}
        </select>
      </div>
      {offerId && <p className="text-sm text-ink-muted">Item ID: {offerId}</p>}
      <TextField
        label={ip ? "Link(s) to the infringing material" : offerId ? "Link to the item (optional)" : "Link to the item"}
        hint="Full web addresses starting with https://, separated by spaces"
        required={!offerId}
        value={form.url}
        onChange={set("url")}
      />
      {ip ? (
        <>
          <div className="space-y-1">
            <label htmlFor="report-work" className="block font-medium">
              Your copyrighted work or trademark *
            </label>
            <textarea
              id="report-work"
              rows={4}
              maxLength={2000}
              className="w-full rounded-[var(--radius-control)] border border-line p-3"
              value={form.workDescription}
              onChange={set("workDescription")}
            />
            <p className="text-xs text-ink-muted">Describe the work, or give the trademark and its registration number.</p>
          </div>
          <TextField label="Full name" autoComplete="name" required value={form.name} onChange={set("name")} />
          <TextField label="Email" type="email" autoComplete="email" required value={form.email} onChange={set("email")} />
          <TextField label="Phone" type="tel" autoComplete="tel" required value={form.phone} onChange={set("phone")} />
          <TextField label="Mailing address" autoComplete="street-address" required value={form.address} onChange={set("address")} />
          <label className="flex items-start gap-2 text-sm">
            <input type="checkbox" checked={goodFaith} onChange={(e) => setGoodFaith(e.target.checked)} />
            <span>
              I have a good-faith belief that use of the material in the manner complained of is not authorized by the owner,
              its agent or the law.
            </span>
          </label>
          <label className="flex items-start gap-2 text-sm">
            <input type="checkbox" checked={accuracy} onChange={(e) => setAccuracy(e.target.checked)} />
            <span>
              The information in this notice is accurate, and under penalty of perjury, I am the owner, or authorized to act on
              behalf of the owner, of the right that is allegedly infringed.
            </span>
          </label>
          <TextField
            label="Electronic signature (type your full name)"
            required
            value={form.signature}
            onChange={set("signature")}
          />
          <p className="text-xs text-ink-muted">
            Knowingly misrepresenting that material is infringing may make you liable for damages (17 U.S.C. §512(f)). See our{" "}
            <Link className="underline" href="/policies/intellectual-property">
              Intellectual Property Policy
            </Link>
            .
          </p>
        </>
      ) : (
        <>
          <div className="space-y-1">
            <label htmlFor="report-description" className="block font-medium">
              What is wrong with this item? *
            </label>
            <textarea
              id="report-description"
              rows={5}
              maxLength={2000}
              className="w-full rounded-[var(--radius-control)] border border-line p-3"
              value={form.description}
              onChange={set("description")}
            />
          </div>
          <TextField
            label="Your email"
            type="email"
            autoComplete="email"
            hint="Optional if you are signed in. We only use it to follow up on this report."
            value={form.email}
            onChange={set("email")}
          />
        </>
      )}
      {challenge.widget}
      <Button type="submit" loading={busy} disabled={challenge.required && !challenge.token}>
        Submit report
      </Button>
    </form>
  );
}
