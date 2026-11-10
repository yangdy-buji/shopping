import clsx from "clsx";
import { useTranslations } from "next-intl";

/** 加载指示。label 为空字符串时只做装饰（由外层 aria-busy 播报）。 */
export function Spinner({ size = "md", label: labelProp }: { size?: "sm" | "md"; label?: string }) {
  const t = useTranslations("ui.spinner");
  const label = labelProp ?? t("loading");
  return (
    <span role={label ? "status" : undefined} className="inline-flex items-center">
      <span
        aria-hidden="true"
        className={clsx(
          "animate-spin rounded-full border-2 border-current border-t-transparent",
          size === "sm" ? "h-4 w-4" : "h-6 w-6",
        )}
      />
      {label && <span className="sr-only">{label}</span>}
    </span>
  );
}
