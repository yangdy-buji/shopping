"use client";

import { useTranslations } from "next-intl";
import { useState } from "react";
import { TextField } from "@/components/ui/text-field";
import { checkPassword, PASSWORD_MAX, type PasswordChecks } from "@/lib/password";

function EyeIcon({ off }: { off: boolean }) {
  return (
    <svg aria-hidden="true" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round">
      <path d="M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12Z" />
      <circle cx="12" cy="12" r="3" />
      {off && <path d="M4 4l16 16" />}
    </svg>
  );
}

const RULES: (keyof PasswordChecks)[] = ["length", "letterAndDigit", "characters"];

/** 密码输入框：右侧眼睛按钮切换显示；设新密码（showRules）时逐条显示强度要求是否满足（cn-#97）。 */
export function PasswordField({ label, value, onChange, autoComplete, showRules = false, required = true, hideLabel }: {
  label: string;
  value: string;
  onChange: (value: string) => void;
  autoComplete: "current-password" | "new-password";
  showRules?: boolean;
  required?: boolean;
  hideLabel?: boolean;
}) {
  const t = useTranslations("account.phoneAuth");
  const [visible, setVisible] = useState(false);
  const checks = checkPassword(value);
  return (
    <div className="space-y-2">
      <TextField
        label={label}
        type={visible ? "text" : "password"}
        autoComplete={autoComplete}
        maxLength={PASSWORD_MAX}
        required={required}
        hideLabel={hideLabel}
        className="pr-12"
        trailing={
          <button
            type="button"
            aria-label={t("showPassword")}
            aria-pressed={visible}
            title={t("showPassword")}
            onClick={() => setVisible(!visible)}
            className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-[var(--radius-control)] text-ink-muted hover:text-ink"
          >
            <EyeIcon off={!visible} />
          </button>
        }
        value={value}
        onChange={(e) => onChange(e.target.value)}
      />
      {showRules && (
        <div className="text-sm text-ink-muted">
          <ul className="space-y-1" data-testid="password-rules">
            {RULES.map((rule) => (
              <li key={rule} data-met={checks[rule]} className={checks[rule] ? "text-success-700" : undefined}>
                <span aria-hidden="true">{checks[rule] ? "✓ " : "○ "}</span>
                {t(`rules.${rule}`)}
                <span className="sr-only">{checks[rule] ? t("rules.met") : t("rules.unmet")}</span>
              </li>
            ))}
          </ul>
          <p className="mt-1">{t("rules.avoidCommon")}</p>
        </div>
      )}
    </div>
  );
}
