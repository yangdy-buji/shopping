"use client";

import { errorMessage, randomUuid } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { useEffect, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { UploadError } from "@/lib/aftersale";
import { COMPLAINT_REASONS, COMPLAINT_TARGETS, csApi } from "@/lib/cs";
import { tradeApi } from "@/lib/trade";
import { useTranslations } from "next-intl";
import { shrinkUpload } from "@/lib/shrink-upload";

/**
 * 发起投诉（买家端“订单详情 → File a complaint”；客服 §3.2，迭代 5 切片 5D）：对象、原因、描述与证据（照片或视频，最多 9 个，
 * 预签名 PUT 直传）。投诉商品时从订单行里选（后端校验商品属于该订单）。同一订单同一原因已有未结投诉时后端返回已有工单，页面直接跳到该服务单。
 */
export function ComplaintForm({ orderNo, offerId: initialOffer }: { orderNo: string; offerId?: string }) {
  const tg = useTranslations("common");
  const tc = useTranslations("lib.cs");
  const tr = useTranslations("cs.complaintForm");
  const router = useRouter();
  const [items, setItems] = useState<{ offerId: string; title: string }[]>([]);
  const [offerId, setOfferId] = useState(initialOffer ?? "");
  const [target, setTarget] = useState("OFFER");
  useEffect(() => {
    tradeApi.order(orderNo).then(
      (o) => {
        const seen = new Set<string>();
        const lines = (o.lines ?? [])
          .filter((l) => l.offerId && !seen.has(l.offerId) && seen.add(l.offerId))
          .map((l) => ({ offerId: l.offerId ?? "", title: l.title ?? "" }));
        setItems(lines);
        setOfferId((cur) => cur || lines[0]?.offerId || "");
      },
      () => setItems([]),
    );
  }, [orderNo]);
  const [reasonCode, setReasonCode] = useState("");
  const [description, setDescription] = useState("");
  const [files, setFiles] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [requestId] = useState(() => randomUuid());

  const onFiles = async (list: FileList | null) => {
    if (!list) return;
    setError(null);
    try {
      const keys: string[] = [];
      for (const original of Array.from(list)) {
        const f = await shrinkUpload(original);
        const put = await csApi.evidenceUpload(f.type, f.size);
        const res = await fetch(put.uploadUrl ?? "", { method: "PUT", body: f, headers: { "Content-Type": f.type } });
        if (!res.ok) throw new UploadError();
        keys.push(put.fileKey ?? "");
      }
      setFiles((prev) => [...prev, ...keys].slice(0, 9));
    } catch (e) {
      setError(errorMessage(e, tg("uploadFailed")));
    }
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!reasonCode || !description.trim()) {
      setError(tr("reasonRequired"));
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const c = await csApi.complain(
        {
          orderNo,
          target,
          offerId: target === "OFFER" && offerId ? offerId : undefined,
          reasonCode,
          description: description.trim(),
          evidenceFileKeys: files,
        },
        requestId,
      );
      router.push(`/account/cases/${encodeURIComponent(c.caseNo ?? "")}`);
    } catch (err) {
      setError(errorMessage(err, tr("sendFailed")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} className="space-y-4" noValidate aria-label={tr("complaintForm")}>
      <h1 className="text-2xl font-semibold">{tr("fileAComplaint")}</h1>
      <p className="text-sm text-ink-muted">{tr("orderOurTeamReviewsComplaints", { orderNo })}</p>
      <fieldset className="space-y-1">
        <legend className="text-sm font-medium">{tr("whatIsYourComplaintAbout")}</legend>
        {COMPLAINT_TARGETS.map((t) => (
          <label key={t} className="flex items-center gap-2 text-sm">
            <input type="radio" name="target" value={t} checked={target === t} onChange={() => setTarget(t)} />
            {tc(`complaintTargets.${t}`)}
          </label>
        ))}
      </fieldset>
      {target === "OFFER" && (
        <div className="flex flex-col gap-1">
          <label htmlFor="complaint-item" className="text-sm font-medium">{tr("item")}</label>
          <select id="complaint-item" className="vs-field" value={offerId} onChange={(e) => setOfferId(e.target.value)}>
            {items.map((i) => (
              <option key={i.offerId} value={i.offerId}>
                {i.title}
              </option>
            ))}
          </select>
        </div>
      )}
      <div className="flex flex-col gap-1">
        <label htmlFor="complaint-reason" className="text-sm font-medium">{tr("reason")}</label>
        <select
          id="complaint-reason"
          className="vs-field"
          value={reasonCode}
          onChange={(e) => setReasonCode(e.target.value)}
        >
          <option value="">{tr("chooseAReason")}</option>
          {COMPLAINT_REASONS.map((r) => (
            <option key={r} value={r}>
              {tc(`complaintReasons.${r}`)}
            </option>
          ))}
        </select>
      </div>
      <div className="flex flex-col gap-1">
        <label htmlFor="complaint-description" className="text-sm font-medium">{tr("whatHappened")}</label>
        <textarea
          id="complaint-description"
          className="vs-field"
          rows={5}
          maxLength={2000}
          value={description}
          onChange={(e) => setDescription(e.target.value)}
        />
      </div>
      <label className="flex flex-col gap-1 text-sm">
        <span className="font-medium">{tr("photosOrVideoOptionalUp")}</span>
        <input type="file" accept="image/jpeg,image/png,image/webp,video/mp4" multiple onChange={(e) => onFiles(e.target.files)} />
        {files.length > 0 && <span className="text-ink-muted">{tr("fileSAdded", { length: String(files.length) })}</span>}
      </label>
      {error && (
        <p role="alert" className="text-sm text-danger-600">
          {error}
        </p>
      )}
      <Button type="submit" loading={busy}>{tr("submitComplaint")}</Button>
    </form>
  );
}
