import { act, cleanup, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { FeatureOffNotice, KNOWN_FLAGS, useFlagsOff } from "./featureFlags";
import { calls, renderPage, serve } from "./test-utils";

const status = (body: { key: string; enabled: boolean }[], httpStatus = 200) => ({
  path: "/api/admin/v1/system/flag-status",
  status: httpStatus,
  body,
});

function Probe() {
  const off = useFlagsOff("supply.enabled", "supply.claims");
  return (
    <div>
      <FeatureOffNotice
        items={[
          { flags: ["supply.enabled"], message: "supply-off" },
          { flags: ["supply.claims"], message: "claims-off" },
        ]}
      />
      <button disabled={off}>write</button>
      <span>ready</span>
    </div>
  );
}

describe("功能开关未开启说明（变更 5-#791）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("一次请求取回全部已知开关", async () => {
    serve(status([]));
    renderPage(<Probe />);
    await waitFor(() => expect(calls.length).toBe(1));
    const url = new URL(calls[0].path, "http://x");
    expect(url.pathname).toBe("/api/admin/v1/system/flag-status");
    expect(url.searchParams.get("keys")!.split(",")).toEqual([...KNOWN_FLAGS]);
  });

  it("按顺序显示第一条关着的说明，并置灰写操作", async () => {
    serve(status([{ key: "supply.enabled", enabled: true }, { key: "supply.claims", enabled: false }]));
    renderPage(<Probe />);
    expect(await screen.findByText("claims-off")).toBeTruthy();
    expect(screen.queryByText("supply-off")).toBeNull();
    expect(screen.getByRole("button", { name: "write" }).hasAttribute("disabled")).toBe(true);
  });

  it("总开关关着时只显示第一条", async () => {
    serve(status([{ key: "supply.enabled", enabled: false }, { key: "supply.claims", enabled: false }]));
    renderPage(<Probe />);
    expect(await screen.findByText("supply-off")).toBeTruthy();
    expect(screen.queryByText("claims-off")).toBeNull();
  });

  it("都开着：不显示、不置灰", async () => {
    serve(status([{ key: "supply.enabled", enabled: true }, { key: "supply.claims", enabled: true }]));
    renderPage(<Probe />);
    await waitFor(() => expect(calls.length).toBe(1));
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });
    expect(screen.queryByRole("alert")).toBeNull();
    expect(screen.getByRole("button", { name: "write" }).hasAttribute("disabled")).toBe(false);
  });

  it("查询失败或没返回该键：当作未知，不显示、不置灰（拦截以后端为准）", async () => {
    serve(status([], 500));
    renderPage(<Probe />);
    await waitFor(() => expect(calls.length).toBe(1));
    await act(async () => {
      await new Promise((r) => setTimeout(r, 20));
    });
    expect(screen.queryByRole("alert")).toBeNull();
    expect(screen.getByRole("button", { name: "write" }).hasAttribute("disabled")).toBe(false);
  });
});
