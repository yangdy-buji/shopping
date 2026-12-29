/// <reference types="vitest/config" />
import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

const api = process.env.SELLER_API_PROXY ?? "http://localhost:8080";

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5174,
    // 本地开发同域转发到后端（生产由 CloudFront / 网关转发 /api/seller）
    proxy: { "/api/seller": api },
  },
  build: { sourcemap: false },
  test: {
    environment: "jsdom",
    // 单条用例是整页走查（antd 渲染 + 多次 getByRole，CPU 密集）：本机 10 核满并行带覆盖率时最长约 3s，
    // GitHub 托管 runner（私有仓库核数少、单核慢）上会超过缺省 5s 而偶发超时（offers / disputes / cs 等）。耗时随 CPU 争用增长，不是等待写法的问题，放宽上限
    testTimeout: 20_000,
    hookTimeout: 20_000,
    setupFiles: ["src/test-setup.ts", "src/test-utils.tsx"],
    coverage: {
      provider: "v8",
      include: ["src/**/*.{ts,tsx}"],
      exclude: ["src/**/*.test.{ts,tsx}", "src/main.tsx", "src/test-setup.ts", "src/test-utils.tsx"],
      reporter: ["lcov", "text-summary"],
    },
  },
});
