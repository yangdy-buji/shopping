import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ConsentProvider } from "@/components/consent/consent-provider";
import { PrivacyChoicesPanel } from "@/components/legal/privacy-choices";
import { SiteFooter } from "@/components/site/site-footer";
import { LEGAL_DRAFT, LEGAL_DRAFT_LABEL, LEGAL_LINKS, legalMetadata } from "@/lib/legal";
import { readBrowserConsent } from "@/lib/consent";
import { getSiteSettings } from "@/lib/site";
import ContactPage, { metadata as contactMeta } from "./contact/page";
import AccessibilityPage from "./policies/accessibility/page";
import NoticePage from "./policies/notice-at-collection/page";
import PrivacyPage, { dynamic } from "./policies/privacy/page";
import ReturnsPage from "./policies/returns/page";
import ShippingPage from "./policies/shipping/page";
import TermsPage from "./policies/terms/page";
import PrivacyChoicesPage from "./privacy-choices/page";

const settings = vi.hoisted(() => ({ value: { legalPages: false, ga4MeasurementId: null as string | null } as unknown, fail: false }));
vi.mock("@/lib/api", () => ({
  serverFetchPublic: vi.fn(async () => {
    if (settings.fail) throw new Error("backend down");
    return settings.value;
  }),
}));
vi.mock("next/navigation", () => ({
  notFound: () => {
    throw new Error("NEXT_NOT_FOUND");
  },
  usePathname: () => "/privacy-choices",
  useRouter: () => ({ push: vi.fn() }),
}));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];
function serve(...r: Route[]) {
  routes = r;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = new URL(url, "http://localhost").pathname;
      calls.push({ method, path, body: init?.body ? JSON.parse(init.body as string) : undefined });
      const hit = routes.find((x) => (x.method ?? "GET") === method && x.path === path);
      const status = hit?.status ?? (hit ? 200 : 404);
      return new Response(JSON.stringify(hit?.body ?? { code: "NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
}

const PAGES = [
  ["Privacy Policy", PrivacyPage],
  ["Notice at Collection", NoticePage],
  ["Terms of Use", TermsPage],
  ["Returns & Refunds", ReturnsPage],
  ["Shipping Policy", ShippingPage],
  ["Accessibility Statement", AccessibilityPage],
  ["Contact Us", ContactPage],
] as const;

beforeEach(() => {
  settings.value = { legalPages: false, ga4MeasurementId: null };
  settings.fail = false;
  calls.length = 0;
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  for (const c of document.cookie.split(";")) {
    const n = c.trim().split("=")[0];
    if (n) document.cookie = `${n}=; Path=/; Max-Age=0`;
  }
});

describe("运行时设置", () => {
  it("开关与 GA4 衡量 ID；非法 ID 与后端故障按最保守处理", async () => {
    settings.value = { legalPages: true, ga4MeasurementId: "G-TEST1234" };
    expect(await getSiteSettings()).toEqual({ legalPages: true, ga4MeasurementId: "G-TEST1234" });
    settings.value = { legalPages: "yes", ga4MeasurementId: "<script>" };
    expect(await getSiteSettings()).toEqual({ legalPages: false, ga4MeasurementId: undefined });
    settings.fail = true;
    expect(await getSiteSettings()).toEqual({ legalPages: false, ga4MeasurementId: undefined });
  });
});

describe("法律与政策页面（Draft — pending legal review，开关隐藏）", () => {
  it("开关关闭时每页 404", async () => {
    for (const [, Page] of [...PAGES, ["Your Privacy Choices", PrivacyChoicesPage] as const]) {
      await expect(Page()).rejects.toThrow("NEXT_NOT_FOUND");
    }
  });

  it("开关打开后渲染，顶部显著标注草稿，有 [LEGAL REVIEW] 占位；草稿期间 noindex", async () => {
    settings.value = { legalPages: true, ga4MeasurementId: null };
    expect(LEGAL_DRAFT).toBe(true);
    expect(dynamic).toBe("force-dynamic");
    expect(contactMeta.robots).toEqual({ index: false, follow: false });
    for (const [title, Page] of PAGES) {
      const { container, unmount } = render(await Page());
      expect(screen.getByRole("heading", { level: 1, name: title })).toBeTruthy();
      expect(screen.getByTestId("legal-draft-banner").textContent).toContain(LEGAL_DRAFT_LABEL);
      expect(container.querySelectorAll("[data-legal-review]").length).toBeGreaterThan(0);
      unmount();
    }
  });

  it("政策正文与实现一致：30 天退货、90 天质量问题、1 月 31 日、30 分钟冷静期、45 天答复", async () => {
    settings.value = { legalPages: true, ga4MeasurementId: null };
    render(await ReturnsPage());
    const returns = document.body.textContent ?? "";
    expect(returns).toContain("30 days");
    expect(returns).toContain("90 days");
    expect(returns).toContain("January 31");
    expect(returns).toContain("30 minutes");
    expect(returns).not.toMatch(/\$\d/); // 金额（面单费、首扫即退阈值）不写死
    cleanup();
    render(await ShippingPage());
    expect(document.body.textContent).toContain("APO/FPO/DPO");
    expect(document.body.textContent).toContain("within 30 days if no date was");
    expect(document.body.textContent).not.toMatch(/\$\d/);
    cleanup();
    render(await PrivacyPage());
    expect(document.body.textContent).toContain("within 45 days");
    expect(document.body.textContent).toContain("Global Privacy Control");
    // 只陈述已实现的事实：账号邮箱与地址簿尚未字段级加密，不能写“联系方式已加密”
    expect(document.body.textContent).not.toMatch(/Contact details and addresses are encrypted/);
    expect(document.body.textContent).not.toMatch(/we will email account holders/);
    cleanup();
    render(await TermsPage());
    expect(document.body.textContent).toContain("Product reviews are coming soon");
  });

  it("草稿关闭后不再 noindex", () => {
    expect(legalMetadata("X", "Y").robots).toEqual({ index: false, follow: false });
  });
});

describe("页脚", () => {
  it("开关关闭：只显示 Cookie settings，不链接法律页面与 Your Privacy Choices", () => {
    render(
      <ConsentProvider legalPages={false}>
        <SiteFooter legalPages={false} />
      </ConsentProvider>,
    );
    expect(screen.getByRole("button", { name: "Cookie settings" })).toBeTruthy();
    expect(screen.queryByRole("link", { name: /Your Privacy Choices/ })).toBeNull();
    expect(screen.queryByRole("link", { name: "Privacy Policy" })).toBeNull();
  });

  it("开关打开：全部政策链接与带图标的 Your Privacy Choices", () => {
    render(
      <ConsentProvider legalPages>
        <SiteFooter legalPages />
      </ConsentProvider>,
    );
    const footer = within(screen.getByRole("contentinfo"));
    for (const l of LEGAL_LINKS) expect(footer.getByRole("link", { name: l.label }).getAttribute("href")).toBe(l.href);
    const choices = footer.getByRole("link", { name: "Your Privacy Choices" });
    expect(choices.getAttribute("href")).toBe("/privacy-choices");
    expect(choices.querySelector("svg[aria-hidden='true']")).not.toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Cookie settings" }));
    expect(screen.getByRole("dialog", { name: "Cookie preferences" })).toBeTruthy();
  });
});

describe("Your Privacy Choices", () => {
  it("页面外壳", async () => {
    settings.value = { legalPages: true, ga4MeasurementId: null };
    serve({ path: "/api/buyer/v1/auth/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "x" } });
    render(<ConsentProvider legalPages>{await PrivacyChoicesPage()}</ConsentProvider>);
    expect(screen.getByRole("heading", { level: 1, name: "Your Privacy Choices" })).toBeTruthy();
  });

  it("游客：退出出售 / 共享无需登录（关闭广告同意并登记请求），访问 / 删除须先登录", async () => {
    serve(
      { path: "/api/buyer/v1/auth/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "x" } },
      { method: "POST", path: "/api/buyer/v1/privacy/consents", body: { analytics: false, advertising: false, gpc: false } },
      { method: "POST", path: "/api/buyer/v1/privacy/requests", body: { requestNo: "PR-1", status: "COMPLETED", dueAt: "2027-02-05T00:00:00Z" } },
    );
    render(
      <ConsentProvider legalPages>
        <PrivacyChoicesPanel />
      </ConsentProvider>,
    );
    expect(await screen.findByRole("link", { name: "Sign in with a one-time email code" })).toBeTruthy();
    expect(screen.getByText(/Current status: Not opted out/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Opt out of sale and sharing" }));
    expect(await screen.findByText(/Your opt-out is in effect \(request PR-1\)/)).toBeTruthy();
    const req = calls.find((c) => c.path === "/api/buyer/v1/privacy/requests");
    expect(req?.body).toMatchObject({ type: "OPT_OUT_SALE", visitorId: readBrowserConsent()?.visitorId });
    expect(readBrowserConsent()?.advertising).toBe(false);
    expect(screen.getByText(/Current status: Opted out/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Open cookie settings" }));
    expect(screen.getByRole("dialog")).toBeTruthy();
  });

  it("GPC 时显示已识别；登记失败时提示", async () => {
    Object.defineProperty(navigator, "globalPrivacyControl", { configurable: true, value: true });
    serve(
      { path: "/api/buyer/v1/auth/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "x" } },
      { method: "POST", path: "/api/buyer/v1/privacy/requests", status: 400, body: { code: "COMMON_INVALID_ARGUMENT", message: "Bad request." } },
    );
    try {
      render(
        <ConsentProvider legalPages>
          <PrivacyChoicesPanel />
        </ConsentProvider>,
      );
      expect(await screen.findByTestId("gpc-honored")).toBeTruthy();
      fireEvent.click(screen.getByRole("button", { name: "Confirm opt-out" }));
      expect(await screen.findByRole("alert")).toBeTruthy();
    } finally {
      Object.defineProperty(navigator, "globalPrivacyControl", { configurable: true, value: undefined });
    }
  });

  it("登录买家：提交删除请求，显示请求号与期限，并列出我的请求", async () => {
    let mine: unknown[] = [];
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "9", displayName: "Ann" } },
      { method: "POST", path: "/api/buyer/v1/privacy/requests", body: { requestNo: "PR-9", status: "IN_PROGRESS", dueAt: "2027-02-05T07:30:00Z" } },
    );
    const fetchMock = globalThis.fetch as unknown as ReturnType<typeof vi.fn>;
    const base = fetchMock.getMockImplementation() as (url: string, init?: RequestInit) => Promise<Response>;
    fetchMock.mockImplementation(async (url: string, init?: RequestInit) => {
      if (new URL(url, "http://localhost").pathname === "/api/buyer/v1/privacy/requests" && (init?.method ?? "GET") === "GET") {
        return new Response(JSON.stringify(mine), { status: 200, headers: { "content-type": "application/json" } });
      }
      return base(url, init);
    });
    render(
      <ConsentProvider legalPages>
        <PrivacyChoicesPanel />
      </ConsentProvider>,
    );
    fireEvent.click(await screen.findByLabelText("Delete my personal information"));
    fireEvent.change(screen.getByLabelText("State of residence (optional)"), { target: { value: "CA" } });
    mine = [{ requestNo: "PR-9", type: "DELETE", status: "IN_PROGRESS", verificationStatus: "VERIFIED" }];
    fireEvent.click(screen.getByRole("button", { name: "Submit request" }));
    expect(await screen.findByText(/Request PR-9 received\. We will respond by February 4, 2027/)).toBeTruthy();
    await waitFor(() => expect(screen.getByText(/PR-9 · Delete my personal information/)).toBeTruthy());
    expect(screen.getByText("In progress")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST" && c.path === "/api/buyer/v1/privacy/requests")?.body).toMatchObject({
      type: "DELETE",
      jurisdiction: "CA",
    });
  });

  it("登录买家：提交失败时提示原因", async () => {
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "9", displayName: "Ann" } },
      { path: "/api/buyer/v1/privacy/requests", body: [] },
      { method: "POST", path: "/api/buyer/v1/privacy/requests", status: 401, body: { code: "USER_PRIVACY_SIGN_IN_REQUIRED", message: "Please sign in." } },
    );
    render(
      <ConsentProvider legalPages>
        <PrivacyChoicesPanel />
      </ConsentProvider>,
    );
    fireEvent.click(await screen.findByRole("button", { name: "Submit request" }));
    expect((await screen.findByRole("alert")).textContent).toContain("Please sign in.");
  });
});
