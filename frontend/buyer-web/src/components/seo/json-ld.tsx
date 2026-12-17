/** 买家站主域（canonical 与结构化数据的绝对地址）；与 layout 的 metadataBase 一致。 */
export function siteUrl(): string {
  return (process.env.SITE_URL ?? "http://localhost:8000").replace(/\/$/, "");
}

/**
 * schema.org 结构化数据（买家端全局规范：首页、类目、详情服务端渲染并输出结构化数据）。
 * 转义 “<”，防止数据中的字符串提前闭合 script 标签。
 */
export function JsonLd({ data }: { data: Record<string, unknown> }) {
  return (
    <script
      type="application/ld+json"
      dangerouslySetInnerHTML={{ __html: JSON.stringify(data).replace(/</g, "\\u003c") }}
    />
  );
}

/** 首页：WebSite + 站内搜索入口；name 为站点品牌名（站点设置 brandName）。 */
export function websiteJsonLd(name: string) {
  const site = siteUrl();
  return {
    "@context": "https://schema.org",
    "@type": "WebSite",
    name,
    url: site,
    potentialAction: {
      "@type": "SearchAction",
      target: { "@type": "EntryPoint", urlTemplate: `${site}/search?q={search_term_string}` },
      "query-input": "required name=search_term_string",
    },
  };
}

/** 类目页：BreadcrumbList（全部类目 → 祖先 → 当前类目）。 */
export function breadcrumbJsonLd(items: { name?: string; path: string }[]) {
  const site = siteUrl();
  return {
    "@context": "https://schema.org",
    "@type": "BreadcrumbList",
    itemListElement: items.map((it, i) => ({
      "@type": "ListItem",
      position: i + 1,
      name: it.name,
      item: `${site}${it.path}`,
    })),
  };
}
