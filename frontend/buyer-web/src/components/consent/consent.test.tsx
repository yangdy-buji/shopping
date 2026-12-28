import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { setAnalyticsAllowed, track } from "@/lib/analytics";
import { CONSENT_COOKIE, readBrowserConsent, writeBrowserConsent, CONSENT_TEXT_VERSION } from "@/lib/consent";
import { AnalyticsLoader, GTAG_SRC, shouldLoadGtag } from "./analytics-loader";
import { ConsentProvider, CookieSettingsButton, useConsent } from "./consent-provider";
import { TrackEvent } from "./track-event";

let pathname = "/";
vi.mock("next/navigation", () => ({ usePathname: () => pathname }));

type W = Window & { dataLayer?: unknown[]; gtag?: (...a: unknown[]) => void; [k: string]: unknown };
const fetchMock = vi.fn(async (..._args: unknown[]) => new Response("{}", { status: 200, headers: { "content-type": "application/json" } }));

function setGpc(on: boolean | undefined) {
  Object.defineProperty(navigator, "globalPrivacyControl", { configurable: true, value: on });
}

function clearCookies() {
  for (const c of document.cookie.split(";")) {
    const n = c.trim().split("=")[0];
    if (n) document.cookie = `${n}=; Path=/; Max-Age=0`;
  }
}

function Probe() {
  const c = useConsent();
  return <p data-testid="probe">{`${c.ready}|${c.analytics}|${c.advertising}|${c.gpc}`}</p>;
}

function renderLayer(
  opts: { legalPages?: boolean; id?: string; children?: React.ReactNode; config?: { bannerEnabled: boolean; title?: string; body?: string; textVersion?: string } } = {},
) {
  return render(
    <ConsentProvider legalPages={opts.legalPages ?? false} config={opts.config}>
      <Probe />
      <CookieSettingsButton />
      {opts.children}
      <AnalyticsLoader measurementId={opts.id} />
    </ConsentProvider>,
  );
}

beforeEach(() => {
  pathname = "/";
  setGpc(undefined);
  vi.stubGlobal("fetch", fetchMock);
  fetchMock.mockClear();
  const w = window as unknown as W;
  delete w.gtag;
  w.dataLayer = [];
  document.head.querySelectorAll("script").forEach((s) => s.remove());
  window.localStorage.clear();
  window.sessionStorage.clear();
});

afterEach(() => {
  cleanup();
  clearCookies();
  setAnalyticsAllowed(false);
  vi.unstubAllGlobals();
});

describe("同意层配置（后台“同意层”，变更 iteration-5 #531）", () => {
  it("横幅显示时页面底部留出横幅高度，做完选择后收回（cn-#141）", () => {
    vi.spyOn(HTMLElement.prototype, "offsetHeight", "get").mockReturnValue(185);
    renderLayer();
    expect(document.body.style.paddingBottom).toBe("185px");
    expect(document.documentElement.style.scrollPaddingBottom).toBe("185px");
    fireEvent.click(screen.getByRole("button", { name: "Reject non-essential" }));
    expect(document.body.style.paddingBottom).toBe("");
    expect(document.documentElement.style.scrollPaddingBottom).toBe("");
    vi.restoreAllMocks();
  });

  it("后台文案替换内置文案；默认配置与上线时一致", async () => {
    renderLayer({ config: { bannerEnabled: true, title: "Cookies here", body: "Plain text body." } });
    const banner = await screen.findByRole("region", { name: "Cookie consent" });
    expect(banner.textContent).toContain("Cookies here");
    expect(banner.textContent).toContain("Plain text body.");
    cleanup();
    renderLayer({ config: { bannerEnabled: true } });
    expect((await screen.findByRole("region", { name: "Cookie consent" })).textContent).toContain("Your cookie choices");
  });

  it("关闭横幅：不询问，也不算同意", async () => {
    renderLayer({ config: { bannerEnabled: false } });
    await waitFor(() => expect(screen.getByTestId("probe").textContent).toBe("true|false|false|false"));
    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();
  });

  it("文案版本变了：旧选择作废、重新询问，新选择带新版本留证", async () => {
    renderLayer();
    fireEvent.click(await screen.findByRole("button", { name: "Accept all" }));
    await waitFor(() => expect(readBrowserConsent()?.version).toBe(CONSENT_TEXT_VERSION));
    cleanup();
    fetchMock.mockClear();
    renderLayer({ config: { bannerEnabled: true, textVersion: "cookie-v2" } });
    fireEvent.click(await screen.findByRole("button", { name: "Reject non-essential" }));
    await waitFor(() => expect(readBrowserConsent()?.version).toBe("cookie-v2"));
    expect(String((fetchMock.mock.calls[0][1] as RequestInit | undefined)?.body)).toContain("cookie-v2");
    cleanup();
    // 回到默认，后续用例不受影响
    renderLayer({ config: { bannerEnabled: true } });
  });
});

