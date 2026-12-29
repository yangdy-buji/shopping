import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import { ConsentProvider } from "@/components/consent/consent-provider";
import { PrivacyChoicesPanel } from "@/components/legal/privacy-choices";
import { SiteFooter } from "@/components/site/site-footer";
import { collectionNoticeHref, LEGAL_DRAFT, LEGAL_LINKS, legalLinksFor, legalMetadata, POLICY_FACTS, policyFactsFor } from "@/lib/legal";
import { readBrowserConsent } from "@/lib/consent";
import { DEFAULT_LEGAL_IDENTITY, getSiteSettings, legalIdentity } from "@/lib/site";
import ContactPage, { generateMetadata as contactMeta } from "./contact/page";
import AccessibilityPage from "./policies/accessibility/page";
import IntellectualPropertyPage from "./policies/intellectual-property/page";
import NoticePage from "./policies/notice-at-collection/page";
import PrivacyPage, { dynamic } from "./policies/privacy/page";
import ReturnsPage from "./policies/returns/page";
import ShippingPage from "./policies/shipping/page";
import { RETURNS_LAST_UPDATED } from "@/components/legal/static/returns";
import { SHIPPING_LAST_UPDATED } from "@/components/legal/static/shipping";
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
  ["Intellectual Property Policy", IntellectualPropertyPage],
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
  it("开关、GA4 衡量 ID 与法律主体；非法值与后端故障按最保守处理", async () => {
    settings.value = {
      legalPages: true,
      ga4MeasurementId: "G-TEST1234",
      legalEntityName: " Acme Retail LLC ",
      legalContactEmail: "help@acme.example",
      legalAddress: "1 Main St, Springfield, IL 62701",
    };
    expect(await getSiteSettings()).toMatchObject({
      legalPages: true,
      ga4MeasurementId: "G-TEST1234",
      consent: { bannerEnabled: true },
      legal: { entityName: "Acme Retail LLC", contactEmail: "help@acme.example", address: "1 Main St, Springfield, IL 62701" },
    });
    settings.value = { legalPages: "yes", ga4MeasurementId: "<script>", legalEntityName: "x".repeat(201), legalContactEmail: "nope", legalAddress: "  " };
    expect(await getSiteSettings()).toMatchObject({ legalPages: false, ga4MeasurementId: undefined, legal: DEFAULT_LEGAL_IDENTITY });
    settings.fail = true;
    // 中国站 cn-#26：后端故障时站点参数取美国站缺省、页脚备案信息为空
    expect(await getSiteSettings()).toEqual({
      legalPages: false,
      ga4MeasurementId: undefined,
      legal: DEFAULT_LEGAL_IDENTITY,
      consent: { bannerEnabled: true },
      // C5-2b：退货天数缺省 30、不含税、字标未配置
      site: { currency: "USD", locale: "en-US", businessZone: "America/Los_Angeles", country: "US", returnWindowDays: 30, taxInclusive: false, brandName: "VS Goods" },
      footer: {},
      // 中国站 cn-#27：后端故障时登录方式取美国站缺省
      loginMethods: ["email-otp", "google", "apple"],
      // 后端故障时不显示“微信登录”（cn-#121）
      wechatBrowserLogin: false,
      alipayLogin: false,
      wechatWebLogin: false,
      passkeyLogin: false,
    });
    expect(DEFAULT_LEGAL_IDENTITY).toEqual({ entityName: "VoyageSeek LLC", contactEmail: "support@vsgoods.com", address: undefined });
  });
});

