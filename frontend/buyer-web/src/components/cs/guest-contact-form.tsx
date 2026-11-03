"use client";

import { request, errorMessage, type BuyerComponents } from "@yuanyuan/api-client";
import { useState, type FormEvent } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { GENERIC_ERROR } from "@/lib/copy";
import { newRequestId } from "@/lib/privacy";

type ContactResponse = BuyerComponents["schemas"]["ContactResponse"];

const TOPICS: [string, string][] = [
  ["CONTACT", "General question"],
  ["ACCESSIBILITY", "Accessibility feedback"],
  ["PRIVACY", "Privacy question"],
];

/**
 * 游客联系表单（联系我们 / 无障碍反馈；一期收尾 A5，设计变更 iteration-4 #304）：不需要登录；启用人机验证时先完成挑战。
 * 受理后只给填写的邮箱发一封回执（工单号，不含正文）；坐席从客服后台回复。
 */
export function GuestContactForm({ defaultTopic = "CONTACT" }: { defaultTopic?: string }) {
  const challenge = useChallenge();
  const [requestId, setRequestId] = useState(newRequestId);
  const [form, setForm] = useState({ email: "", name: "", topic: defaultTopic, orderNo: "", subject: "", content: "" });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const [caseNo, setCaseNo] = useState<string>();

  const set = (k: keyof typeof form) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(undefined);
    try {
      const r = await request<ContactResponse>("/api/buyer/v1/cs/contact", {
        method: "POST",
        body: {
          requestId,
          email: form.email,
          name: form.name || undefined,
          topic: form.topic,
          orderNo: form.orderNo || undefined,
          subject: form.subject,
          content: form.content,
          challengeToken: challenge.token,
        },
      });
      setCaseNo(r.caseNo);
      setRequestId(newRequestId());
    } catch (err) {
      if (challenge.handle(err)) {
        setError("Please complete the security check below, then send again.");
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
      <p role="status" className="rounded border border-success-700 p-3 text-success-700" data-testid="contact-received">
        Thanks! We received your message (reference {caseNo}) and sent a confirmation to {form.email}. We&apos;ll reply by
        email.
      </p>
    );
  }
  return (
    <form onSubmit={submit} className="max-w-lg space-y-4" noValidate aria-label="Contact form">
      {error && (
        <p role="alert" className="rounded border border-danger-600 p-3 text-sm text-danger-600">
          {error}
        </p>
      )}
      <TextField label="Your email" type="email" autoComplete="email" required value={form.email} onChange={set("email")} />
      <TextField label="Name (optional)" autoComplete="name" value={form.name} onChange={set("name")} />
      <div className="space-y-1">
        <label htmlFor="contact-topic" className="block font-medium">
          Topic
        </label>
        <select
          id="contact-topic"
          className="min-h-11 rounded-[var(--radius-control)] border border-line px-3"
          value={form.topic}
          onChange={set("topic")}
        >
          {TOPICS.map(([v, l]) => (
            <option key={v} value={v}>
              {l}
            </option>
          ))}
        </select>
      </div>
      <TextField label="Order number (optional)" value={form.orderNo} onChange={set("orderNo")} />
      <TextField label="Subject" required maxLength={200} value={form.subject} onChange={set("subject")} />
      <div className="space-y-1">
        <label htmlFor="contact-message" className="block font-medium">
          Message
        </label>
        <textarea
          id="contact-message"
          required
          maxLength={2000}
          rows={6}
          className="w-full rounded-[var(--radius-control)] border border-line p-3"
          value={form.content}
          onChange={set("content")}
        />
        <p className="text-xs text-ink-muted">Please don&apos;t include full card numbers or passwords.</p>
      </div>
      {challenge.widget}
      <Button
        type="submit"
        loading={busy}
        disabled={!form.email || !form.subject || !form.content || (challenge.required && !challenge.token)}
      >
        Send message
      </Button>
    </form>
  );
}
