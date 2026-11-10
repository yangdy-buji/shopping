import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import RevokeDevicePage, { generateMetadata } from "@/app/account/sessions/revoke/page";
import { RevokeDevice } from "./revoke-device";

let search = new URLSearchParams("token=abc");
vi.mock("next/navigation", () => ({ useSearchParams: () => search }));

function respond(status: number, body: unknown) {
  const fn = vi.fn(async () => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
  vi.stubGlobal("fetch", fn);
  return fn;
}

describe("“不是我”确认页", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    search = new URLSearchParams("token=abc");
  });

  it("点击后才登出该设备（预取链接不会触发）", async () => {
    const fn = respond(200, { revoked: true });
    render(<RevokeDevice />);
    expect(fn).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Sign out that device" }));
    expect((await screen.findByRole("status")).textContent).toContain("has been signed out");
    const [, init] = fn.mock.calls[0] as unknown as [string, RequestInit];
    expect(JSON.parse(String(init.body))).toEqual({ token: "abc" });
  });

  it("令牌已用过或过期", async () => {
    respond(200, { revoked: false });
    render(<RevokeDevice />);
    fireEvent.click(screen.getByRole("button", { name: "Sign out that device" }));
    expect((await screen.findByRole("status")).textContent).toContain("already been used");
  });

  it("没有令牌、请求失败", async () => {
    search = new URLSearchParams();
    render(<RevokeDevicePage />);
    expect((await generateMetadata()).robots).toEqual({ index: false });
    expect(screen.getByRole("status").textContent).toContain("expired");
    cleanup();
    search = new URLSearchParams("token=abc");
    respond(500, { code: "COMMON_INTERNAL", message: "x" });
    render(<RevokeDevice />);
    fireEvent.click(screen.getByRole("button", { name: "Sign out that device" }));
    expect((await screen.findByRole("alert")).textContent).toContain("Something went wrong");
  });
});
