"use client";

import { useTranslations } from "next-intl";
import { TextField } from "@/components/ui/text-field";

/** 6 位短信验证码输入框，带已发送提示、换手机号与重新发送。 */
export function SmsCodeField({ phone, code, onChange, cooldown, busy, onResend, onChangePhone }: {
  phone: string;
  code: string;
  onChange: (code: string) => void;
  cooldown: number;
  busy: boolean;
  onResend: () => void;
  onChangePhone: () => void;
}) {
  const t = useTranslations("account.phoneAuth");
  return (
    <div className="space-y-2">
      <p className="text-sm">{t.rich("codeSent", { strong: () => <strong>{phone}</strong> })}</p>
      <TextField
        label={t("code")}
        inputMode="numeric"
        autoComplete="one-time-code"
        maxLength={6}
        required
        value={code}
        onChange={(e) => onChange(e.target.value.replace(/\D/g, ""))}
      />
      <div className="flex justify-between text-sm">
        <button type="button" className="underline" onClick={onChangePhone}>{t("changePhone")}</button>
        <button type="button" className="underline disabled:no-underline disabled:opacity-60" disabled={cooldown > 0 || busy} onClick={onResend}>
          {cooldown > 0 ? t("resendIn", { seconds: String(cooldown) }) : t("resend")}
        </button>
      </div>
    </div>
  );
}
