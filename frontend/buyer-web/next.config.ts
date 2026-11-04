import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  // 以 standalone 模式打镜像，部署到 ECS / Docker（买家端前端架构 §1）
  output: "standalone",
  poweredByHeader: false,
  transpilePackages: ["@yuanyuan/api-client"],
  images: {
    formats: ["image/avif", "image/webp"],
  },
  // 子 sitemap 必须在根路径（sitemap 协议：只能收录所在路径之下的 URL），由路由 /sitemaps/[name] 回源
  async rewrites() {
    return [{ source: "/sitemap-:name.xml", destination: "/sitemaps/:name" }];
  },
};

export default nextConfig;
