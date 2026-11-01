import { defineConfig, devices } from "@playwright/test";

/**
 * E2E：默认对本地 next start 运行；CI 或 dev 环境设 E2E_BASE_URL。
 * 商品详情用例需要真实后端（E2E_BACKEND_URL，见 e2e/support/admin.ts），未设置时跳过；global-setup 在有后端时完成员工登录。
 */
export default defineConfig({
  testDir: "./e2e",
  globalSetup: "./e2e/global-setup.ts",
  fullyParallel: true,
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [["github"], ["html", { open: "never" }]] : "list",
  use: { baseURL: process.env.E2E_BASE_URL ?? "http://localhost:3000", trace: "retain-on-failure" },
  projects: [
    { name: "desktop", use: { ...devices["Desktop Chrome"] } },
    { name: "mobile", use: { ...devices["Pixel 7"] } },
  ],
  webServer: process.env.E2E_BASE_URL
    ? undefined
    : { command: "npm run start", url: "http://localhost:3000", reuseExistingServer: true, timeout: 120_000 },
});