describe("同意层", () => {
  it("首次访问显示横幅；接受后写一方 Cookie、回写后端、横幅消失", async () => {
    renderLayer();
    const banner = await screen.findByRole("region", { name: "Cookie consent" });
    expect(banner).toBeTruthy();
    expect(screen.queryByRole("link", { name: "Notice at Collection" })).toBeNull(); // 开关关闭时不链接
    expect(screen.getByTestId("probe").textContent).toBe("true|false|false|false");
    fireEvent.click(screen.getByRole("button", { name: "Accept all" }));
    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();
    expect(readBrowserConsent()).toMatchObject({ analytics: true, advertising: true, version: CONSENT_TEXT_VERSION });
    expect(screen.getByTestId("probe").textContent).toBe("true|true|true|false");
    await waitFor(() => expect(fetchMock).toHaveBeenCalled());
    expect(String(fetchMock.mock.calls[0][0])).toContain("/api/buyer/v1/privacy/consents");
  });

  it("拒绝非必要：全部关闭", async () => {
    renderLayer({ legalPages: true });
    expect(await screen.findByRole("link", { name: "Notice at Collection" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Reject non-essential" }));
    expect(readBrowserConsent()).toMatchObject({ analytics: false, advertising: false });
  });

  it("GPC：显示已识别，广告恒关且不可勾选；“全部接受”也不打开广告", async () => {
    setGpc(true);
    renderLayer();
    expect(await screen.findByTestId("gpc-notice")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Manage preferences" }));
    const dialog = screen.getByRole("dialog", { name: "Cookie preferences" });
    expect(dialog).toBeTruthy();
    const ads = screen.getByLabelText("Advertising") as HTMLInputElement;
    expect(ads.disabled).toBe(true);
    expect(ads.checked).toBe(false);
    expect((screen.getByLabelText("Strictly necessary") as HTMLInputElement).disabled).toBe(true);
    fireEvent.click(screen.getByLabelText("Analytics"));
    fireEvent.click(screen.getByRole("button", { name: "Save choices" }));
    expect(readBrowserConsent()).toMatchObject({ analytics: true, advertising: false });
    expect(screen.getByTestId("probe").textContent).toBe("true|true|false|true");
  });

  it("已决定时不显示横幅；页脚 Cookie settings 可撤回，Esc 关闭并保持原状", async () => {
    writeBrowserConsent({ visitorId: "v-abcdef123", analytics: true, advertising: false, version: CONSENT_TEXT_VERSION, decidedAt: 1 });
    document.cookie = "_ga=GA1.1.1; Path=/";
    renderLayer({ legalPages: true });
    await waitFor(() => expect(screen.getByTestId("probe").textContent).toBe("true|true|false|false"));
    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();

    const opener = screen.getByRole("button", { name: "Cookie settings" });
    opener.focus();
    fireEvent.click(opener);
    const dialog = screen.getByRole("dialog");
    expect(screen.getByRole("link", { name: "Your Privacy Choices" })).toBeTruthy();
    fireEvent.keyDown(dialog, { key: "Escape" });
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(document.activeElement).toBe(opener);

    fireEvent.click(opener);
    // 焦点陷阱：最后一个元素 Tab 回到第一个，第一个 Shift+Tab 到最后一个
    const focusables = Array.from(screen.getByRole("dialog").querySelectorAll<HTMLElement>("input:not([disabled]), button, a[href]"));
    focusables[focusables.length - 1].focus();
    fireEvent.keyDown(screen.getByRole("dialog"), { key: "Tab" });
    expect(document.activeElement).toBe(focusables[0]);
    fireEvent.keyDown(screen.getByRole("dialog"), { key: "Tab", shiftKey: true });
    expect(document.activeElement).toBe(focusables[focusables.length - 1]);
    fireEvent.keyDown(screen.getByRole("dialog"), { key: "a" });

    fireEvent.click(screen.getByLabelText("Analytics"));
    fireEvent.click(screen.getByRole("button", { name: "Save choices" }));
    expect(readBrowserConsent()).toMatchObject({ analytics: false });
    expect(document.cookie).not.toContain("_ga=");
    fireEvent.click(opener);
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("同意层之外渲染时按未同意处理", () => {
    render(<Probe />);
    expect(screen.getByTestId("probe").textContent).toBe("false|false|false|false");
  });
});

describe("GA4 加载器", () => {
  it("三个条件同时满足才加载", () => {
    // 地址栏带签名令牌的邮件落地页不加载，令牌不进 page_location
    expect(shouldLoadGtag("G-1", true, "/delay-response")).toBe(false);
    expect(shouldLoadGtag("G-1", true, "/pickup/abc")).toBe(false);
    expect(shouldLoadGtag("G-1", true, "/reviews/opt-out")).toBe(false);
    expect(shouldLoadGtag("G-TEST1234", true, "/")).toBe(true);
    expect(shouldLoadGtag(undefined, true, "/")).toBe(false);
    expect(shouldLoadGtag("G-TEST1234", false, "/")).toBe(false);
    expect(shouldLoadGtag("G-TEST1234", true, "/checkout")).toBe(false);
    expect(shouldLoadGtag("G-TEST1234", true, "/pay")).toBe(false);
  });

  it("同意前不加载任何统计脚本；同意后注入 gtag（Consent Mode 默认拒绝，关闭 signals 与广告个性化）并补发队列", async () => {
    window.sessionStorage.setItem("yy_ga_queue", JSON.stringify([{ event: "purchase", params: { transaction_id: "S9", value: 1 }, key: "purchase:S9" }]));
    renderLayer({ id: "G-TEST1234" });
    await screen.findByRole("region", { name: "Cookie consent" });
    expect(document.querySelector(`script[src^="${GTAG_SRC}"]`)).toBeNull();
    expect((window as unknown as W).gtag).toBeUndefined();

    fireEvent.click(screen.getByRole("button", { name: "Accept all" }));
    await waitFor(() => expect(document.querySelector(`script[src^="${GTAG_SRC}"]`)).not.toBeNull());
    const dl = ((window as unknown as W).dataLayer ?? []).map((a) => Array.from(a as ArrayLike<unknown>));
    expect(dl[0]).toEqual(["consent", "default", { ad_storage: "denied", ad_user_data: "denied", ad_personalization: "denied", analytics_storage: "denied" }]);
    expect(dl.find((a) => a[0] === "config")?.[2]).toEqual({ cookie_domain: "none", allow_google_signals: false, allow_ad_personalization_signals: false });
    expect(dl.some((a) => a[0] === "consent" && a[1] === "update" && (a[2] as { analytics_storage: string }).analytics_storage === "granted")).toBe(true);
    expect(dl.some((a) => a[0] === "event" && a[1] === "purchase")).toBe(true);
    expect(window.sessionStorage.getItem("yy_ga_queue")).toBeNull();

    // 撤回：ga-disable 并更新为拒绝
    fireEvent.click(screen.getByRole("button", { name: "Cookie settings" }));
    fireEvent.click(screen.getByLabelText("Analytics"));
    fireEvent.click(screen.getByRole("button", { name: "Save choices" }));
    await waitFor(() => expect((window as unknown as W)["ga-disable-G-TEST1234"]).toBe(true));
  });

  it("没有衡量 ID 时即使同意也不加载", async () => {
    writeBrowserConsent({ visitorId: "v-abcdef123", analytics: true, advertising: true, version: CONSENT_TEXT_VERSION, decidedAt: 1 });
    renderLayer();
    await waitFor(() => expect(screen.getByTestId("probe").textContent).toBe("true|true|true|false"));
    expect(document.querySelector(`script[src^="${GTAG_SRC}"]`)).toBeNull();
  });

  it("结算 / 支付页不加载；已加载后站内跳转进支付页时整页重新加载", async () => {
    writeBrowserConsent({ visitorId: "v-abcdef123", analytics: true, advertising: false, version: CONSENT_TEXT_VERSION, decidedAt: 1 });
    pathname = "/checkout";
    const { unmount } = renderLayer({ id: "G-TEST1234" });
    await waitFor(() => expect(screen.getByTestId("probe").textContent).toBe("true|true|false|false"));
    expect(document.querySelector(`script[src^="${GTAG_SRC}"]`)).toBeNull();
    unmount();

    pathname = "/cart";
    const view = renderLayer({ id: "G-TEST1234" });
    await waitFor(() => expect(document.querySelector(`script[src^="${GTAG_SRC}"]`)).not.toBeNull());
    const replace = vi.fn();
    const loc = window.location;
    vi.stubGlobal("location", { ...loc, href: "http://localhost/checkout?sid=1", replace });
    pathname = "/checkout";
    view.rerender(
      <ConsentProvider legalPages={false}>
        <Probe />
        <AnalyticsLoader measurementId="G-TEST1234" />
      </ConsentProvider>,
    );
    await waitFor(() => expect(replace).toHaveBeenCalledWith("http://localhost/checkout?sid=1"));
  });
});

describe("页面级埋点", () => {
  it("同意前不记录，同意后同一组参数只记录一次", async () => {
    renderLayer({ children: <TrackEvent event="view_item" params={{ currency: "USD", value: 5, items: [{ item_id: "501", price: 5, quantity: 1 }] }} /> });
    await screen.findByRole("region", { name: "Cookie consent" });
    const events = () => ((window as unknown as W).dataLayer ?? []).filter((e) => (e as { event?: string }).event === "view_item");
    expect(events()).toHaveLength(0);
    fireEvent.click(screen.getByRole("button", { name: "Accept all" }));
    await waitFor(() => expect(events()).toHaveLength(1));
    act(() => track("view_item", { items: [{ item_id: "502" }] }));
    expect(events()).toHaveLength(2);
    expect(document.cookie).toContain(CONSENT_COOKIE);
  });
});
