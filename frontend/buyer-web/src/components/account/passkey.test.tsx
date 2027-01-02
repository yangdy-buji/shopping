import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ChallengeProvider } from "@/components/challenge/challenge";
import { ConsentProvider } from "@/components/consent/consent-provider";
import { fromBase64Url, PASSKEYS_HERE_KEY, passkeysHere, passkeySupported, toBase64Url } from "@/lib/passkey";
import { PASSKEY_PROMPTED_KEY, PasskeyPrompt } from "./passkey-prompt";
import { PasskeySettings } from "./passkey-settings";
import { PhoneLoginForm } from "./phone-login-form";

/** 指纹 / 面容登录（通行密钥，cn-#152）：登录按钮、管理页、登录后的一次性提示。 */
const router = { replace: vi.fn(), refresh: vi.fn(), push: vi.fn() };
const nav = vi.hoisted(() => ({ path: "/", session: "authenticated" }));
vi.mock("next/navigation", () => ({
  useRouter: () => router,
  useSearchParams: () => new URLSearchParams("next=/orders"),
  usePathname: () => nav.path,
}));
vi.mock("@/lib/session", async (orig) => ({
  ...(await orig<typeof import("@/lib/session")>()),
  useSession: () => ({ status: nav.session }),
}));

const BASE = "/api/buyer/v1/auth/passkeys";
type Reply = { status?: number; body?: unknown };
let replies: Record<string, Reply | Reply[]> = {};
const calls: { key: string; body?: unknown }[] = [];
const credentials = { get: vi.fn(), create: vi.fn() };
const available = vi.fn(async () => true);
const bytes = (...b: number[]) => new Uint8Array(b).buffer;
const domError = (name: string) => new DOMException("x", name);

