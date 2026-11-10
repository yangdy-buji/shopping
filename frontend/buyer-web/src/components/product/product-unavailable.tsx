import { EmptyState } from "@/components/ui/states";
import { useTranslations } from "next-intl";

/** 已封禁（召回或违规）的商品：HTTP 410，不展示商品信息。 */
export function ProductUnavailable() {
  const t = useTranslations("product.productUnavailable");
  return (
    <section aria-labelledby="gone-title" className="space-y-4">
      <h1 id="gone-title" className="text-2xl font-semibold">{t("thisItemIsNoLonger")}</h1>
      <EmptyState
        title={t("weveRemovedThisListing")}
        description={t("itCantBePurchasedOn")}
        action={{ label: t("continueShopping"), href: "/" }}
      />
    </section>
  );
}
