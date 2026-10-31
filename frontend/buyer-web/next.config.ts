import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  // 以 standalone 模式打镜像，部署到 ECS / Docker（买家端前端架构 §1）
  output: "standalone",
  poweredByHeader: false,
  transpilePackages: ["@yuanyuan/api-client"],
  images: {
    formats: ["image/avif", "image/webp"],
  },
};

export default nextConfig;
