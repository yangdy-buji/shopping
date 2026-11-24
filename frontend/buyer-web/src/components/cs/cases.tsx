"use client";

import { errorMessage, randomUuid } from "@yuanyuan/api-client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { TextField } from "@/components/ui/text-field";
import {
  INQUIRY_TYPES,
  caseStatusText,
  compensationText,
  csApi,
  dateText,
  rulingText,
  type CaseCompensation,
  type CaseDetail,
  type CaseItem,
  type CasePage,
} from "@/lib/cs";
import { useLocale, useTranslations } from "next-intl";

/**
 * 联系客服（站内表单）：从订单详情进入时带上订单号。在线对话由外部客服工具提供（工具选定后接入，届时带签名买家令牌打开）。
 * 页面写明响应时间（设计：邮件与表单 24 小时内首次回复）。
 */
export function ContactSupportForm({ orderNo }: { orderNo?: string }) {
  const tr = useTranslations("cs.cases");
  const tc = useTranslations("lib.cs");
  const locale = useLocale();
  const router = useRouter();
  const [subType, setSubType] = useState(orderNo ? "ORDER_STATUS" : "OTHER");
  const [subject, setSubject] = useState("");
  const [content, setContent] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [requestId] = useState(() => randomUuid());

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!subject.trim() || !content.trim()) {
      setError(tr("subjectRequired"));
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const c = await csApi.create({ subType, orderNo, subject: subject.trim(), content: content.trim() }, requestId);
      router.push(`/account/cases/${encodeURIComponent(c.caseNo ?? "")}`);
    } catch (err) {
      setError(errorMessage(err, tr("sendFailed")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} className="space-y-4" noValidate>
      <h1 className="text-2xl font-semibold">{tr("contactCustomerService")}</h1>
      <p className="text-sm text-ink-muted">{tr("weUsuallyReplyWithin24")}</p>
      {orderNo && <p className="text-sm">{tr("order", { orderNo })}</p>}
      <div className="flex flex-col gap-1">
        <label htmlFor="cs-type" className="text-sm font-medium">{tr("whatDoYouNeedHelp")}</label>
        <select id="cs-type" className="rounded border border-line p-2" value={subType} onChange={(e) => setSubType(e.target.value)}>
          {INQUIRY_TYPES.map((type) => (
            <option key={type} value={type}>
              {tc(`inquiryTypes.${type}`)}
            </option>
          ))}
        </select>
      </div>
      <TextField label={tr("subject")} required maxLength={255} value={subject} onChange={(e) => setSubject(e.target.value)} />
      <div className="flex flex-col gap-1">
        <label htmlFor="cs-content" className="text-sm font-medium">{tr("message")}</label>
        <textarea
          id="cs-content"
          className="rounded border border-line p-2"
          rows={5}
          maxLength={2000}
          value={content}
          onChange={(e) => setContent(e.target.value)}
        />
      </div>
      {error && (
        <p role="alert" className="text-sm text-danger-600">
          {error}
        </p>
      )}
      <Button type="submit" loading={busy}>{tr("send")}</Button>
    </form>
  );
}

/** 我的服务单列表。 */
export function MyCases() {
  const tr = useTranslations("cs.cases");
  const tc = useTranslations("lib.cs");
  const locale = useLocale();
  const [data, setData] = useState<CasePage | null>(null);
  const [error, setError] = useState<unknown>(null);
  const load = () => csApi.list().then(setData, setError);
  useEffect(() => {
    load();
  }, []);
  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!data) return <PageSkeleton />;
  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{tr("yourSupportRequests")}</h1>
        <Link className="underline" href="/account/cases/new">{tr("contactUs")}</Link>
      </div>
      {(data.items ?? []).length === 0 ? (
        <EmptyState title={tr("noSupportRequests")} description={tr("questionsAboutAnOrderWere")} action={{ label: tr("contactUs"), href: "/account/cases/new" }} />
      ) : (
        <ul className="divide-y divide-line rounded-lg border border-line">
          {(data.items ?? []).map((c) => (
            <li key={c.caseNo} className="flex items-center justify-between p-4">
              <div>
                <a className="font-medium underline" href={`/account/cases/${encodeURIComponent(c.caseNo ?? "")}`}>
                  {c.subject}
                </a>
                <p className="text-sm text-ink-muted">
                  {c.caseNo} · {dateText(c.createdAt, locale)}
                  {c.orderNo ? tr("orderSuffix", { orderNo: c.orderNo }) : ""}
                </p>
                <ExpectedReply at={c.expectedReplyBy} />
              </div>
              <span className="text-sm">{caseStatusText(c.status, tc)}</span>
            </li>
          ))}
        </ul>
      )}
      <MyCompensations />
    </div>
  );
}

/** 服务单详情：对买家可见的消息、补充说明、撤回、结案后评价；赔付记录与赔付券改人工打款。 */
/** 预计回复时间（高峰期时限放宽，买家要知道；已过时后端不给，不做做不到的承诺）。 */
function ExpectedReply({ at }: { at?: string }) {
  const tr = useTranslations("cs.cases");
  const tc = useTranslations("lib.cs");
  const locale = useLocale();
  if (!at) return null;
  return <p className="text-sm text-ink-muted">{tr("weAimToReplyBy", { at: dateText(at, locale) })}</p>;
}

