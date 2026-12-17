import { Slot } from "@radix-ui/react-slot";
import clsx from "clsx";
import { forwardRef, type ButtonHTMLAttributes } from "react";
import { Spinner } from "./spinner";

type Variant = "primary" | "secondary" | "accent" | "ghost" | "danger";

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: Variant;
  /** 提交中：禁用并显示加载指示，读屏器播报 busy。 */
  loading?: boolean;
  /** 渲染为子元素（如 <a>），保留按钮样式。 */
  asChild?: boolean;
}

/**
 * 按钮三态（VS Mall 设计规范 #620）：主按钮青绿实心、悬停深青绿；次按钮白底青绿描边、悬停薄荷底；禁用沙色底灰褐字。
 * 全圆角，0.15 秒变色；最小点击区域 44。
 */
const variants: Record<Variant, string> = {
  primary: "bg-brand-600 text-white hover:bg-brand-700 disabled:bg-disabled disabled:text-ink-muted",
  secondary:
    "border-[1.5px] border-brand-600 bg-surface text-brand-600 hover:bg-brand-50 disabled:border-line-strong disabled:bg-surface-muted disabled:text-ink-muted",
  // 强调按钮（立即购买，用户 2026-12-17 参照亚马逊要求与加购同样醒目）：珊瑚实心、可可棕字（4.9:1）
  accent: "bg-accent text-ink hover:brightness-95 disabled:bg-disabled disabled:text-ink-muted",
  ghost: "text-brand-600 hover:bg-brand-50 disabled:opacity-60",
  danger: "bg-danger-600 text-white hover:opacity-90 disabled:opacity-60",
};

export const Button = forwardRef<HTMLButtonElement, ButtonProps>(function Button(
  { variant = "primary", loading = false, asChild = false, disabled, className, children, ...props },
  ref,
) {
  const Comp = asChild ? Slot : "button";
  return (
    <Comp
      ref={ref}
      className={clsx(
        "inline-flex min-h-11 items-center justify-center gap-2 rounded-full px-4 text-sm font-bold transition-colors duration-150",
        "disabled:cursor-not-allowed",
        variants[variant],
        className,
      )}
      disabled={asChild ? undefined : disabled || loading}
      aria-busy={loading || undefined}
      {...props}
    >
      {asChild ? (
        children
      ) : (
        <>
          {loading && <Spinner size="sm" label="" />}
          {children}
        </>
      )}
    </Comp>
  );
});
