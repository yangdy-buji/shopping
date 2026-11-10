import type { Metadata } from "next";
import { ProductUnavailable } from "@/components/product/product-unavailable";
import { getTranslations } from "next-intl/server";

/** 封禁商品的落地页：proxy 以 410 重写到这里（商品领域页“URL 与 SEO”）；直接访问也不收录。 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.productUnavailable");
  return { title: t("metaTitle"), robots: { index: false } };
}

export default function ProductUnavailablePage() {
  return <ProductUnavailable />;
}
