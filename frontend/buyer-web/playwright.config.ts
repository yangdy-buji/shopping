import { defineConfig, devices } from "@playwright/test";

/**
 * E2E：默认对本地 next start 运行；CI nightly 或 dev 环境设 E2E_BASE_URL（经网关的买家站）。
 * - 没有 E2E_BASE_URL 时（PR 冒烟）：同时启动最小后端桩 e2e/support/mock-api.mjs（站点设置、类目、列表、一个商品详情），
 *   buyer-web 服务端经 API_INTERNAL_URL 指向它；同意层、GPC、GA4 加载门控、法律页面与无障碍检查都在这一模式下真跑。
 * - 设了 E2E_BACKEND_URL 但没有 E2E_BASE_URL（本地对真实后端）：只启动 next start，不起桩。
 * - 交易、售后、商品链路用例需要真实后端（E2E_BACKEND_URL 等，见 e2e/support），未设置时跳过；global-setup 在有后端时完成员工登录。
 * - E2E_WEBKIT=1 时追加 WebKit 项目 desktop-webkit（Desktop Safari）与 mobile-webkit（iPhone 14），用 --project 选择；
 *   CI 不装 WebKit，缺省不加（iteration-5 #766）。
 */
const MOCK_PORT = Number(process.env.MOCK_API_PORT ?? 3999);
export const USING_MOCK_API = !process.env.E2E_BASE_URL && !process.env.E2E_BACKEND_URL;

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
    ...(process.env.E2E_WEBKIT
      ? [
          { name: "desktop-webkit", use: { ...devices["Desktop Safari"] } },
          { name: "mobile-webkit", use: { ...devices["iPhone 14"] } },
        ]
      : []),
  ],
  webServer: USING_MOCK_API
    ? [
        {
          command: "node e2e/support/mock-api.mjs",
          url: `http://localhost:${MOCK_PORT}/health`,
          reuseExistingServer: !process.env.CI,
          timeout: 30_000,
        },
        {
          command: "npm run start",
          url: "http://localhost:3000",
          reuseExistingServer: !process.env.CI,
          timeout: 120_000,
          env: { API_INTERNAL_URL: `http://localhost:${MOCK_PORT}` },
        },
      ]
    : process.env.E2E_BASE_URL
      ? undefined
      : // 本地对真实后端跑：buyer-web 自己的 API_INTERNAL_URL 须指向 E2E_BACKEND_URL 同一后端
        { command: "npm run start", url: "http://localhost:3000", reuseExistingServer: true, timeout: 120_000 },
});
