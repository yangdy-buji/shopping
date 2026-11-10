import { fileURLToPath } from "node:url";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

// 单元与组件测试（Playwright E2E 在 e2e/，不在这里跑）
export default defineConfig({
  plugins: [react()],
  resolve: { alias: { "@": fileURLToPath(new URL("./src", import.meta.url)) } },
  // tsconfig 的 jsx: preserve 是给 Next 用的；测试与覆盖率统计需要把 JSX 编译掉
  oxc: { jsx: { runtime: "automatic" } },
  test: {
    environment: "jsdom",
    include: ["src/**/*.test.{ts,tsx}"],
    // next-intl 换成基于 messages/en-US.json 的同步实现（组件测试不包 Provider）
    setupFiles: ["src/test/i18n-setup.ts"],
    coverage: {
      provider: "v8",
      include: ["src/**/*.{ts,tsx}"],
      exclude: ["src/**/*.test.{ts,tsx}", "src/app/**/layout.tsx", "src/test/**"],
      reporter: ["lcov", "text-summary"],
    },
  },
});