export function CaseDetailView({ caseNo }: { caseNo: string }) {
  const tg = useTranslations("common");
  const tr = useTranslations("cs.cases");
  const tc = useTranslations("lib.cs");
  const locale = useLocale();
  const [data, setData] = useState<CaseDetail | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [reply, setReply] = useState("");
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [score, setScore] = useState(5);
  const load = () => csApi.detail(caseNo).then(setData, setError);
  useEffect(() => {
    csApi.detail(caseNo).then(setData, setError);
  }, [caseNo]);

  const act = async (action: () => Promise<unknown>, ok: string) => {
    setBusy(true);
    setNotice(null);
    try {
      await action();
      setNotice(ok);
      await load();
    } catch (e) {
      setNotice(errorMessage(e, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };

  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!data) return <PageSkeleton />;
  const can = (a: string) => data.actions?.includes(a) ?? false;
  const s = data.summary ?? ({} as CaseItem);
  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold">{s.subject}</h1>
        <p className="text-sm text-ink-muted">
          {s.caseNo} · {caseStatusText(s.status, tc)}
          {s.orderNo ? tr("orderSuffix", { orderNo: s.orderNo }) : ""}
        </p>
        <ExpectedReply at={s.expectedReplyBy} />
        {data.resolutionSummary && <p className="mt-2">{tr("resolution", { resolutionSummary: data.resolutionSummary })}</p>}
      </div>
      {data.complaint && (
        <section aria-labelledby="complaint-h" className="space-y-1 rounded-lg border border-line p-4 text-sm">
          <h2 id="complaint-h" className="font-semibold">{tr("yourComplaint")}</h2>
          <p>{data.complaint.description}</p>
          {(data.complaint.evidenceUrls ?? []).length > 0 && (
            <p className="text-ink-muted">{tr("fileSAttached", { length: String((data.complaint.evidenceUrls ?? []).length) })}</p>
          )}
          {rulingText(data.complaint.ruling, tc) && (
            <p data-testid="complaint-ruling">
              <strong>{rulingText(data.complaint.ruling, tc)}.</strong> {data.complaint.rulingReason}
            </p>
          )}
        </section>
      )}
      <ol className="space-y-3" aria-label={tr("messages")}>
        {(data.messages ?? [])
          .filter((m) => m.content)
          .map((m, i) => (
            <li key={i} className={m.fromSupport ? "rounded-lg bg-surface-muted p-3" : "rounded-lg border border-line p-3"}>
              <p className="text-xs text-ink-muted">
                {m.fromSupport ? tr("customerService") : tr("you")} · {dateText(m.at, locale)}
              </p>
              <p className="whitespace-pre-wrap">{m.content}</p>
            </li>
          ))}
      </ol>
      {notice && (
        <p role="status" className="text-sm">
          {notice}
        </p>
      )}
      {can("REPLY") && (
        <div className="space-y-2">
          <label htmlFor="cs-reply" className="text-sm font-medium">{tr("addAReply")}</label>
          <textarea id="cs-reply" className="w-full rounded border border-line p-2" rows={3} maxLength={2000} value={reply} onChange={(e) => setReply(e.target.value)} />
          <Button
            loading={busy}
            disabled={!reply.trim()}
            onClick={() =>
              act(async () => {
                await csApi.reply(caseNo, reply.trim());
                setReply("");
              }, tr("replySent"))
            }
          >{tr("sendReply")}</Button>
        </div>
      )}
      {can("RATE") && (
        <div className="space-y-2">
          <label htmlFor="cs-score" className="text-sm font-medium">{tr("howDidWeDo")}</label>
          <select id="cs-score" className="rounded border border-line p-2" value={score} onChange={(e) => setScore(Number(e.target.value))}>
            {[5, 4, 3, 2, 1].map((n) => (
              <option key={n} value={n}>
                {tr("star", { n: String(n) })}{n > 1 ? "s" : ""}
              </option>
            ))}
          </select>
          <Button variant="secondary" loading={busy} onClick={() => act(() => csApi.rate(caseNo, score), tr("thanksForFeedback"))}>{tr("submitRating")}</Button>
        </div>
      )}
      {can("WITHDRAW") && (
        <Button variant="ghost" loading={busy} onClick={() => act(() => csApi.withdraw(caseNo), tr("requestWithdrawn"))}>{tr("withdrawRequest")}</Button>
      )}
      {(data.compensations ?? []).length > 0 && <CompensationList items={data.compensations ?? []} onChanged={load} />}
    </div>
  );
}

/** 我的赔付。 */
export function MyCompensations() {
  const [items, setItems] = useState<CaseCompensation[] | null>(null);
  const load = () => csApi.compensations().then(setItems, () => setItems([]));
  useEffect(() => {
    load();
  }, []);
  if (!items || items.length === 0) return null;
  return <CompensationList items={items} onChanged={load} />;
}

function CompensationList({ items, onChanged }: { items: CaseCompensation[]; onChanged: () => void }) {
  const tr = useTranslations("cs.cases");
  const tc = useTranslations("lib.cs");
  const locale = useLocale();
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const switchToManual = async (no: string) => {
    setBusy(no);
    setNotice(null);
    try {
      await csApi.switchToManual(no);
      setNotice(tr("switchedToPayout"));
      onChanged();
    } catch (e) {
      setNotice(errorMessage(e, tr("switchFailed")));
    } finally {
      setBusy(null);
    }
  };
  return (
    <section aria-labelledby="comp-h" className="space-y-2">
      <h2 id="comp-h" className="text-lg font-semibold">{tr("yourCompensation")}</h2>
      {notice && (
        <p role="status" className="text-sm">
          {notice}
        </p>
      )}
      <ul className="divide-y divide-line rounded-lg border border-line">
        {items.map((c) => (
          <li key={c.compensationNo} className="flex items-center justify-between p-4">
            <span>{compensationText(c, tc, locale)}</span>
            {c.switchable && (
              <Button variant="secondary" loading={busy === c.compensationNo} onClick={() => switchToManual(c.compensationNo ?? "")}>{tr("getAPayoutInstead")}</Button>
            )}
          </li>
        ))}
      </ul>
    </section>
  );
}
