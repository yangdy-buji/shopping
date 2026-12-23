"use client";

import { useTranslations } from "next-intl";
import { useState } from "react";
import { TextField } from "@/components/ui/text-field";
import { checkPassword, PASSWORD_MAX, type PasswordChecks } from "@/lib/password";

const RULES: (keyof PasswordChecks)[] = ["length", "letterAndDigit", "characters"];

/** 密码输入框：可切换显示；设新密码（showRules）时逐条显示强度要求是否满足（cn-#97）。 */
export function PasswordField({ label, value, onChange, autoComplete, showRules = false, required = true }: {
  label: string;
  value: string;
  onChange: (value: string) => void;
  autoComplete: "current-password" | "new-password";
  showRules?: boolean;
  required?: boolean;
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
        value={value}
        onChange={(e) => onChange(e.target.value)}
      />
      <label className="flex items-center gap-2 text-sm">
        <input type="checkbox" checked={visible} onChange={(e) => setVisible(e.target.checked)} />
        <span>{t("showPassword")}</span>
      </label>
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
