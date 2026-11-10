import { useTranslations } from "next-intl";
/** 跳到主内容（WCAG 2.4.1）。 */
export function SkipLink() {
  const t = useTranslations("ui.skipLink");
  return (
    <a
      href="#main"
      className="sr-only focus:not-sr-only focus:absolute focus:left-4 focus:top-4 focus:z-50 focus:rounded focus:bg-surface focus:px-4 focus:py-2"
    >{t("skipToMainContent")}</a>
  );
}
