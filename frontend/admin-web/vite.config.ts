/// <reference types="vitest/config" />
import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

const api = process.env.ADMIN_API_PROXY ?? "http://localhost:8080";

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    // 本地开发同域转发到后端（生产由 CloudFront / 网关转发 /api/admin）
    proxy: {
      // 聊天事件流（SSE）：单连接 10 分钟，不设超时（正则优先于下面的前缀）
      "^/api/admin/v1/chat/sessions/[^/]+/events": { target: api, timeout: 0, proxyTimeout: 0 },
      "/api/admin": api,
    },
  },
  build: { sourcemap: false },
  test: {
    environment: "jsdom",
    setupFiles: ["src/test-setup.ts", "src/test-utils.tsx"],
    coverage: {
      provider: "v8",
      include: ["src/**/*.{ts,tsx}"],
      exclude: ["src/**/*.test.{ts,tsx}", "src/main.tsx", "src/test-setup.ts", "src/test-utils.tsx"],
      reporter: ["lcov", "text-summary"],
    },
  },
});
