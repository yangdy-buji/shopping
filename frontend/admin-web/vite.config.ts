/// <reference types="vitest/config" />
import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    // 本地开发同域转发到后端（生产由 CloudFront / 网关转发 /api/admin）
    proxy: { "/api/admin": process.env.ADMIN_API_PROXY ?? "http://localhost:8080" },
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
