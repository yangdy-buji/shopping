"use client";

import { useTranslations } from "next-intl";
import { useEffect, useRef, type KeyboardEvent, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { Button } from "@/components/ui/button";

const policyLinks = {
  terms: (chunks: ReactNode) => <a href="/policies/terms" className="underline">{chunks}</a>,
  privacy: (chunks: ReactNode) => <a href="/policies/privacy" className="underline">{chunks}</a>,
};

/** 弹窗里在新标签页打开协议，不丢掉已填的内容。 */
const policyLinksNewTab = {
  terms: (chunks: ReactNode) => <a href="/policies/terms" target="_blank" rel="noopener" className="text-brand-600 underline">{chunks}</a>,
  privacy: (chunks: ReactNode) => <a href="/policies/privacy" target="_blank" rel="noopener" className="text-brand-600 underline">{chunks}</a>,
};

/** 注册同意：用户协议、隐私政策与年满十四周岁（cn-#63）。 */
export function SignupAgreement({ checked, onChange }: { checked: boolean; onChange: (checked: boolean) => void }) {
  const t = useTranslations("account.phoneAuth");
  return (
    <label className="flex items-start gap-2 text-xs leading-5 text-ink-muted">
      <input type="checkbox" checked={checked} onChange={(e) => onChange(e.target.checked)} className="mt-1" data-testid="signup-agreement" />
      <span>{t.rich("agreement", policyLinks)}</span>
    </label>
  );
}

/**
 * 没勾选协议就继续时弹出（cn-#143）：说明要同意什么，点“同意并继续”才算同意并接着原来的操作，取消则什么都不发生。
 * href 为跳转类操作（微信、支付宝授权地址）；没有 href 时由 onAgree 接着做（发验证码）。
 */
export function AgreementDialog({ href, onAgree, onCancel }: { href?: string; onAgree: () => void; onCancel: () => void }) {
  const t = useTranslations("account.phoneAuth");
  const box = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const opener = document.activeElement as HTMLElement | null;
    box.current?.focus();
    return () => opener?.focus?.();
  }, []);

  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key === "Escape") {
      e.preventDefault();
      onCancel();
      return;
    }
    if (e.key !== "Tab" || !box.current) return;
    const items = [...box.current.querySelectorAll<HTMLElement>("a[href], button")];
    const first = items[0];
    const last = items[items.length - 1];
    if (e.shiftKey && (document.activeElement === first || document.activeElement === box.current)) {
      e.preventDefault();
      last?.focus();
    } else if (!e.shiftKey && document.activeElement === last) {
      e.preventDefault();
      first?.focus();
    }
  };

  // 挂到 body：放在卡片里会多出一份间距，打开时卡片跳动
  return createPortal(
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-ink/40 p-4" onClick={(e) => e.target === e.currentTarget && onCancel()}>
      <div
        ref={box}
        role="dialog"
        aria-modal="true"
        aria-labelledby="agreement-dialog-title"
        aria-describedby="agreement-dialog-text"
        tabIndex={-1}
        onKeyDown={onKeyDown}
        className="w-full max-w-sm space-y-4 rounded-[var(--radius-card)] bg-surface p-6 outline-none"
      >
        <h2 id="agreement-dialog-title" className="text-lg font-semibold">{t("agreementTitle")}</h2>
        <p id="agreement-dialog-text" className="text-sm leading-6 text-ink-muted">{t.rich("agreementAsk", policyLinksNewTab)}</p>
        <div className="flex gap-3">
          <Button type="button" variant="secondary" className="flex-1 border-line-strong! text-ink!" onClick={onCancel}>{t("cancel")}</Button>
          {href ? (
            <Button asChild className="flex-1"><a href={href} onClick={onAgree}>{t("agreeAndContinue")}</a></Button>
          ) : (
            <Button type="button" className="flex-1" onClick={onAgree}>{t("agreeAndContinue")}</Button>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}
