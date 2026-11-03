"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { accountApi, reauthUrl } from "@/lib/account";
import { GENERIC_ERROR } from "@/lib/copy";
import { newRequestId } from "@/lib/privacy";

type Check = { canClose: boolean; blockers: string[]; reauthRequired: boolean };

const BLOCKER_TEXT: Record<string, string> = {
  OPEN_ORDERS: "You have orders that are not finished yet (waiting for payment, shipping or delivery).",
  OPEN_RETURNS: "You have returns or refunds in progress.",
};

/**
 * 注销账户（买家端 #19；一期收尾 A2，设计变更 iteration-4 #316、#317）：先检查未完结订单 / 售后与是否需要重新登录，
 * 买家勾选确认后提交（即一条删除请求），当前会话立即登出。
 */
export function CloseAccount() {
  const router = useRouter();
  const [check, setCheck] = useState<Check | null>(null);
  const [error, setError] = useState<unknown>();
  const [confirm, setConfirm] = useState(false);
  const [busy, setBusy] = useState(false);
  const [submitError, setSubmitError] = useState<string>();
  const [closedNo, setClosedNo] = useState<string>();
  const [requestId] = useState(newRequestId);

  const fetchCheck = () =>
    accountApi
      .closureCheck()
      .then((c) => setCheck({ canClose: !!c.canClose, blockers: c.blockers ?? [], reauthRequired: !!c.reauthRequired }))
      .catch(setError);
  const load = () => {
    setError(undefined);
    fetchCheck();
  };
  useEffect(() => {
    fetchCheck();
  }, []);

  const close = async () => {
    setBusy(true);
    setSubmitError(undefined);
    try {
      const r = await accountApi.closeAccount(requestId);
      setClosedNo(r.requestNo);
    } catch (e) {
      if (e instanceof ApiError && e.code === "AUTH_REAUTH_REQUIRED") {
        router.push(reauthUrl("/account/close"));
        return;
      }
      setSubmitError(errorMessage(e, GENERIC_ERROR));
      load();
    } finally {
      setBusy(false);
    }
  };

  if (closedNo) {
    return (
      <div className="mx-auto max-w-lg space-y-4">
        <h1 className="text-2xl font-semibold">Your account is being closed</h1>
        <p role="status">
          We received your request ({closedNo}) and signed you out. We&apos;ll email you a confirmation once your personal
          information has been deleted.
        </p>
        <Link href="/" className="text-brand-600 underline">
          Back to the home page
        </Link>
      </div>
    );
  }
  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!check) return <PageSkeleton />;
  return (
    <div className="mx-auto max-w-lg space-y-6">
      <h1 className="text-2xl font-semibold">Close your account</h1>
      <div className="space-y-2">
        <p>Closing your account permanently deletes or de-identifies your personal information, including:</p>
        <ul className="list-disc space-y-1 pl-6 text-sm">
          <li>your sign-in email, name and saved addresses;</li>
          <li>your messages and the text of your support requests;</li>
          <li>your coupons and preferences.</li>
        </ul>
        <p className="text-sm text-ink-muted">
          We keep order, payment and tax records as required by law, without your contact details. This can&apos;t be
          undone. You can create a new account later with the same email.
        </p>
      </div>
      {check.blockers.length > 0 && (
        <div role="alert" className="space-y-2 rounded border border-danger-600 p-3 text-sm" data-testid="closure-blockers">
          <p className="font-medium">You can&apos;t close your account yet:</p>
          <ul className="list-disc pl-6">
            {check.blockers.map((b) => (
              <li key={b}>{BLOCKER_TEXT[b] ?? b}</li>
            ))}
          </ul>
          <p>
            See <Link href="/orders" className="underline">your orders</Link>.
          </p>
        </div>
      )}
      {check.reauthRequired && check.canClose && (
        <p role="note" className="rounded border border-line p-3 text-sm">
          For your security, you&apos;ll need to{" "}
          <Link href={reauthUrl("/account/close")} className="text-brand-600 underline">
            sign in again
          </Link>{" "}
          before closing your account.
        </p>
      )}
      {submitError && (
        <p role="alert" className="text-sm text-danger-600">
          {submitError}
        </p>
      )}
      <label className="flex items-start gap-2 text-sm">
        <input
          type="checkbox"
          className="mt-1 h-5 w-5"
          checked={confirm}
          disabled={!check.canClose}
          onChange={(e) => setConfirm(e.target.checked)}
        />
        <span>I understand that closing my account is permanent.</span>
      </label>
      <Button variant="danger" onClick={close} loading={busy} disabled={!check.canClose || !confirm}>
        Close my account
      </Button>
    </div>
  );
}