beforeEach(() => {
  nav.path = "/";
  nav.session = "authenticated";
  replies = {};
  calls.length = 0;
  localStorage.clear();
  Object.values(router).forEach((f) => f.mockReset());
  credentials.get.mockReset();
  credentials.create.mockReset();
  available.mockReset().mockResolvedValue(true);
  vi.stubGlobal("isSecureContext", true);
  vi.stubGlobal("PublicKeyCredential", { isUserVerifyingPlatformAuthenticatorAvailable: available });
  Object.defineProperty(navigator, "credentials", { value: credentials, configurable: true });
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const key = `${init?.method ?? "GET"} ${String(url).replace(BASE, "")}`;
      calls.push({ key, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const r = replies[key];
      const hit = Array.isArray(r) ? r.shift() : r;
      const status = hit?.status ?? (hit ? 200 : 404);
      return new Response(status === 204 ? null : JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  Reflect.deleteProperty(navigator, "credentials");
});

const button = (name: string) => screen.findByRole("button", { name });
const click = async (name: string) => fireEvent.click(await button(name));
const settle = () => act(async () => void (await new Promise((r) => setTimeout(r, 20))));
const sentTo = (key: string) => calls.find((c) => c.key === key)?.body;

describe("浏览器能力", () => {
  it("base64url 互转不丢字节", () => {
    const all = new Uint8Array(256).map((_, i) => i);
    const s = toBase64Url(all.buffer);
    expect(s).not.toMatch(/[+/=]/);
    expect(fromBase64Url(s)).toEqual(all);
  });

  it("不是安全页面、没有指纹面容、旧浏览器、微信里都算不支持", async () => {
    expect(await passkeySupported()).toBe(true);
    available.mockResolvedValueOnce(false);
    expect(await passkeySupported()).toBe(false);
    available.mockRejectedValueOnce(new Error("x"));
    expect(await passkeySupported()).toBe(false);
    vi.stubGlobal("isSecureContext", false);
    expect(await passkeySupported()).toBe(false);
    vi.stubGlobal("isSecureContext", true);
    vi.stubGlobal("PublicKeyCredential", undefined);
    expect(await passkeySupported()).toBe(false);
    vi.stubGlobal("PublicKeyCredential", { isUserVerifyingPlatformAuthenticatorAvailable: available });
    vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Mozilla/5.0 (iPhone) MicroMessenger/8.0.50");
    expect(await passkeySupported()).toBe(false);
  });
});

describe("登录页", () => {
  beforeEach(() => void (nav.session = "anonymous"));
  const NAME = "Sign in with fingerprint or face";
  const options = { body: { challenge: "AQID", rpId: "vsshop.test", timeoutSeconds: 300 } };
  const signed = {
    rawId: bytes(1),
    response: { userHandle: bytes(2), clientDataJSON: bytes(3), authenticatorData: bytes(4), signature: bytes(5) },
  };

  it("没有微信、支付宝时也显示；点了直接登录，不要求勾选协议", async () => {
    replies = { "POST /login/options": options, "POST /login": { body: { userId: "1" } } };
    credentials.get.mockResolvedValue(signed);
    render(<PhoneLoginForm sms wechat={false} passkey />);
    await click(NAME);
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/orders"));
    const asked = credentials.get.mock.calls[0]![0].publicKey;
    expect(asked).toMatchObject({ rpId: "vsshop.test", userVerification: "required" });
    expect(new Uint8Array(asked.challenge)).toEqual(new Uint8Array([1, 2, 3]));
    expect(sentTo("POST /login")).toEqual({ credentialId: "AQ", userHandle: "Ag", clientDataJSON: "Aw", authenticatorData: "BA", signature: "BQ" });
  });

  it.each([
    ["本机凭证登录后记住本机", "platform", 200, ["AQ"]],
    ["扫码用手机确认的不算本机", "cross-platform", 200, []],
    ["浏览器没说明时不算本机", undefined, 200, []],
    ["后端拒绝时不记", "platform", 422, []],
  ])("%s", async (_, authenticatorAttachment, status, saved) => {
    replies = { "POST /login/options": options, "POST /login": { status, body: { userId: "1", code: "AUTH_PASSKEY_FAILED", message: "No" } } };
    credentials.get.mockResolvedValue({ ...signed, authenticatorAttachment });
    render(<PhoneLoginForm sms wechat={false} passkey />);
    await click(NAME);
    await waitFor(() => expect(calls.some((c) => c.key === "POST /login")).toBe(true));
    await settle();
    expect(passkeysHere()).toEqual(saved);
  });

  it("站点没开放或本机不支持时不显示", async () => {
    render(<PhoneLoginForm sms wechat={false} />);
    await settle();
    expect(screen.queryByRole("button", { name: NAME })).toBeNull();
    cleanup();
    available.mockResolvedValue(false);
    render(<PhoneLoginForm sms wechat={false} passkey />);
    await settle();
    expect(screen.queryByRole("button", { name: NAME })).toBeNull();
  });

  it("系统一直不响应时不锁住密码登录：改用密码即取消等待", async () => {
    replies = { "POST /login/options": options, "POST /api/buyer/v1/auth/password/login": { body: { userId: "1" } } };
    credentials.get.mockImplementation(({ signal }: { signal: AbortSignal }) => new Promise((_, no) => signal.addEventListener("abort", () => no(domError("AbortError")))));
    render(<PhoneLoginForm sms wechat={false} passkey />);
    await click(NAME);
    await waitFor(() => expect(credentials.get).toHaveBeenCalled());
    fireEvent.change(screen.getByLabelText(/Mobile number/), { target: { value: "13800138001" } });
    fireEvent.change(screen.getByLabelText(/^Password/), { target: { value: "x7k9m2p4" } });
    await waitFor(() => expect((screen.getByRole("button", { name: "Sign in" }) as HTMLButtonElement).disabled).toBe(false));
    await click("Sign in");
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/orders"));
    expect(credentials.get.mock.calls[0]![0].signal.aborted).toBe(true);
    expect(screen.queryByRole("status")).toBeNull();
    expect(calls.some((c) => c.key === "POST /login")).toBe(false);
  });

  it("60 秒没响应自动取消并说明", async () => {
    replies = { "POST /login/options": options };
    credentials.get.mockImplementation(({ signal }: { signal: AbortSignal }) => new Promise((_, no) => signal.addEventListener("abort", () => no(domError("AbortError")))));
    render(<PhoneLoginForm sms wechat={false} passkey />);
    const go = await button(NAME);
    vi.useFakeTimers();
    try {
      fireEvent.click(go);
      await act(() => vi.advanceTimersByTimeAsync(60_000));
    } finally {
      vi.useRealTimers();
    }
    expect((await screen.findByRole("status")).textContent).toContain("sign in another way first");
  });

  it("取消时说明下一步，不当成错误；后端拒绝时显示后端文案", async () => {
    replies = { "POST /login/options": options, "POST /login": { status: 422, body: { code: "AUTH_PASSKEY_FAILED", message: "Use another way." } } };
    credentials.get.mockRejectedValueOnce(domError("NotAllowedError")).mockResolvedValueOnce(signed);
    render(<PhoneLoginForm sms wechat={false} passkey />);
    await click(NAME);
    expect((await screen.findByRole("status")).textContent).toContain("sign in another way first");
    expect(screen.queryByRole("alert")).toBeNull();
    await click(NAME);
    expect((await screen.findByRole("alert")).textContent).toContain("Use another way.");
    expect(router.replace).not.toHaveBeenCalled();
  });
});

describe("管理页", () => {
  const TURN_ON = "Turn on for this device";
  const verify = { status: 403, body: { code: "AUTH_PASSKEY_VERIFY_REQUIRED", message: "Confirm" } };
  const code = { body: { challengeId: "77", maskedPhone: "138****8000", cooldownSeconds: 60 } };
  const item = { passkeyId: "9", label: "iPhone · Safari", createdAt: "2026-12-29T01:00:00Z", credentialId: "Bw" };
  const creation = {
    body: { challenge: "AQID", rpId: "vsshop.test", rpName: "VS", userId: "BAUG", accountName: "138****8000", algorithms: [-7, -257], excludeCredentials: [{ id: "Bw", transports: ["internal"] }], timeoutSeconds: 300 },
  };
  const list = (...items: unknown[]) => ({ body: { available: true, limit: 10, items } });
  const page = () => render(<ChallengeProvider siteKey=""><PasskeySettings /></ChallengeProvider>);
  const enterCode = async () => {
    fireEvent.change(await screen.findByLabelText(/Verification code/), { target: { value: "123456" } });
    await click("Next");
  };

  it("先短信确认，再由单独一次点击弹出系统确认，完成后列出设备", async () => {
    replies = {
      "GET ": [list(), list(item)],
      "POST /registration/options": [verify, creation],
      "POST /verification": code,
      "POST /verification/confirm": { status: 204 },
      "POST ": { body: item },
    };
    credentials.create.mockResolvedValue({ response: { clientDataJSON: bytes(1), attestationObject: bytes(2) } });
    page();
    await click("Turn on for this device");
    await screen.findByText("138****8000");
    await enterCode();
    const use = await button("Use fingerprint or face");
    expect(sentTo("POST /verification/confirm")).toEqual({ challengeId: "77", code: "123456" });
    expect(credentials.create).not.toHaveBeenCalled();
    fireEvent.click(use);
    // 点击当下就调用，中间没有请求（苹果浏览器要求）
    expect(credentials.create).toHaveBeenCalledTimes(1);
    const asked = credentials.create.mock.calls[0]![0].publicKey;
    expect(asked.authenticatorSelection).toMatchObject({ residentKey: "required", userVerification: "required" });
    expect(asked.excludeCredentials[0].transports).toEqual(["internal"]);
    await screen.findByText("iPhone · Safari");
    expect(screen.getByRole("status").textContent).toContain("It’s on");
    expect(sentTo("POST ")).toEqual({ clientDataJSON: "AQ", attestationObject: "Ag", transports: [] });
    // 开启后标“本机”，不再显示开启按钮（cn-#171）
    expect(screen.getByText("This device")).toBeTruthy();
    expect(screen.queryByRole("button", { name: TURN_ON })).toBeNull();
  });

  it("账号有设备但认不出本机：仍可开启，按钮是次要样式；别的账号留下的记录不算", async () => {
    localStorage.setItem(PASSKEYS_HERE_KEY, '["other"]');
    replies = { "GET ": list(item) };
    page();
    const secondary = (await button(TURN_ON)).className;
    expect(screen.getByText(/Don’t see this device/)).toBeTruthy();
    expect(screen.queryByText("This device")).toBeNull();
    cleanup();
    replies = { "GET ": list() };
    page();
    expect((await button(TURN_ON)).className).not.toBe(secondary);
  });

  it.each([
    ["只有一台：标出本机并记住", [item], 1],
    ["有多台分不清：不乱标，只收起按钮", [item, { ...item, passkeyId: "8", credentialId: "CA", label: "Mac · Chrome" }], 0],
  ])("改版前开启的设备，系统说已开启过时——%s", async (_, items, badges) => {
    const excludeCredentials = items.map((i) => ({ id: i.credentialId, transports: ["internal"] }));
    replies = { "GET ": list(...items), "POST /registration/options": { body: { ...creation.body, excludeCredentials } } };
    credentials.create.mockRejectedValue(domError("InvalidStateError"));
    page();
    await click(TURN_ON);
    await click("Use fingerprint or face");
    await waitFor(() => expect(screen.getByRole("status").textContent).toContain("already on"));
    expect(screen.queryByRole("button", { name: TURN_ON })).toBeNull();
    expect(screen.queryAllByText("This device")).toHaveLength(badges);
    expect(passkeysHere()).toHaveLength(badges);
  });

  it("删除本机后又能开启；本机已开启时不提示台数已满", async () => {
    localStorage.setItem(PASSKEYS_HERE_KEY, '["Bw"]');
    replies = { "GET ": [{ body: { available: true, limit: 1, items: [item] } }, list()], "DELETE /9": { status: 204 } };
    page();
    await screen.findByText("This device");
    expect(screen.queryByText(/up to 1 devices/)).toBeNull();
    expect(screen.queryByRole("button", { name: TURN_ON })).toBeNull();
    await click("Remove iPhone · Safari");
    await click("Remove device");
    expect(await button(TURN_ON)).toBeTruthy();
  });

  it("浏览器里的记录损坏时当作没有", () => {
    localStorage.setItem(PASSKEYS_HERE_KEY, "{oops");
    expect(passkeysHere()).toEqual([]);
  });

  it("取消后可以再点一次；本机已开启过时说明", async () => {
    replies = { "GET ": list(), "POST /registration/options": creation };
    credentials.create.mockRejectedValueOnce(domError("NotAllowedError")).mockRejectedValueOnce(domError("InvalidStateError"));
    page();
    await click("Turn on for this device");
    await click("Use fingerprint or face");
    expect((await screen.findByRole("status")).textContent).toContain("try again");
    await click("Use fingerprint or face");
    await waitFor(() => expect(screen.getByRole("status").textContent).toContain("already on"));
    expect(calls.some((c) => c.key === "POST ")).toBe(false);
  });

  it("删除要再确认一次，没确认过短信的先验证", async () => {
    replies = {
      "GET ": [list(item), list()],
      "DELETE /9": [verify, { status: 204 }],
      "POST /verification": code,
      "POST /verification/confirm": { status: 204 },
    };
    page();
    await click("Remove iPhone · Safari");
    expect(calls.some((c) => c.key === "DELETE /9")).toBe(false);
    await click("Remove device");
    await enterCode();
    await waitFor(() => expect(screen.getByRole("status").textContent).toContain("Removed."));
    expect(screen.queryByText("iPhone · Safari")).toBeNull();
  });

  it("本机不支持时仍能看到并删除其他设备；到上限时不能再开", async () => {
    available.mockResolvedValue(false);
    replies = { "GET ": list(item) };
    page();
    await screen.findByText(/does not support it/);
    expect(await button("Remove iPhone · Safari")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Turn on for this device" })).toBeNull();
    cleanup();
    available.mockResolvedValue(true);
    replies = { "GET ": { body: { available: true, limit: 1, items: [item] } } };
    page();
    await screen.findByText(/up to 1 devices/);
    expect(screen.queryByRole("button", { name: "Turn on for this device" })).toBeNull();
  });
});

describe("登录后的提示", () => {
  const TITLE = /fingerprint or face next time/;
  const none = { body: { available: true, limit: 10, items: [] } };

  it("没开启过的提示一次，“以后再说”之后不再出现", async () => {
    replies = { "GET ": none };
    render(<PasskeyPrompt enabled />);
    await screen.findByText(TITLE);
    expect(screen.getByRole("link", { name: "Turn on" }).getAttribute("href")).toBe("/account/passkeys");
    await click("Maybe later");
    expect(screen.queryByText(TITLE)).toBeNull();
    cleanup();
    calls.length = 0;
    render(<PasskeyPrompt enabled />);
    await settle();
    expect(screen.queryByText(TITLE)).toBeNull();
    expect(calls).toEqual([]);
  });

  it("Cookie 横幅还开着时先不提示，处理完再提示", async () => {
    replies = { "GET ": none };
    render(<ConsentProvider legalPages><PasskeyPrompt enabled /></ConsentProvider>);
    await settle();
    expect(screen.queryByText(TITLE)).toBeNull();
    await click("Reject non-essential");
    await screen.findByText(TITLE);
    document.cookie = "yy_consent=; max-age=0; path=/";
  });

  it.each([
    ["没登录", () => (nav.session = "anonymous")],
    ["登录页", () => (nav.path = "/login")],
    ["付款中", () => (nav.path = "/checkout")],
    ["扫码取件", () => (nav.path = "/pickup/abc")],
    ["本机不支持", () => available.mockResolvedValue(false)],
  ])("%s时不提示也不发请求", async (_, change) => {
    change();
    replies = { "GET ": none };
    render(<PasskeyPrompt enabled />);
    await settle();
    expect(screen.queryByText(TITLE)).toBeNull();
    expect(calls).toEqual([]);
  });

  it("账号已开启过：不提示并记住", async () => {
    replies = { "GET ": { body: { available: true, limit: 10, items: [{ passkeyId: "1" }] } } };
    render(<PasskeyPrompt enabled />);
    await waitFor(() => expect(localStorage.getItem(PASSKEY_PROMPTED_KEY)).toBe("1"));
    expect(screen.queryByText(TITLE)).toBeNull();
  });
});
