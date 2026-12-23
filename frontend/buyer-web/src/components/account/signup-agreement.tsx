"use client";

import { useTranslations } from "next-intl";

/** 注册同意：用户协议、隐私政策与年满十四周岁（cn-#63）。 */
export function SignupAgreement({ checked, onChange }: { checked: boolean; onChange: (checked: boolean) => void }) {
  const t = useTranslations("account.phoneAuth");
  return (
    <label className="flex items-start gap-2 text-xs text-ink-muted">
      <input type="checkbox" checked={checked} onChange={(e) => onChange(e.target.checked)} className="mt-0.5" data-testid="signup-agreement" />
      <span>{t.rich("agreement", { terms: (chunks) => <a href="/policies/terms" className="underline">{chunks}</a>, privacy: (chunks) => <a href="/policies/privacy" className="underline">{chunks}</a> })}</span>
    </label>
  );
}
