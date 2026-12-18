import type { NextConfig } from "next";
import createNextIntlPlugin from "next-intl/plugin";

// 多语言（i18n-plan §6.1）：请求配置在 src/i18n/request.ts（不加 URL 前缀）
const withNextIntl = createNextIntlPlugin("./src/i18n/request.ts");

const nextConfig: NextConfig = {
  // 以 standalone 模式打镜像，部署到 ECS / Docker（买家端前端架构 §1）
  output: "standalone",
  poweredByHeader: false,
  // 站点语言在构建时固定（中国站 cn-#26）：服务端与客户端代码都读 process.env.SHOP_SITE_LOCALE
  env: { SHOP_SITE_LOCALE: process.env.SHOP_SITE_LOCALE ?? "en-US" },
  // 元数据一律阻塞输出到 <head>（功能验证 #392）：默认的流式元数据把 canonical、robots、title 写在 <body>，Google 不认 body 里的 canonical
  htmlLimitedBots: /.*/,
  transpilePackages: ["@yuanyuan/api-client"],
  images: {
    formats: ["image/avif", "image/webp"],
  },
  // 子 sitemap 必须在根路径（sitemap 协议：只能收录所在路径之下的 URL），由路由 /sitemaps/[name] 回源
  // 订单在 /orders；买家常按账户中心习惯直接输入 /account/orders（买家验收：此前是 404）
  async redirects() {
    return [
      { source: "/account/orders", destination: "/orders", permanent: true },
      { source: "/account/orders/:path*", destination: "/orders/:path*", permanent: true },
    ];
  },
  async rewrites() {
    return [{ source: "/sitemap-:name.xml", destination: "/sitemaps/:name" }];
  },
};

export default withNextIntl(nextConfig);
