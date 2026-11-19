// 供应链管理后台页面走查的浏览器部分（平台 SPI 计划 S8）。由 supply-admin-pages.py 调用：
//   node supply-admin-pages.walk.mjs <配置 JSON 路径>
// 配置：{ adminUrl, outDir, roles: [{ key, name, cookies: [{name, value}], expect: "operate" | "read" | "none" }] }
// 用 frontend/buyer-web 已装的 Playwright（NODE_PATH 指向其 node_modules），无头 Chromium；每页截图，结果以 JSON 打印到标准输出最后一行。
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { join } from "node:path";

const require = createRequire(join(process.env.NODE_PATH ?? ".", "noop.js"));
const { chromium } = require("@playwright/test");

const PAGES = [
  { path: "/supply/purchase-orders", heading: "采购单看板", operateButton: null },
  { path: "/supply/exceptions", heading: "异常工单", operateButton: null },
  { path: "/supply/catalog", heading: "货源选品", operateButton: "登记货源" },
  { path: "/supply/bindings", heading: "商品绑定", operateButton: "新建绑定" },
  { path: "/supply/suppliers", heading: "供应商与连接", operateButton: "新建供应商" },
  { path: "/supply/carrier-mappings", heading: "承运商映射", operateButton: null },
  { path: "/supply/health", heading: "连接健康", operateButton: null },
  { path: "/supply/manual-orders", heading: "人工采购单", operateButton: "库存录入", operateOnly: true },
];

const cfg = JSON.parse(readFileSync(process.argv[2], "utf8"));
const host = new URL(cfg.adminUrl).hostname;
const browser = await chromium.launch();
const results = [];
try {
  for (const role of cfg.roles) {
    const ctx = await browser.newContext({ baseURL: cfg.adminUrl, viewport: { width: 1440, height: 900 }, locale: "zh-CN" });
    await ctx.addCookies(role.cookies.map((c) => ({ name: c.name, value: c.value, domain: host, path: "/" })));
    const page = await ctx.newPage();
    const apiErrors = [];
    page.on("response", (r) => {
      if (r.url().includes("/api/admin/v1/supply") && r.status() >= 400) apiErrors.push(`${r.status()} ${new URL(r.url()).pathname}`);
    });
    await page.goto("/");
    await page.waitForLoadState("networkidle");
    const menuVisible = (await page.getByRole("menuitem", { name: "供应链" }).count()) > 0;
    results.push({ role: role.key, page: "menu", ok: role.expect === "none" ? !menuVisible : menuVisible, detail: `供应链菜单${menuVisible ? "可见" : "不可见"}` });
    for (const p of PAGES) {
      apiErrors.length = 0;
      await page.goto(p.path);
      await page.waitForLoadState("networkidle");
      await page.waitForTimeout(500);
      const forbidden = (await page.getByText("你没有访问此页面的权限").count()) > 0;
      const shot = join(cfg.outDir, `${role.key}${p.path.replaceAll("/", "-")}.png`);
      await page.screenshot({ path: shot, fullPage: true });
      const denied = role.expect === "none" || (role.expect === "read" && p.operateOnly);
      let ok;
      let detail;
      if (denied) {
        ok = forbidden;
        detail = forbidden ? "403 页" : "应为 403 页";
      } else {
        const heading = (await page.getByText(p.heading, { exact: true }).count()) > 0;
        const button = p.operateButton ? (await page.getByRole("button", { name: p.operateButton }).count()) > 0 : null;
        const wantButton = role.expect === "operate";
        ok = !forbidden && heading && apiErrors.length === 0 && (button === null || button === wantButton);
        detail = [
          heading ? "页面正常" : "缺标题",
          button === null ? null : `「${p.operateButton}」${button ? "可见" : "隐藏"}`,
          apiErrors.length ? `接口错误 ${apiErrors.join("，")}` : null,
        ]
          .filter(Boolean)
          .join("；");
      }
      results.push({ role: role.key, page: p.path, ok, detail, screenshot: shot });
    }
    await ctx.close();
  }
} finally {
  await browser.close();
}
console.log(JSON.stringify(results));
