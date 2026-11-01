"use client";

import * as Label from "@radix-ui/react-label";
import clsx from "clsx";
import { forwardRef, useId, type InputHTMLAttributes } from "react";

export interface TextFieldProps extends InputHTMLAttributes<HTMLInputElement> {
  label: string;
  /** 字段级错误（来自 ApiError.fieldErrors 或前端校验），以 aria-describedby 关联。 */
  error?: string;
  hint?: string;
}

/** 带可见标签、提示与错误信息的输入框（WCAG 1.3.1、3.3.1、3.3.2）。 */
export const TextField = forwardRef<HTMLInputElement, TextFieldProps>(function TextField(
  { label, error, hint, id, className, required, ...props },
  ref,
) {
  const autoId = useId();
  const inputId = id ?? autoId;
  const hintId = hint ? `${inputId}-hint` : undefined;
  const errorId = error ? `${inputId}-error` : undefined;
  return (
    <div className="flex flex-col gap-1">
      <Label.Root htmlFor={inputId} className="text-sm font-medium">
        {label}
        {required && <span aria-hidden="true"> *</span>}
      </Label.Root>
      {hint && (
        <p id={hintId} className="text-sm text-ink-muted">
          {hint}
        </p>
      )}
      <input
        ref={ref}
        id={inputId}
        required={required}
        aria-invalid={error ? true : undefined}
        aria-describedby={[hintId, errorId].filter(Boolean).join(" ") || undefined}
        className={clsx(
          "min-h-11 rounded-[var(--radius-control)] border px-3 text-base",
          error ? "border-danger-600" : "border-line",
          className,
        )}
        {...props}
      />
      {error && (
        <p id={errorId} className="text-sm text-danger-600">
          {error}
        </p>
      )}
    </div>
  );
});
