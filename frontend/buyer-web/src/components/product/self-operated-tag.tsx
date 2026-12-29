"use client";

import { useTranslations } from "next-intl";
import { useSiteCountry } from "@/components/site/site-params";

/** 平台自营标识（iteration-5 #1073）：中国站要让买家分清自营和入驻商家的商品；美国站不显示。 */
export function SelfOperatedTag({ show }: { show?: boolean }) {
  const t = useTranslations("common");
  const china = useSiteCountry() === "CN";
  if (!show || !china) return null;
  return (
    <span className="inline-block shrink-0 rounded bg-brand-600 px-1.5 py-0.5 align-middle text-xs font-bold leading-4 text-white" data-testid="self-operated">
      {t("selfOperated")}
    </span>
  );
}