describe("法律与政策页面（已上线，2026-11-02 用户决定）", () => {
  it("开关关闭时每页 404", async () => {
    for (const [, Page] of [...PAGES, ["Your Privacy Choices", PrivacyChoicesPage] as const]) {
      await expect(Page()).rejects.toThrow("NEXT_NOT_FOUND");
    }
  });

  it("开关打开后渲染：无草稿横幅、无 [LEGAL REVIEW] 占位、可被收录，显示 Last updated、实体名与联系邮箱", async () => {
    settings.value = { legalPages: true, ga4MeasurementId: null };
    expect(LEGAL_DRAFT).toBe(false);
    expect(dynamic).toBe("force-dynamic");
    expect((await contactMeta()).robots).toBeUndefined();
    expect(legalMetadata("X", "Y")).toEqual({ title: "X", description: "Y" });
    for (const [title, Page] of PAGES) {
      const { container, unmount } = render(await Page());
      const text = container.textContent ?? "";
      expect(screen.getByRole("heading", { level: 1, name: title })).toBeTruthy();
      expect(screen.queryByTestId("legal-draft-banner")).toBeNull();
      expect(container.querySelectorAll("[data-legal-review]").length).toBe(0);
      expect(text).not.toContain("[LEGAL REVIEW]");
      expect(text).not.toMatch(/draft|pending legal review/i);
      // 配送政策第 2 版按官网口径重写（变更 iteration-5 #679）、第 3 版与退货政策第 2 版改履约措辞（#804），其余政策页仍为首版日期
      const lastUpdated = title === "Shipping Policy" ? SHIPPING_LAST_UPDATED : title === "Returns & Refunds" ? RETURNS_LAST_UPDATED : "December 20, 2026";
      expect(text).toContain(`Last updated: ${lastUpdated}`);
      if (title !== "Shipping Policy" && title !== "Returns & Refunds" && title !== "Accessibility Statement") {
        expect(text, title).toContain("VoyageSeek LLC");
      }
      expect(container.querySelector('a[href^="mailto:support@vsgoods.com"]'), title).not.toBeNull();
      unmount();
    }
  });

  it("地址已配置时显示地址；未配置时改为请通过邮箱联系（不留占位）", async () => {
    settings.value = { legalPages: true, ga4MeasurementId: null };
    render(await ContactPage());
    expect(screen.queryByTestId("legal-address")).toBeNull();
    expect(screen.getByTestId("legal-address-email").textContent).toContain("please contact us by email at support@vsgoods.com");
    cleanup();
    render(await TermsPage());
    expect(document.body.textContent).toContain("by email to support@vsgoods.com (we will provide a postal mailing address on request)");
    cleanup();
    settings.value = {
      legalPages: true,
      ga4MeasurementId: null,
      legalEntityName: "Acme Retail LLC",
      legalContactEmail: "help@acme.example",
      legalAddress: "1 Main St, Springfield, IL 62701",
    };
    render(await ContactPage());
    expect(screen.getByTestId("legal-address").textContent).toBe("Acme Retail LLC1 Main St, Springfield, IL 62701");
    expect(document.body.textContent).toContain("VS Goods is operated by Acme Retail LLC.");
    cleanup();
    render(await TermsPage());
    const terms = document.body.textContent ?? "";
    expect(terms).toContain("by mail to Acme Retail LLC, 1 Main St, Springfield, IL 62701, or by email to help@acme.example");
    expect(terms).not.toContain("VoyageSeek");
    expect(document.querySelector('a[href="mailto:help@acme.example?subject=Arbitration%20opt-out"]')).not.toBeNull();
  });

  it("条款：仲裁、集体诉讼放弃、30 天退出、责任限制、适用法律、DMCA", async () => {
    settings.value = { legalPages: true, ga4MeasurementId: null };
    render(await TermsPage());
    const t = document.body.textContent ?? "";
    for (const s of [
      "binding individual arbitration",
      "American Arbitration Association",
      "Consumer Arbitration Rules",
      "small-claims court",
      "waive the right to a jury trial",
      "class action waiver",
      "within 30 days after you first accept these Terms",
      "Limitation of liability",
      "US $100",
      "Federal Arbitration Act",
      "the laws of the state in which you reside",
      "Digital Millennium Copyright Act",
      "Only customers who bought a product can review it",
      "public injunctive relief",
      "Payments are processed by Stripe and PayPal",
    ]) {
      expect(t, s).toContain(s);
    }
    for (const id of ["disputes", "liability", "warranty", "law", "ip"]) expect(document.getElementById(id), id).not.toBeNull();
  });

  it("政策正文与实现一致（POLICY_FACTS）", async () => {
    settings.value = { legalPages: true, ga4MeasurementId: null };
    render(await ReturnsPage());
    const returns = document.body.textContent ?? "";
    expect(returns).toContain(`${POLICY_FACTS.returnWindowDays} days`);
    expect(returns).toContain(`${POLICY_FACTS.qualityWindowDays} days`);
    expect(returns).toContain("January 31");
    expect(returns).toContain(`${POLICY_FACTS.coolingOffMinutes} minutes`);
    expect(returns).toContain(`wait ${POLICY_FACTS.notReceivedWaitHours} hours`);
    expect(returns).toContain("If you cancel before your order ships, shipping charges are refunded in full");
    expect(returns).toContain("original shipping charges are not refunded");
    expect(returns).not.toMatch(/\$\d/); // 金额（面单费、首扫即退阈值）不写死
    cleanup();
    render(await ShippingPage());
    const shipping = document.body.textContent ?? "";
    expect(shipping).toContain("APO/FPO/DPO");
    expect(shipping).toContain(`within ${POLICY_FACTS.noPromiseShipDays} days if no date was given`);
    expect(shipping).toContain(`within ${POLICY_FACTS.delayReplyDays} days`);
    expect(shipping).toContain(`First delay of up to ${POLICY_FACTS.delayDeemedMaxDays} days`);
    expect(shipping).toContain("Mail, Internet, or Telephone Order Merchandise Rule");
    // 第 2 版写明官网运费口径（用户 2026-11-10 决定）：Standard $5.95、满 $75 免运费、Expedited $14.95
    expect(shipping).toContain("$5.95");
    expect(shipping).toContain("$75");
    expect(shipping).toContain("$14.95");
    cleanup();
    render(await PrivacyPage());
    const privacy = document.body.textContent ?? "";
    expect(privacy).toContain(`within ${POLICY_FACTS.privacyResponseDays} days`);
    expect(privacy).toContain("Global Privacy Control");
    for (const p of ["Stripe", "EasyPost", "Amazon Web Services", "Amazon SES", "PayPal", "fulfillment centers", "Cloudflare", "Google Analytics"]) {
      expect(privacy, p).toContain(p);
    }
    for (const s of ["We do not sell your personal information", "Authorized agents", "Appeals", "Shine the Light", "under 13", "under 18"]) {
      expect(privacy, s).toContain(s);
    }
    // 只陈述已实现的事实：账号邮箱与地址簿尚未字段级加密；政策更新邮件未实现；当前不发短信 / 营销邮件
    expect(privacy).not.toMatch(/Contact details and addresses are encrypted/);
    expect(privacy).not.toMatch(/we will email account holders/);
    expect(privacy).toContain("do not send text messages");
    expect(privacy).not.toMatch(/Twilio|customer support software/);
    cleanup();
    render(await NoticePage());
    const notice = document.body.textContent ?? "";
    for (const c of ["Identifiers", "Commercial information", "Sensitive personal information", "Sold or shared?", "Retention", "Sources"]) {
      expect(notice, c).toContain(c);
    }
    expect(screen.getAllByRole("row").length).toBeGreaterThan(5);
    cleanup();
    render(await AccessibilityPage());
    expect(document.body.textContent).toContain("WCAG");
    expect(document.body.textContent).not.toMatch(/independent audit was|audited on/i);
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
    for (const l of LEGAL_LINKS) expect(footer.getByRole("link", { name: (testT("lib.legal") as (k: string) => string)(`links.${l.key}`) }).getAttribute("href")).toBe(l.href);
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
    const { container } = render(<ConsentProvider legalPages>{await PrivacyChoicesPage()}</ConsentProvider>);
    expect(screen.getByRole("heading", { level: 1, name: "Your Privacy Choices" })).toBeTruthy();
    const text = container.textContent ?? "";
    expect(text).toContain("authorized agent");
    expect(text).toContain("appeal");
    expect(text).not.toContain("[LEGAL REVIEW]");
    expect(container.querySelector('a[href^="mailto:support@vsgoods.com"]')).not.toBeNull();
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

  it("登录买家：提交导出请求，显示请求号与期限，并列出我的请求；完成后可下载", async () => {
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
    fireEvent.click(await screen.findByLabelText("Get a copy of my personal information"));
    fireEvent.change(screen.getByLabelText("State of residence (optional)"), { target: { value: "CA" } });
    mine = [{ requestNo: "PR-9", type: "EXPORT", status: "COMPLETED", verificationStatus: "VERIFIED", downloadable: true }];
    fireEvent.click(screen.getByRole("button", { name: "Submit request" }));
    expect(await screen.findByText(/Request PR-9 received\. We will respond by February 4, 2027/)).toBeTruthy();
    await waitFor(() => expect(screen.getByText(/PR-9 · Get a copy of my personal information/)).toBeTruthy());
    expect(screen.getByText("Completed")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Download your data" }).getAttribute("href")).toBe(
      "/api/buyer/v1/privacy/requests/PR-9/export",
    );
    expect(calls.find((c) => c.method === "POST" && c.path === "/api/buyer/v1/privacy/requests")?.body).toMatchObject({
      type: "EXPORT",
      jurisdiction: "CA",
    });
  });

  it("登录买家：删除请求引导到注销页（同一套二次确认与前置检查），不在这里直接提交", async () => {
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "9", displayName: "Ann" } },
      { path: "/api/buyer/v1/privacy/requests", body: [] },
    );
    render(
      <ConsentProvider legalPages>
        <PrivacyChoicesPanel />
      </ConsentProvider>,
    );
    fireEvent.click(await screen.findByLabelText("Delete my personal information"));
    expect(screen.getByTestId("delete-goes-to-close")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Close your account" }).getAttribute("href")).toBe("/account/close");
    expect((screen.getByRole("button", { name: "Submit request" }) as HTMLButtonElement).disabled).toBe(true);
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

describe("中国站按站点显示（C5-2b，cn-#51）", () => {
  afterEach(() => {
    settings.value = { legalPages: false, ga4MeasurementId: null };
  });

  it("站点设置下发退货天数、价内含税与字标；非法天数回落 30", async () => {
    settings.value = { legalPages: true, country: "CN", currency: "CNY", returnWindowDays: 7, taxInclusive: true, brandWordmark: " vsshop.cn ", brandName: " VS Mall " };
    const s = await getSiteSettings();
    expect(s.site).toMatchObject({ country: "CN", returnWindowDays: 7, taxInclusive: true, brandWordmark: "vsshop.cn", brandName: "VS Mall" });
    settings.value = { legalPages: true, returnWindowDays: 0, taxInclusive: "yes" };
    // 品牌名没下发时取构建期站点的缺省品牌（测试环境 en-US → 美国站）
    expect((await getSiteSettings()).site).toMatchObject({ returnWindowDays: 30, taxInclusive: false, brandWordmark: undefined, brandName: "VS Goods" });
  });

  it("中国站去掉 CCPA 收集说明与无障碍声明，收集说明链到隐私政策；美国站不变", () => {
    expect(legalLinksFor("US")).toEqual([...LEGAL_LINKS]);
    expect(legalLinksFor("CN").map((l) => l.key)).not.toContain("noticeAtCollection");
    expect(legalLinksFor("CN").map((l) => l.key)).not.toContain("accessibility");
    expect(collectionNoticeHref("US")).toBe("/policies/notice-at-collection");
    expect(collectionNoticeHref("CN")).toBe("/policies/privacy");
    expect(policyFactsFor({ returnWindowDays: 7 }).returnWindowDays).toBe(7);
    expect(policyFactsFor({ returnWindowDays: 7 }).qualityWindowDays).toBe(POLICY_FACTS.qualityWindowDays);
  });

  it("中国站访问美国专有页 404", async () => {
    settings.value = { legalPages: true, country: "CN" };
    await expect(NoticePage()).rejects.toThrow("NEXT_NOT_FOUND");
    await expect(AccessibilityPage()).rejects.toThrow("NEXT_NOT_FOUND");
    await expect(PrivacyChoicesPage()).rejects.toThrow("NEXT_NOT_FOUND"); // cn-#76
  });

  it("中国站页脚：不显示收集说明、无障碍声明与隐私选择，字标按配置", () => {
    render(
      <SiteFooter
        legalPages
        site={{ currency: "CNY", locale: "zh-CN", businessZone: "Asia/Shanghai", country: "CN", returnWindowDays: 7, taxInclusive: true, brandWordmark: "vsshop.cn", brandName: "VS Mall" }}
      />,
    );
    const hrefs = [...document.querySelectorAll("footer a")].map((a) => a.getAttribute("href"));
    expect(hrefs).not.toContain("/policies/notice-at-collection");
    expect(hrefs).not.toContain("/policies/accessibility");
    expect(hrefs).not.toContain("/privacy-choices");
    expect(hrefs).toContain("/policies/privacy");
    expect(screen.getByRole("img", { name: "vsshop.cn" })).toBeTruthy();
  });
});

describe("中国站运营主体与联系页（C5-2c，cn-#52）", () => {
  afterEach(() => {
    settings.value = { legalPages: false, ga4MeasurementId: null };
  });

  it("中国站主体未配置时不回落美国主体：实体名用字标，邮箱为空；美国站照旧回落", async () => {
    expect(legalIdentity(true, undefined, undefined, undefined, "vsshop.cn")).toEqual({ entityName: "vsshop.cn", contactEmail: "", address: undefined, entityPending: true });
    expect(legalIdentity(true, "某某科技有限公司", "kefu@vsshop.cn", "杭州市", "vsshop.cn")).toEqual({ entityName: "某某科技有限公司", contactEmail: "kefu@vsshop.cn", address: "杭州市" });
    expect(legalIdentity(false, undefined, undefined, undefined, undefined)).toEqual({ ...DEFAULT_LEGAL_IDENTITY, address: undefined });
    settings.value = { legalPages: true, country: "CN", legalEntityName: "", legalContactEmail: "", brandWordmark: "vsshop.cn" };
    expect((await getSiteSettings()).legal).toMatchObject({ entityName: "vsshop.cn", contactEmail: "", entityPending: true });
  });

  it("中国站联系页：不出现美国主体、邮箱段、美东时间与隐私选择，个人信息权利链到客服与隐私政策", async () => {
    settings.value = { legalPages: true, country: "CN", brandWordmark: "vsshop.cn" };
    render(await ContactPage());
    const text = document.body.textContent ?? "";
    expect(text).not.toContain("VoyageSeek");
    expect(text).not.toContain("Eastern Time");
    expect(document.querySelector('a[href^="mailto:"]')).toBeNull();
    expect(document.querySelector('a[href="/privacy-choices"]')).toBeNull();
    expect(document.querySelector('a[href="/policies/privacy"]')).not.toBeNull();
    expect(document.querySelector("#address")).toBeNull();
    expect(text).toContain("You can send us a message at any time");
  });
});
