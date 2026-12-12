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
  US_STATES,
  type PrivacyRequestItem,
  type PrivacyRequestType,
} from "@/lib/privacy";
import { useSession } from "@/lib/session";
import { useTranslations, useLocale } from "next-intl";
import { formatDate } from "@/lib/format";
import { useSiteParams } from "@/components/site/site-params";
import { codeText } from "@/i18n/types";

/**
 * Your Privacy Choices（隐私与合规“隐私选择”；买家端 #19、#20）：
 * - 退出出售 / 共享：游客可直接提交（无需登录），同时把本浏览器的广告类同意关闭；GPC 时显示“已识别”；
 * - 敏感个人信息：说明平台不出于需要“限制”权利的目的使用；
 * - 访问 / 导出 / 更正：须登录（登录即邮箱验证码验证身份），提交后显示请求号与 45 天期限，列出我的请求；完成的访问 / 导出 30 天内可下载；
 * - 删除：即注销账号，统一走账号页的注销流程（二次确认、15 分钟内登录过、没有未完结订单；设计变更 iteration-4 #316、#317）。
 */
export function PrivacyChoicesPanel() {
  const tr = useTranslations("legal.privacyChoices");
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
      setOptOutState({ status: "done", message: tr("optOutInEffect", { requestNo: r.requestNo ?? "" }) });
    } catch (e) {
      setOptOutState({
        status: "error",
        message: errorMessage(e, tr("recordFailed")),
      });
    }
  };

  const optedOut = consent.gpc || (consent.state !== null && !consent.advertising) || optOutState.status === "done";

  return (
    <div className="space-y-8">
      <section aria-labelledby="optout-h" className="space-y-3">
        <h2 id="optout-h" className="text-xl font-semibold">{tr("doNotSellOrShare")}</h2>
        <p>{tr("weDoNotSellYour")}</p>
        {consent.gpc && (
          <p role="status" className="rounded border border-success-700 px-3 py-2 text-success-700" data-testid="gpc-honored">{tr("optOutRequestHonoredYour")}</p>
        )}
        <div className="flex flex-wrap items-center gap-3">
          <Button onClick={optOut} loading={optOutState.status === "busy"} disabled={!consent.ready}>
            {optedOut ? tr("confirmOptOut") : tr("optOutOfSaleAnd")}
          </Button>
          <span className="text-sm text-ink-muted">{tr("currentStatus")}{optedOut ? tr("optedOut") : tr("notOptedOut")}</span>
        </div>
        {optOutState.message && (
          <p role={optOutState.status === "error" ? "alert" : "status"} className={optOutState.status === "error" ? "text-danger-600" : "text-success-700"}>
            {optOutState.message}
          </p>
        )}
      </section>

      <section aria-labelledby="sensitive-h" className="space-y-3">
        <h2 id="sensitive-h" className="text-xl font-semibold">{tr("limitTheUseOfMy")}</h2>
        <p>{tr("weDoNotUseOr")}</p>
      </section>

      <section aria-labelledby="cookies-h" className="space-y-3">
        <h2 id="cookies-h" className="text-xl font-semibold">{tr("cookies")}</h2>
        <p>{tr("chooseWhichOptionalCookiesWe")}</p>
        <Button variant="secondary" onClick={consent.openPreferences}>{tr("openCookieSettings")}</Button>
      </section>

      <section aria-labelledby="rights-h" className="space-y-3">
        <h2 id="rights-h" className="text-xl font-semibold">{tr("accessCopyCorrectOrDelete")}</h2>
        {session.status === "loading" && <p className="text-sm text-ink-muted">{tr("checkingYourSignIn")}</p>}
        {(session.status === "anonymous" || session.status === "error") && (
          <p>{tr.rich("toProtectYourInformationWe", { link: (chunks) => <Link className="text-brand-600 underline" href="/login?next=%2Fprivacy-choices">{chunks}</Link>, link2: (chunks) => <Link className="text-brand-600 underline" href="/contact">{chunks}</Link> })}</p>
        )}
        {session.status === "authenticated" && <RightsRequestForm />}
      </section>
    </div>
  );
}

function RightsRequestForm() {
  const locale = useLocale();
  const zone = useSiteParams().businessZone;
  const tp = useTranslations("lib.privacy");
  const tr = useTranslations("legal.privacyChoices");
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
      const due = formatDate(r.dueAt, locale, { dateStyle: "long", timeZone: zone });
      setResult({ ok: true, text: tr("requestReceived", { requestNo: r.requestNo ?? "", due }) });
      setRequestId(newRequestId());
      privacyApi.mine().then(setItems, () => undefined);
    } catch (err) {
      setResult({ ok: false, text: errorMessage(err, tr("submitFailed")) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="space-y-4">
      <form onSubmit={submit} className="space-y-3" aria-describedby="rights-note">
        <fieldset className="space-y-2">
          <legend className="font-medium">{tr("whatWouldYouLikeTo")}</legend>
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
              <label htmlFor={`rt-${t}`}>{tp(`requestType.${t}`)}</label>
            </div>
          ))}
        </fieldset>
        <div className="space-y-1">
          <label htmlFor="rt-state" className="block font-medium">{tr("stateOfResidenceOptional")}</label>
          <select
            id="rt-state"
            className="min-h-11 rounded-[var(--radius-control)] border border-line px-3"
            value={state}
            onChange={(e) => setState(e.target.value)}
          >
            <option value="">{tr("preferNotToSay")}</option>
            {US_STATES.map((s) => (
              <option key={s} value={s}>
                {s}
              </option>
            ))}
          </select>
        </div>
        {type === "DELETE" && (
          <p role="note" className="vs-box p-3 text-sm" data-testid="delete-goes-to-close">{tr.rich("deletingYourPersonalInformationCloses", { link: (chunks) => <Link className="text-brand-600 underline" href="/account/close">{chunks}</Link> })}</p>
        )}
        <p id="rights-note" className="text-sm text-ink-muted">{tr("weMayKeepRecordsWe")}</p>
        <Button type="submit" loading={busy} disabled={type === "DELETE"}>{tr("submitRequest")}</Button>
      </form>
      {result && (
        <p role={result.ok ? "status" : "alert"} className={result.ok ? "text-success-700" : "text-danger-600"}>
          {result.text}
        </p>
      )}
      {items && items.length > 0 && (
        <div className="space-y-2">
          <h3 className="font-semibold">{tr("yourRequests")}</h3>
          <ul className="divide-y divide-line vs-box">
            {items.map((i) => (
              <li key={i.requestNo} className="flex flex-wrap justify-between gap-2 px-3 py-2 text-sm">
                <span>
                  {i.requestNo} · {codeText(tp, "requestType", i.type)}
                </span>
                <span className="flex items-center gap-3">
                  {codeText(tp, "requestStatus", i.status)}
                  {i.downloadable && i.requestNo && (
                    <a className="text-brand-600 underline" href={exportUrl(i.requestNo)} download>{tr("downloadYourData")}</a>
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
