"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { accountApi, reauthUrl } from "@/lib/account";
import { GENERIC_ERROR } from "@/lib/copy";

type Step =
  | { kind: "start" }
  | { kind: "current"; changeNo: string; challengeId: string; masked: string }
  | { kind: "new"; changeNo: string; challengeId: string; masked: string }
  | { kind: "done" };

/**
 * 更换登录邮箱（用户“账号安全与找回”；一期收尾 A2）：先输入发到当前邮箱的验证码并填写新邮箱，再输入发到新邮箱的验证码。
 * 完成后其他设备登出、原邮箱收到可在 7 天内撤销的通知。要求 15 分钟内登录过（否则去登录页再回来）。
 */
export function EmailChange() {
  const router = useRouter();
  const [step, setStep] = useState<Step>({ kind: "start" });
  const [code, setCode] = useState("");
  const [newEmail, setNewEmail] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError(undefined);
    try {
      await action();
    } catch (e) {
      if (e instanceof ApiError && e.code === "AUTH_REAUTH_REQUIRED") {
        router.push(reauthUrl("/account/email"));
        return;
      }
      setError(errorMessage(e, GENERIC_ERROR));
    } finally {
      setBusy(false);
    }
  }

  const start = () =>
    run(async () => {
      const r = await accountApi.emailChangeStart();
      setCode("");
      setStep({ kind: "current", changeNo: r.changeNo!, challengeId: r.challengeId!, masked: r.maskedEmail ?? "your email" });
    });

  const confirmCurrent = (e: FormEvent) => {
    e.preventDefault();
    if (step.kind !== "current") return;
    return run(async () => {
      const r = await accountApi.emailChangeConfirmCurrent({
        changeNo: step.changeNo,
        challengeId: step.challengeId,
        code,
        newEmail,
      });
      setCode("");
      setStep({ kind: "new", changeNo: r.changeNo!, challengeId: r.challengeId!, masked: r.maskedEmail ?? newEmail });
    });
  };

  const confirmNew = (e: FormEvent) => {
    e.preventDefault();
    if (step.kind !== "new") return;
    return run(async () => {
      await accountApi.emailChangeConfirmNew({ changeNo: step.changeNo, challengeId: step.challengeId, code });
      setStep({ kind: "done" });
      router.refresh();
    });
  };

  return (
    <div className="mx-auto max-w-md space-y-6">
      <h1 className="text-2xl font-semibold">Change your email</h1>
      {error && (
        <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">
          {error}
        </p>
      )}
      {step.kind === "start" && (
        <div className="space-y-4">
          <p>
            To keep your account safe, we&apos;ll send a code to your current email first, then to your new email. After
            the change, other devices are signed out and your current email gets a notice with a link to undo it within 7
            days.
          </p>
          <Button onClick={start} loading={busy}>
            Send a code to my current email
          </Button>
        </div>
      )}
      {step.kind === "current" && (
        <form onSubmit={confirmCurrent} className="space-y-4" noValidate>
          <p className="text-sm">
            We sent a 6-digit code to <strong>{step.masked}</strong>.
          </p>
          <TextField
            label="Code from your current email"
            inputMode="numeric"
            autoComplete="one-time-code"
            maxLength={6}
            value={code}
            onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))}
          />
          <TextField label="New email" type="email" autoComplete="email" value={newEmail} onChange={(e) => setNewEmail(e.target.value)} />
          <Button type="submit" loading={busy} disabled={code.length !== 6 || !newEmail}>
            Continue
          </Button>
        </form>
      )}
      {step.kind === "new" && (
        <form onSubmit={confirmNew} className="space-y-4" noValidate>
          <p className="text-sm">
            We sent a 6-digit code to your new email <strong>{step.masked}</strong>.
          </p>
          <TextField
            label="Code from your new email"
            inputMode="numeric"
            autoComplete="one-time-code"
            maxLength={6}
            value={code}
            onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))}
          />
          <Button type="submit" loading={busy} disabled={code.length !== 6}>
            Change email
          </Button>
        </form>
      )}
      {step.kind === "done" && (
        <p role="status" className="rounded border border-success-700 p-3 text-success-700">
          Your email has been changed. Use your new email the next time you sign in. Other devices have been signed out.
        </p>
      )}
    </div>
  );
}

/** 撤销邮箱更换（原邮箱邮件中的链接，免登录）。 */
export function EmailUndo({ token }: { token: string | null }) {
  const [state, setState] = useState<"idle" | "busy" | "done" | "failed">("idle");
  const undo = async () => {
    if (!token) return;
    setState("busy");
    try {
      const r = await accountApi.emailChangeUndo(token);
      setState(r.reverted ? "done" : "failed");
    } catch {
      setState("failed");
    }
  };
  return (
    <div className="mx-auto max-w-md space-y-4">
      <h1 className="text-2xl font-semibold">Undo email change</h1>
      {state === "done" ? (
        <p role="status" className="rounded border border-success-700 p-3 text-success-700">
          We restored your previous email and signed out every device. Sign in again with your previous email.
        </p>
      ) : state === "failed" || !token ? (
        <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">
          This link is invalid or has expired. If you need help, please contact us.
        </p>
      ) : (
        <>
          <p>If you didn&apos;t change the email on your account, undo it now. This signs out every device.</p>
          <Button onClick={undo} loading={state === "busy"}>
            Undo the change
          </Button>
        </>
      )}
    </div>
  );
}
