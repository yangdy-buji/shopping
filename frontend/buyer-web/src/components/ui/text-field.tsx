"use client";

import * as Label from "@radix-ui/react-label";
import clsx from "clsx";
import { forwardRef, useId, type InputHTMLAttributes, type ReactNode } from "react";

export interface TextFieldProps extends InputHTMLAttributes<HTMLInputElement> {
  label: string;
  /** 字段级错误（来自 ApiError.fieldErrors 或前端校验），以 aria-describedby 关联。 */
  error?: string;
  hint?: string;
  /** 标签只给读屏软件，画面上用占位文字代替（登录卡片，cn-#143）。 */
  hideLabel?: boolean;
  /** 输入框内右侧的小按钮（显示密码、获取验证码）；调用方用 className 留出右边距。 */
  trailing?: ReactNode;
}

/** 带可见标签、提示与错误信息的输入框（WCAG 1.3.1、3.3.1、3.3.2）。 */
export const TextField = forwardRef<HTMLInputElement, TextFieldProps>(function TextField(
  { label, error, hint, hideLabel = false, trailing, id, className, required, ...props },
  ref,
) {
  const autoId = useId();
  const inputId = id ?? autoId;
  const hintId = hint ? `${inputId}-hint` : undefined;
  const errorId = error ? `${inputId}-error` : undefined;
  const input = (
    <input
      ref={ref}
      id={inputId}
      required={required}
      placeholder={hideLabel ? label : undefined}
      aria-invalid={error ? true : undefined}
      aria-describedby={[hintId, errorId].filter(Boolean).join(" ") || undefined}
      className={clsx(
        "min-h-11 rounded-[var(--radius-control)] border px-3 text-base",
        error ? "border-danger-600" : hideLabel ? "border-line-strong placeholder:text-ink-muted" : "border-line",
        trailing && "w-full",
        className,
      )}
      {...props}
    />
  );
  return (
    <div className="flex flex-col gap-1">
      <Label.Root htmlFor={inputId} className={hideLabel ? "sr-only" : "text-sm font-medium"}>
        {label}
        {required && <span aria-hidden="true"> *</span>}
      </Label.Root>
      {hint && (
        <p id={hintId} className="text-sm text-ink-muted">
          {hint}
        </p>
      )}
      {trailing ? (
        <div className="relative">
          {input}
          <div className="absolute inset-y-0 right-0 flex items-center">{trailing}</div>
        </div>
      ) : (
        input
      )}
      {error && (
        <p id={errorId} className="text-sm text-danger-600">
          {error}
        </p>
      )}
    </div>
  );
});
