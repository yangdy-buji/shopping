import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    coverage: {
      provider: "v8",
      include: ["src/**/*.ts"],
      // 由 OpenAPI 生成的类型文件不计覆盖率
      exclude: ["src/generated/**"],
      reporter: ["lcov", "text-summary"],
    },
  },
});
