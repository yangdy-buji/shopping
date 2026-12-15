import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SESSION_CHANGED_EVENT } from "@/lib/session";
import { ProfileForm } from "./profile-form";

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: unknown }[] = [];

beforeEach(() => {
  calls.length = 0;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = routes.find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const profile = { userId: "1", email: "ann@example.com", nickname: "Ann" };

describe("ProfileForm（买家端 #19 资料，变更 iteration-5 #705）", () => {
  it("显示当前邮箱与名字，保存去掉首尾空白并广播会话变化", async () => {
    routes = [
      { method: "PUT", path: "/api/buyer/v1/account/profile", body: { ...profile, nickname: "Ann Lee" } },
      { path: "/api/buyer/v1/account/profile", body: profile },
    ];
    const changed = vi.fn();
    window.addEventListener(SESSION_CHANGED_EVENT, changed);
    render(<ProfileForm />);
    const input = (await screen.findByLabelText("Your name")) as HTMLInputElement;
    expect(input.value).toBe("Ann");
    expect(screen.getByText("ann@example.com")).toBeTruthy();
    fireEvent.change(input, { target: { value: "  Ann Lee  " } });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(await screen.findByText("Your name has been updated.")).toBeTruthy();
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({ nickname: "Ann Lee" });
    await waitFor(() => expect(changed).toHaveBeenCalled());
    window.removeEventListener(SESSION_CHANGED_EVENT, changed);
  });

  it("空名字与超长名字在前端拦下，不发请求", async () => {
    routes = [{ path: "/api/buyer/v1/account/profile", body: { ...profile, nickname: null } }];
    render(<ProfileForm />);
    const input = await screen.findByLabelText("Your name");
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(await screen.findByText("Please enter your name.")).toBeTruthy();
    fireEvent.change(input, { target: { value: "a".repeat(51) } });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(await screen.findByText("Your name can be up to 50 characters.")).toBeTruthy();
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
  });

  it("后端拒绝时显示后端文案；加载失败给出提示", async () => {
    routes = [
      {
        method: "PUT",
        path: "/api/buyer/v1/account/profile",
        status: 400,
        body: { code: "USER_PROFILE_INVALID", message: "Your name can't include hidden or special control characters." },
      },
      { path: "/api/buyer/v1/account/profile", body: profile },
    ];
    const { unmount } = render(<ProfileForm />);
    fireEvent.change(await screen.findByLabelText("Your name"), { target: { value: "Bad" } });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(await screen.findByText("Your name can't include hidden or special control characters.")).toBeTruthy();
    unmount();

    routes = [{ path: "/api/buyer/v1/account/profile", status: 500, body: { code: "COMMON_INTERNAL", message: "x" } }];
    render(<ProfileForm />);
    expect(await screen.findByText("We couldn't load your profile. Please refresh the page.")).toBeTruthy();
  });

  it("只有手机号的买家：显示脱敏手机号，不显示空的邮箱（cn-trial 复测 #26）", async () => {
    routes = [{ path: "/api/buyer/v1/account/profile", body: { userId: "2", nickname: "", phoneMasked: "139****1214" } }];
    render(<ProfileForm />);
    expect(await screen.findByText("139****1214")).toBeTruthy();
    expect(screen.queryByText(/Email:/)).toBeNull();
  });
});
