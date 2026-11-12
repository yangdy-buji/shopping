import Link from "next/link";
import { EmptyState } from "@/components/ui/states";
import { useTranslations } from "next-intl";

/**
 * 404（不存在的页面、类目、商品）：除回首页外给出推荐入口——全部类目、领券中心、帮助中心（UAT E9，变更 iteration-5 #736）。
 * 状态码由框架（notFound()）或 proxy 重写（类目、商品详情）给出。
 */
export default function NotFound() {
  const t = useTranslations("page.notFound");
  const links = [
    { href: "/c", label: t("browseCategories") },
    { href: "/coupons", label: t("coupons") },
    { href: "/help", label: t("helpCenter") },
  ];
  return (
    <div className="space-y-6">
      <EmptyState title={t("pageNotFound")} description={t("thePageYoureLookingFor")} action={{ label: t("goToHomepage"), href: "/" }} />
      <nav aria-label={t("suggestions")} className="text-center">
        <ul className="flex flex-wrap justify-center gap-3">
          {links.map((l) => (
            <li key={l.href}>
              <Link href={l.href} className="inline-flex min-h-11 items-center rounded-full border border-line px-4 text-sm font-semibold hover:text-brand-700 hover:underline">
                {l.label}
              </Link>
            </li>
          ))}
        </ul>
      </nav>
    </div>
  );
}
