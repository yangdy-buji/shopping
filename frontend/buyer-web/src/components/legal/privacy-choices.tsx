"use client";

import { errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { useConsent } from "@/components/consent/consent-provider";
import { Button } from "@/components/ui/button";
import { readBrowserConsent } from "@/lib/consent";
import {
  exportUrl,
  newRequestId,
  privacyApi,
  REQUEST_STATUS_TEXT,
  REQUEST_TYPE_TEXT,
  US_STATES,
  type PrivacyRequestItem,
  type PrivacyRequestType,
} from "@/lib/privacy";
import { useSession } from "@/lib/session";

/**
 * Your Privacy Choices（隐私与合规“隐私选择”；买家端 #19、#20）：
 * - 退出出售 / 共享：游客可直接提交（无需登录），同时把本浏览器的广告类同意关闭；GPC 时显示“已识别”；
 * - 敏感个人信息：说明平台不出于需要“限制”权利的目的使用；
 * - 访问 / 导出 / 更正：须登录（登录即邮箱验证码验证身份），提交后显示请求号与 45 天期限，列出我的请求；完成的访问 / 导出 30 天内可下载；
 * - 删除：即注销账号，统一走账号页的注销流程（二次确认、15 分钟内登录过、没有未完结订单；设计变更 iteration-4 #316、#317）。
 */
export function PrivacyChoicesPanel() {
  const consent = useConsent();
  const session = useSession();
  const [optOutState, setOptOutState] = useState<{ status: "idle" | "busy" | "done" | "error"; message?: string }>({
    status: "idle",
  });

  const optOut = async () => {
    setOptOutState({ status: "busy" });
    // 先关闭本浏览器的广告类同意（同步写一方 Cookie），再登记请求
    consent.save({ analytics: consent.analytics, advertising: false }, "FORM");
    const visitorId = readBrowserConsent()?.visitorId;
    try {
      const r = await privacyApi.submit({ requestId: newRequestId(), type: "OPT_OUT_SALE", visitorId });
      setOptOutState({ status: "done", message: `Your opt-out is in effect (request ${r.requestNo}).` });
    } catch (e) {
      setOptOutState({
        status: "error",
        message: errorMessage(e, "We couldn't record your request. Please try again."),
      });
    }
  };

  const optedOut = consent.gpc || (consent.state !== null && !consent.advertising) || optOutState.status === "done";

  return (
    <div className="space-y-8">
      <section aria-labelledby="optout-h" className="space-y-3">
        <h2 id="optout-h" className="text-xl font-semibold">
          Do Not Sell or Share My Personal Information
        </h2>
        <p>
          We do not sell your personal information. You can still opt out of any sale or sharing, including targeted
          advertising. No account is needed; the opt-out applies to this browser and, if you are signed in, to your
          account.
        </p>
        {consent.gpc && (
          <p role="status" className="rounded border border-success-700 px-3 py-2 text-success-700" data-testid="gpc-honored">
            Opt-out request honored: your browser sent a Global Privacy Control signal.
          </p>
        )}
        <div className="flex flex-wrap items-center gap-3">
          <Button onClick={optOut} loading={optOutState.status === "busy"} disabled={!consent.ready}>
            {optedOut ? "Confirm opt-out" : "Opt out of sale and sharing"}
          </Button>
          <span className="text-sm text-ink-muted">Current status: {optedOut ? "Opted out" : "Not opted out"}</span>
        </div>
        {optOutState.message && (
          <p role={optOutState.status === "error" ? "alert" : "status"} className={optOutState.status === "error" ? "text-danger-600" : "text-success-700"}>
            {optOutState.message}
          </p>
        )}
      </section>

      <section aria-labelledby="sensitive-h" className="space-y-3">
        <h2 id="sensitive-h" className="text-xl font-semibold">
          Limit the Use of My Sensitive Personal Information
        </h2>
        <p>
          We do not use or disclose sensitive personal information for purposes that would require offering this
          choice, so there is nothing to limit. If that changes, this page will let you limit it.
        </p>
      </section>

      <section aria-labelledby="cookies-h" className="space-y-3">
        <h2 id="cookies-h" className="text-xl font-semibold">
          Cookies
        </h2>
        <p>Choose which optional cookies we may use. Analytics and advertising tools load only after you allow them.</p>
        <Button variant="secondary" onClick={consent.openPreferences}>
          Open cookie settings
        </Button>
      </section>

      <section aria-labelledby="rights-h" className="space-y-3">
        <h2 id="rights-h" className="text-xl font-semibold">
          Access, copy, correct or delete your information
        </h2>
        {session.status === "loading" && <p className="text-sm text-ink-muted">Checking your sign-in…</p>}
        {(session.status === "anonymous" || session.status === "error") && (
          <p>
            To protect your information we need to verify your identity.{" "}
            <Link className="text-brand-600 underline" href="/login?next=%2Fprivacy-choices">
              Sign in with a one-time email code
            </Link>{" "}
            to submit a request. You can also contact us by email (see{" "}
            <Link className="text-brand-600 underline" href="/contact">
              Contact Us
            </Link>
            ).
          </p>
        )}
        {session.status === "authenticated" && <RightsRequestForm />}
      </section>
    </div>
  );
}

function RightsRequestForm() {
  const [type, setType] = useState<PrivacyRequestType>("ACCESS");
  const [state, setState] = useState("");
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<{ ok: boolean; text: string } | null>(null);
  const [items, setItems] = useState<PrivacyRequestItem[] | null>(null);
  const [requestId, setRequestId] = useState(newRequestId);

  useEffect(() => {
    privacyApi.mine().then(setItems, () => setItems([]));
  }, []);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setResult(null);
    try {
      const r = await privacyApi.submit({ requestId, type, jurisdiction: state || undefined });
      const due = r.dueAt ? new Date(r.dueAt).toLocaleDateString("en-US", { dateStyle: "long", timeZone: "America/Los_Angeles" }) : "";
      setResult({ ok: true, text: `Request ${r.requestNo} received. We will respond by ${due} and email you a confirmation.` });
      setRequestId(newRequestId());
      privacyApi.mine().then(setItems, () => undefined);
    } catch (err) {
      setResult({ ok: false, text: errorMessage(err, "We couldn't submit your request. Please try again.") });
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="space-y-4">
      <form onSubmit={submit} className="space-y-3" aria-describedby="rights-note">
        <fieldset className="space-y-2">
          <legend className="font-medium">What would you like to do?</legend>
          {(["ACCESS", "EXPORT", "CORRECT", "DELETE"] as const).map((t) => (
            <div key={t} className="flex items-center gap-2">
              <input
                id={`rt-${t}`}
                type="radio"
                name="request-type"
                className="h-5 w-5"
                checked={type === t}
                onChange={() => setType(t)}
              />
              <label htmlFor={`rt-${t}`}>{REQUEST_TYPE_TEXT[t]}</label>
            </div>
          ))}
        </fieldset>
        <div className="space-y-1">
          <label htmlFor="rt-state" className="block font-medium">
            State of residence (optional)
          </label>
          <select
            id="rt-state"
            className="min-h-11 rounded-[var(--radius-control)] border border-line px-3"
            value={state}
            onChange={(e) => setState(e.target.value)}
          >
            <option value="">Prefer not to say</option>
            {US_STATES.map((s) => (
              <option key={s} value={s}>
                {s}
              </option>
            ))}
          </select>
        </div>
        {type === "DELETE" && (
          <p role="note" className="rounded border border-line p-3 text-sm" data-testid="delete-goes-to-close">
            Deleting your personal information closes your account. You can review what happens and confirm on the{" "}
            <Link className="text-brand-600 underline" href="/account/close">
              Close your account
            </Link>{" "}
            page.
          </p>
        )}
        <p id="rights-note" className="text-sm text-ink-muted">
          We may keep records we are required to keep by law (for example, order and tax records). To correct your
          name, addresses or email you can also edit them in your account.
        </p>
        <Button type="submit" loading={busy} disabled={type === "DELETE"}>
          Submit request
        </Button>
      </form>
      {result && (
        <p role={result.ok ? "status" : "alert"} className={result.ok ? "text-success-700" : "text-danger-600"}>
          {result.text}
        </p>
      )}
      {items && items.length > 0 && (
        <div className="space-y-2">
          <h3 className="font-semibold">Your requests</h3>
          <ul className="divide-y divide-line rounded border border-line">
            {items.map((i) => (
              <li key={i.requestNo} className="flex flex-wrap justify-between gap-2 px-3 py-2 text-sm">
                <span>
                  {i.requestNo} · {REQUEST_TYPE_TEXT[i.type as PrivacyRequestType] ?? i.type}
                </span>
                <span className="flex items-center gap-3">
                  {REQUEST_STATUS_TEXT[i.status ?? ""] ?? i.status}
                  {i.downloadable && i.requestNo && (
                    <a className="text-brand-600 underline" href={exportUrl(i.requestNo)} download>
                      Download your data
                    </a>
                  )}
                </span>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}
